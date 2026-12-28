package com.gemini.hw.nativeapp.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Hybrid voice capture & end-of-speech detector ported from darakcheeff/liveTranslate:
 * - AudioRecord 16 kHz 16-bit mono PCM
 * - Hardware AcousticEchoCanceler + NoiseSuppressor + 200 Hz IIR High-Pass Filter
 * - Offline Google Neural Endpointer (libgoogle_speech_micro_jni.so) + adaptive ambient noise floor VAD fallback
 * - 500 ms pre-speech ring buffer so first syllables are never clipped
 * - TTS ducking with 350 ms grace tail so speaker output doesn't trigger self-listening
 *
 * Emits both:
 *  - [audioChunkFlow]: continuous 100 ms 16 kHz PCM chunks (for streaming S3 STT)
 *  - [completedPhraseWavFlow]: completed utterance WAV file after natural speech pause (for Local VAD mode)
 */
class HybridVoiceCaptureManager(
    private val context: Context,
    private val pauseSilenceChunks: Int = DEFAULT_PAUSE_SILENCE_CHUNKS,
    private val debugEnabled: Boolean = false
) {
    companion object {
        private const val TAG = "HybridVoiceCapture"
        const val SAMPLE_RATE = 16000
        const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        const val CHUNK_SIZE_BYTES = 3200 // 100 ms at 16 kHz 16-bit mono
        const val MIN_CONSECUTIVE_SPEECH_CHUNKS = 2 // 200 ms to confirm speech start
        const val DEFAULT_PAUSE_SILENCE_CHUNKS = 6  // 600 ms snappy pause for conversational Gemini Live
        const val WINDOW_SIZE = 25                  // 2.5 s sliding window for ambient noise floor
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val _audioChunkFlow = MutableSharedFlow<ByteArray>(extraBufferCapacity = 128)
    val audioChunkFlow: SharedFlow<ByteArray> = _audioChunkFlow.asSharedFlow()

    private val _completedPhraseWavFlow = MutableSharedFlow<File>(extraBufferCapacity = 16)
    val completedPhraseWavFlow: SharedFlow<File> = _completedPhraseWavFlow.asSharedFlow()

    private val _waveformRmsFlow = MutableSharedFlow<Float>(extraBufferCapacity = 16)
    val waveformRmsFlow: SharedFlow<Float> = _waveformRmsFlow.asSharedFlow()

    private val _bargeInFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val bargeInFlow: SharedFlow<Unit> = _bargeInFlow.asSharedFlow()

    private val _speechActiveFlow = MutableSharedFlow<Boolean>(extraBufferCapacity = 16)
    val speechActiveFlow: SharedFlow<Boolean> = _speechActiveFlow.asSharedFlow()

    private val _debugTelemetry = MutableStateFlow("")
    val debugTelemetry: StateFlow<String> = _debugTelemetry.asStateFlow()

    private val highPassFilter = HighPassFilter(cutoffHz = 200f, sampleRate = SAMPLE_RATE.toFloat())
    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var googleSpeechDetector: GoogleSpeechDetector? = null
    private var captureJob: Job? = null
    private var unduckJob: Job? = null
    private var debugSessionWavRaf: RandomAccessFile? = null
    private var debugSessionPcmBytes: Int = 0
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private fun getDebugDir(): File {
        val base = context.getExternalFilesDir(null) ?: context.cacheDir
        return File(base, "voice_debug").apply { mkdirs() }
    }

    fun getDebugLogFile(): File = File(getDebugDir(), "voice_events.log")

    private fun appendDebugLog(msg: String) {
        if (!debugEnabled) return
        try {
            getDebugLogFile().appendText("[${timeFmt.format(Date())}] $msg\n")
        } catch (_: Exception) {}
    }

    private val isRecording = AtomicBoolean(false)
    private val isDucking = AtomicBoolean(false)
    @Volatile
    private var duckingStartedAtMs: Long = 0L
    private val manualPhraseBuffer = ByteArrayOutputStream(CHUNK_SIZE_BYTES * 80)

    val isActiveCapture: Boolean get() = isRecording.get()
    val isNeuralEngineActive: Boolean get() = googleSpeechDetector?.isInitialized == true

    fun setDucking(enabled: Boolean) {
        if (enabled) {
            unduckJob?.cancel()
            duckingStartedAtMs = System.currentTimeMillis()
            isDucking.set(true)
        } else {
            unduckJob?.cancel()
            unduckJob = scope.launch {
                delay(350) // Let speaker hardware fade out cleanly
                googleSpeechDetector?.reset()
                isDucking.set(false)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun startCapture(onError: (String) -> Unit = {}): Boolean {
        if (isRecording.get()) return true

        val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
        val bufferSize = maxOf(minBufferSize, CHUNK_SIZE_BYTES * 4)

        try {
            val audioSources = listOf(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.MIC
            )
            var createdRecord: AudioRecord? = null
            for (source in audioSources) {
                try {
                    val rec = AudioRecord(source, SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT, bufferSize)
                    if (rec.state == AudioRecord.STATE_INITIALIZED) {
                        createdRecord = rec
                        Log.i(TAG, "AudioRecord initialized with source=$source")
                        break
                    } else {
                        rec.release()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "AudioSource $source failed: ${e.message}")
                }
            }

            val record = createdRecord ?: run {
                onError("Не удалось инициализировать микрофон")
                return false
            }
            audioRecord = record

            val audioSessionId = record.audioSessionId
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(audioSessionId)?.apply { enabled = true }
            }
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(audioSessionId)?.apply { enabled = true }
            }

            val detector = GoogleSpeechDetector(context)
            googleSpeechDetector = if (detector.initialize()) detector else null

            highPassFilter.reset()
            synchronized(manualPhraseBuffer) { manualPhraseBuffer.reset() }
            if (debugEnabled) {
                try {
                    val outWav = File(getDebugDir(), "last_session_16k.wav")
                    debugSessionWavRaf = RandomAccessFile(outWav, "rw").apply {
                        setLength(0)
                        write(ByteArray(44)) // placeholder WAV header
                    }
                    debugSessionPcmBytes = 0
                    appendDebugLog("CAPTURE_START neural=${googleSpeechDetector != null} pauseChunks=$pauseSilenceChunks")
                } catch (e: Exception) {
                    Log.w(TAG, "Debug WAV open failed: ${e.message}")
                }
            }
            isDucking.set(false)
            record.startRecording()
            isRecording.set(true)

            captureJob = scope.launch {
                val buffer = ByteArray(CHUNK_SIZE_BYTES)
                var consecutiveSpeechChunks = 0
                var consecutiveSilenceChunks = 0
                var isInConfirmedSpeech = false
                val ambientNoiseWindow = ArrayDeque<Double>(WINDOW_SIZE + 2)
                val preSpeechRingBuffer = ArrayDeque<ByteArray>(6)
                val currentPhraseStream = ByteArrayOutputStream(CHUNK_SIZE_BYTES * 80)
                var currentAmbientFloor = 120.0
                var speakingPeakRms = 0.0
                var duckingSpeakerFloor = 500.0
                var consecutiveBargeInChunks = 0
                var tickCounter = 0

                while (isRecording.get() && isActive) {
                    val readBytes = record.read(buffer, 0, CHUNK_SIZE_BYTES)
                    if (readBytes <= 0) continue

                    // 1. 200 Hz High-Pass Filter
                    highPassFilter.process(buffer, readBytes)

                    val rms = calculateRms(buffer, readBytes)
                    _waveformRmsFlow.tryEmit((rms / 3500.0).toFloat().coerceIn(0f, 1f))

                    if (isDucking.get()) {
                        // Adaptive voice barge-in detector: ignores TTS speaker playback, triggers on loud close user speech
                        val elapsedDuck = System.currentTimeMillis() - duckingStartedAtMs
                        if (elapsedDuck > 500L) {
                            val bargeThreshold = maxOf(duckingSpeakerFloor * 2.1, 1400.0)
                            if (rms > bargeThreshold) {
                                consecutiveBargeInChunks++
                                if (consecutiveBargeInChunks >= 3) {
                                    consecutiveBargeInChunks = 0
                                    appendDebugLog("BARGE_IN rms=${"%.1f".format(rms)} thr=${"%.1f".format(bargeThreshold)}")
                                    _bargeInFlow.tryEmit(Unit)
                                }
                            } else {
                                consecutiveBargeInChunks = 0
                                duckingSpeakerFloor = duckingSpeakerFloor * 0.88 + rms * 0.12
                            }
                        } else {
                            consecutiveBargeInChunks = 0
                            duckingSpeakerFloor = maxOf(350.0, duckingSpeakerFloor * 0.8 + rms * 0.2)
                        }
                        continue
                    }
                    consecutiveBargeInChunks = 0

                    val currentChunk = buffer.copyOf(readBytes)
                    tickCounter++
                    if (debugEnabled) {
                        try {
                            debugSessionWavRaf?.write(currentChunk)
                            debugSessionPcmBytes += currentChunk.size
                        } catch (_: Exception) {}
                    }
                    synchronized(manualPhraseBuffer) {
                        if (manualPhraseBuffer.size() < SAMPLE_RATE * 2 * 60) {
                            manualPhraseBuffer.write(currentChunk)
                        }
                    }

                    // 2. Google Neural Endpointer processing (if native .so loaded)
                    var neuralSpeechStart = false
                    var neuralSpeechEnd = false
                    googleSpeechDetector?.let { det ->
                        val res = det.processAudio(buffer, 0, readBytes)
                        if (res != null) {
                            if (res.isSpeechStart) neuralSpeechStart = true
                            if (res.isSpeechEnd) neuralSpeechEnd = true
                        }
                    }

                    // 3. Adaptive ambient noise floor estimation (updated during silence, no artificial 220 cap)
                    if (!isInConfirmedSpeech) {
                        if (ambientNoiseWindow.size >= WINDOW_SIZE) ambientNoiseWindow.removeFirst()
                        ambientNoiseWindow.addLast(rms)
                        val sortedWindow = ambientNoiseWindow.sorted()
                        val percentileIdx = (sortedWindow.size / 3).coerceIn(0, sortedWindow.size - 1)
                        currentAmbientFloor = sortedWindow[percentileIdx].coerceIn(30.0, 2500.0)
                    }

                    // Aggressive noise gating & pause detection
                    val speechThreshold = maxOf(120.0, currentAmbientFloor * 2.0)
                    val silenceThreshold = maxOf(80.0, currentAmbientFloor * 1.45)

                    if (debugEnabled && tickCounter % 2 == 0) {
                        _debugTelemetry.value = "RMS:${rms.toInt()} Flr:${currentAmbientFloor.toInt()} Th:${speechThreshold.toInt()} Pk:${speakingPeakRms.toInt()} ${if (isInConfirmedSpeech) "SPEECH" else "SIL"}($consecutiveSilenceChunks/$pauseSilenceChunks) ${if (googleSpeechDetector != null) "NN" else "AD"}"
                    }
                    if (tickCounter % 20 == 0) {
                        val line = "VAD: rms=%.1f floor=%.1f spTh=%.1f silTh=%.1f peak=%.1f inSpeech=%b silCnt=%d neural=%b"
                            .format(rms, currentAmbientFloor, speechThreshold, silenceThreshold, speakingPeakRms, isInConfirmedSpeech, consecutiveSilenceChunks, googleSpeechDetector != null)
                        Log.d(TAG, line)
                        appendDebugLog(line)
                    }

                    val isRelativeValley = isInConfirmedSpeech && speakingPeakRms > 0.0 && (rms < speakingPeakRms * 0.45)
                    val isSilenceDetected = neuralSpeechEnd || (rms < silenceThreshold) || isRelativeValley
                    val isSpeechDetected = !neuralSpeechEnd && !isRelativeValley && (neuralSpeechStart || (rms >= speechThreshold))

                    // Noise-gated stream for S3: send real audio during speech, pure digital silence during pauses
                    // so Google S3 server immediately detects END_OF_SPEECH without room hum/fan noise!
                    if (isInConfirmedSpeech || isSpeechDetected) {
                        _audioChunkFlow.tryEmit(currentChunk)
                    } else {
                        _audioChunkFlow.tryEmit(ByteArray(readBytes))
                    }

                    // Always prioritize confirmed end-of-speech / silence when already speaking!
                    if (isInConfirmedSpeech && isSilenceDetected) {
                        consecutiveSpeechChunks = 0
                        consecutiveSilenceChunks++
                        if (consecutiveSilenceChunks < pauseSilenceChunks && !neuralSpeechEnd) {
                            currentPhraseStream.write(currentChunk)
                        } else {
                            // Complete utterance boundary detected
                            isInConfirmedSpeech = false
                            speakingPeakRms = 0.0
                            consecutiveSilenceChunks = 0
                            preSpeechRingBuffer.clear()
                            _speechActiveFlow.tryEmit(false)
                            googleSpeechDetector?.reset()

                            val completedPcm = currentPhraseStream.toByteArray()
                            currentPhraseStream.reset()
                            synchronized(manualPhraseBuffer) { manualPhraseBuffer.reset() }

                            if (completedPcm.size >= CHUNK_SIZE_BYTES * 3) {
                                val wavFile = writePcmToWavFile(completedPcm)
                                if (wavFile != null) {
                                    Log.i(TAG, "VAD utterance ready: ${completedPcm.size} PCM bytes -> ${wavFile.name} (neuralEnd=$neuralSpeechEnd)")
                                    appendDebugLog("UTTERANCE_END bytes=${completedPcm.size} neuralEnd=$neuralSpeechEnd file=${wavFile.name}")
                                    if (debugEnabled) {
                                        try { wavFile.copyTo(File(getDebugDir(), "last_utterance_16k.wav"), overwrite = true) } catch (_: Exception) {}
                                    }
                                    _completedPhraseWavFlow.emit(wavFile)
                                }
                            }
                        }
                    } else if (isSpeechDetected) {
                        speakingPeakRms = maxOf(speakingPeakRms * 0.992, rms)
                        consecutiveSpeechChunks++
                        consecutiveSilenceChunks = 0

                        if (!isInConfirmedSpeech) {
                            if (preSpeechRingBuffer.size >= 5) preSpeechRingBuffer.removeFirst()
                            preSpeechRingBuffer.addLast(currentChunk)

                            if (consecutiveSpeechChunks >= MIN_CONSECUTIVE_SPEECH_CHUNKS || neuralSpeechStart) {
                                isInConfirmedSpeech = true
                                currentPhraseStream.reset()
                                _speechActiveFlow.tryEmit(true)
                                while (preSpeechRingBuffer.isNotEmpty()) {
                                    val pre = preSpeechRingBuffer.removeFirst()
                                    currentPhraseStream.write(pre)
                                    _audioChunkFlow.tryEmit(pre)
                                }
                            }
                        } else {
                            currentPhraseStream.write(currentChunk)
                        }
                    } else {
                        // Silence before speech or hysteresis zone
                        consecutiveSpeechChunks = 0
                        if (isInConfirmedSpeech) {
                            currentPhraseStream.write(currentChunk)
                        } else {
                            if (preSpeechRingBuffer.size >= 5) preSpeechRingBuffer.removeFirst()
                            preSpeechRingBuffer.addLast(currentChunk)
                        }
                    }
                }
            }
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start HybridVoiceCapture: ${e.message}", e)
            stopCapture()
            onError("Ошибка запуска микрофона: ${e.message}")
            return false
        }
    }

    /**
     * Stops capture and returns any accumulated audio as a WAV file (for manual tap-to-send).
     */
    fun stopAndFlushWav(): File? {
        val pcm = synchronized(manualPhraseBuffer) {
            val data = manualPhraseBuffer.toByteArray()
            manualPhraseBuffer.reset()
            data
        }
        stopCapture()
        return if (pcm.size >= CHUNK_SIZE_BYTES * 2) writePcmToWavFile(pcm) else null
    }

    fun stopCapture() {
        isRecording.set(false)
        unduckJob?.cancel()
        captureJob?.cancel()
        captureJob = null
        try {
            debugSessionWavRaf?.let { raf ->
                val header = buildWavHeader(debugSessionPcmBytes)
                raf.seek(0)
                raf.write(header)
                raf.close()
                debugSessionWavRaf = null
                appendDebugLog("CAPTURE_STOP totalPcmBytes=$debugSessionPcmBytes")
            }
        } catch (_: Exception) {}
        try {
            googleSpeechDetector?.close()
            googleSpeechDetector = null
        } catch (_: Exception) {}
        try {
            echoCanceler?.release(); echoCanceler = null
            noiseSuppressor?.release(); noiseSuppressor = null
            audioRecord?.apply {
                if (state == AudioRecord.STATE_INITIALIZED) stop()
                release()
            }
            audioRecord = null
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping AudioRecord: ${e.message}")
        }
    }

    private fun buildWavHeader(pcmSize: Int): ByteArray {
        val totalDataLen = pcmSize + 36
        val byteRate = SAMPLE_RATE * 1 * 2 // 16kHz * mono * 16-bit
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(SAMPLE_RATE)
            putInt(byteRate)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmSize)
        }.array()
    }

    private fun writePcmToWavFile(pcmData: ByteArray): File? {
        return try {
            val wavFile = File(context.cacheDir, "live_vad_${System.currentTimeMillis()}.wav")
            val header = buildWavHeader(pcmData.size)
            FileOutputStream(wavFile).use { fos ->
                fos.write(header)
                fos.write(pcmData)
            }
            wavFile
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write WAV: ${e.message}")
            null
        }
    }

    private fun calculateRms(buffer: ByteArray, length: Int): Double {
        var sum = 0.0
        for (i in 0 until length - 1 step 2) {
            val sample = ((buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xFF)).toShort()
            sum += sample * sample
        }
        val count = length / 2
        return if (count > 0) sqrt(sum / count) else 0.0
    }

    private class HighPassFilter(cutoffHz: Float = 200f, sampleRate: Float = 16000f) {
        private val rc = 1.0f / (2.0f * Math.PI.toFloat() * cutoffHz)
        private val dt = 1.0f / sampleRate
        private val alpha = rc / (rc + dt)
        private var prevX = 0f
        private var prevY = 0f

        fun process(buffer: ByteArray, length: Int) {
            for (i in 0 until length - 1 step 2) {
                val sample = ((buffer[i + 1].toInt() shl 8) or (buffer[i].toInt() and 0xFF)).toShort().toFloat()
                val filtered = alpha * (prevY + sample - prevX)
                prevX = sample
                prevY = filtered
                val outSample = filtered.toInt().coerceIn(-32768, 32767).toShort()
                buffer[i] = (outSample.toInt() and 0xFF).toByte()
                buffer[i + 1] = (outSample.toInt() shr 8 and 0xFF).toByte()
            }
        }

        fun reset() {
            prevX = 0f
            prevY = 0f
        }
    }
}
