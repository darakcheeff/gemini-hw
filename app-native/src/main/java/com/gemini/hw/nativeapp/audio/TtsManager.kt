package com.gemini.hw.nativeapp.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.gemini.hw.core.network.GeminiWebClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

class TtsManager(
    context: Context,
    private val webClient: GeminiWebClient? = null,
    private val voicePreferences: VoicePreferences = VoicePreferences(context)
) : TextToSpeech.OnInitListener {

    companion object {
        private const val TAG = "TtsManager"
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var tts: TextToSpeech? = TextToSpeech(appContext, this)
    private var isInitialized = false

    private val _speakingMessageId = MutableStateFlow<String?>(null)
    val speakingMessageId: StateFlow<String?> = _speakingMessageId.asStateFlow()

    private val _spokenText = MutableStateFlow("")
    val spokenText: StateFlow<String> = _spokenText.asStateFlow()

    private val _spokenRange = MutableStateFlow<IntRange?>(null)
    val spokenRange: StateFlow<IntRange?> = _spokenRange.asStateFlow()

    private var onDoneCallback: (() -> Unit)? = null

    // Local TTS completion hooks (for fallback per-chunk awaiting)
    private val utteranceWaiters = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    // Streaming sentence-by-sentence TTS state
    private var streamSessionId: String? = null
    private var streamSpokenOffset: Int = 0
    private var streamChunkCounter: Int = 0
    private val streamPendingChunks = AtomicInteger(0)
    private val streamFinished = AtomicBoolean(false)
    private val chunkBaseOffsets = ConcurrentHashMap<String, Int>()
    private val streamTextBuffer = StringBuilder()

    // Neural TTS streaming queue & playback
    private data class NeuralChunk(
        val utteranceId: String,
        val text: String,
        val baseOffset: Int,
        val audioDeferred: Deferred<Result<Pair<ByteArray, String>>>
    )

    private var neuralChannel: Channel<NeuralChunk>? = null
    private var neuralSessionJob: Job? = null
    private var activeMediaPlayer: MediaPlayer? = null
    private val tempAudioFiles = mutableListOf<File>()

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isInitialized = true
            configureBestLocalVoice()
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                    if (start >= 0 && end > start) {
                        val base = utteranceId?.let { chunkBaseOffsets[it] } ?: 0
                        _spokenRange.value = (base + start) until (base + end)
                    }
                }
                override fun onDone(utteranceId: String?) {
                    handleLocalUtteranceCompleted(utteranceId)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    handleLocalUtteranceCompleted(utteranceId)
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    handleLocalUtteranceCompleted(utteranceId)
                }
            })
        }
    }

    private fun configureBestLocalVoice() {
        val engine = tts ?: return
        val ruLocale = Locale("ru", "RU")
        engine.language = ruLocale
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            try {
                val bestRuVoice = engine.voices
                    ?.filter { it.locale.language.equals("ru", ignoreCase = true) && !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
                    ?.sortedWith(
                        compareByDescending<Voice> { it.quality }
                            .thenByDescending { it.isNetworkConnectionRequired }
                            .thenBy { it.latency }
                    )
                    ?.firstOrNull()
                if (bestRuVoice != null) {
                    engine.voice = bestRuVoice
                    Log.d(TAG, "Selected best local RU voice: ${bestRuVoice.name} (quality=${bestRuVoice.quality}, network=${bestRuVoice.isNetworkConnectionRequired})")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to select best local RU voice: ${e.message}")
            }
        }
    }

    private fun shouldUseNeural(): Boolean {
        return webClient != null && voicePreferences.getTtsEngine() == TtsEngineMode.GEMINI_NEURAL
    }

    private fun handleLocalUtteranceCompleted(utteranceId: String?) {
        if (utteranceId != null) {
            chunkBaseOffsets.remove(utteranceId)
            val waiter = utteranceWaiters.remove(utteranceId)
            if (waiter != null) {
                waiter.complete(Unit)
                return
            }
        }
        // Only handle pure-local streaming completion when no neural session is running
        if (neuralSessionJob != null) return

        val activeStream = streamSessionId
        if (activeStream != null && utteranceId != null && utteranceId.startsWith("${activeStream}_")) {
            val remaining = streamPendingChunks.decrementAndGet()
            if (remaining <= 0 && streamFinished.get()) {
                val cb = onDoneCallback
                streamSessionId = null
                _speakingMessageId.value = null
                _spokenRange.value = null
                onDoneCallback = null
                cb?.invoke()
            }
        } else if (activeStream == null) {
            val cb = onDoneCallback
            _speakingMessageId.value = null
            _spokenRange.value = null
            onDoneCallback = null
            cb?.invoke()
        }
    }

    private fun cleanForSpeech(text: String): String {
        return text
            .replace(Regex("""<ElicitationsGroup[\s\S]*?</ElicitationsGroup>"""), " ")
            .replace(Regex("""https?://googleusercontent\.com/\S+"""), " ")
            .replace(Regex("""```[\s\S]*?```"""), " Блок кода. ")
            .replace(Regex("""`([^`]+)`"""), "$1")
            .replace(Regex("""[*#_~>\[\]\(\)]"""), " ")
            .replace(Regex("""https?://\S+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun speak(messageId: String, text: String, onDone: (() -> Unit)? = null) {
        if (_speakingMessageId.value == messageId) {
            stop()
            onDone?.invoke()
            return
        }
        stop()

        val cleanText = cleanForSpeech(text)
        if (cleanText.isBlank()) {
            _speakingMessageId.value = null
            _spokenText.value = ""
            _spokenRange.value = null
            onDone?.invoke()
            return
        }

        if (shouldUseNeural()) {
            startNeuralSession(messageId, onDone)
            val chunks = splitIntoNeuralChunks(cleanText)
            chunks.forEach { chunk ->
                enqueueNeuralChunk(messageId, chunk)
            }
            neuralChannel?.close()
        } else {
            if (!isInitialized || tts == null) {
                onDone?.invoke()
                return
            }
            _speakingMessageId.value = messageId
            onDoneCallback = onDone
            _spokenText.value = cleanText
            _spokenRange.value = null
            tts?.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, messageId)
        }
    }

    private fun splitIntoNeuralChunks(text: String, maxChunkLen: Int = 320): List<String> {
        if (text.length <= maxChunkLen) return listOf(text)
        val result = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            val remaining = text.length - start
            if (remaining <= maxChunkLen) {
                val tail = text.substring(start).trim()
                if (tail.isNotEmpty()) result.add(tail)
                break
            }
            val endLimit = start + maxChunkLen
            var split = -1
            for (i in endLimit downTo start + 40) {
                val ch = text[i - 1]
                if ((ch == '.' || ch == '!' || ch == '?' || ch == ';') && text[i] == ' ') {
                    split = i
                    break
                }
            }
            if (split < 0) {
                split = text.lastIndexOf(' ', endLimit).takeIf { it > start + 20 } ?: endLimit
            }
            val piece = text.substring(start, split).trim()
            if (piece.isNotEmpty()) result.add(piece)
            start = split
        }
        return result
    }

    /**
     * Starts a low-latency streaming TTS session for Gemini Live:
     * call [feedStreamingText] with cumulative response text as it streams in,
     * and [finishStreamingSession] once streaming completes.
     */
    fun startStreamingSession(sessionId: String, onAllDone: () -> Unit) {
        stop()
        streamSessionId = sessionId
        streamSpokenOffset = 0
        streamChunkCounter = 0
        streamPendingChunks.set(0)
        streamFinished.set(false)
        chunkBaseOffsets.clear()
        streamTextBuffer.setLength(0)

        if (shouldUseNeural()) {
            startNeuralSession(sessionId, onAllDone)
        } else {
            if (!isInitialized || tts == null) {
                streamSessionId = null
                onAllDone()
                return
            }
            _speakingMessageId.value = sessionId
            _spokenText.value = ""
            _spokenRange.value = null
            onDoneCallback = onAllDone
        }
    }

    private fun startNeuralSession(sessionId: String, onAllDone: (() -> Unit)?) {
        _speakingMessageId.value = sessionId
        _spokenText.value = ""
        _spokenRange.value = null
        onDoneCallback = onAllDone
        streamTextBuffer.setLength(0)
        streamChunkCounter = 0
        chunkBaseOffsets.clear()

        val channel = Channel<NeuralChunk>(Channel.UNLIMITED)
        neuralChannel = channel
        neuralSessionJob = scope.launch {
            try {
                for (chunk in channel) {
                    if (!isActive) break
                    val synthResult = chunk.audioDeferred.await()
                    if (!isActive) break
                    if (synthResult.isSuccess) {
                        val (audioBytes, ext) = synthResult.getOrThrow()
                        val playedOk = playAudioBytesWithWordSync(audioBytes, ext, chunk.text, chunk.baseOffset)
                        if (!playedOk && isActive) {
                            Log.w(TAG, "MediaPlayer failed for neural chunk, falling back to local TTS")
                            speakLocalChunkAndAwait(chunk.utteranceId, chunk.text, chunk.baseOffset)
                        }
                    } else {
                        Log.w(TAG, "Gemini Neural TTS failed (${synthResult.exceptionOrNull()?.message}), falling back to local TTS")
                        speakLocalChunkAndAwait(chunk.utteranceId, chunk.text, chunk.baseOffset)
                    }
                }
            } finally {
                releaseMediaPlayer()
                cleanupTempFiles()
                if (_speakingMessageId.value == sessionId) {
                    val cb = onDoneCallback
                    streamSessionId = null
                    neuralChannel = null
                    neuralSessionJob = null
                    _speakingMessageId.value = null
                    _spokenRange.value = null
                    onDoneCallback = null
                    cb?.invoke()
                }
            }
        }
    }

    private fun enqueueNeuralChunk(sessionId: String, chunkText: String) {
        val client = webClient ?: return
        val channel = neuralChannel ?: return
        val uttId = "${sessionId}_${streamChunkCounter++}"
        val baseOffset = if (streamTextBuffer.isEmpty()) 0 else streamTextBuffer.length + 1
        if (streamTextBuffer.isNotEmpty()) streamTextBuffer.append(' ')
        streamTextBuffer.append(chunkText)
        _spokenText.value = streamTextBuffer.toString()

        // Prefetch neural audio immediately in parallel while earlier sentences are playing!
        val deferred = scope.async(Dispatchers.IO) {
            client.synthesizeSpeech(chunkText)
        }
        channel.trySend(NeuralChunk(uttId, chunkText, baseOffset, deferred))
    }

    private suspend fun playAudioBytesWithWordSync(
        bytes: ByteArray,
        ext: String,
        chunkText: String,
        baseOffset: Int
    ): Boolean {
        val tempFile = withContext(Dispatchers.IO) {
            val file = File(appContext.cacheDir, "gemini_tts_${System.nanoTime()}.$ext")
            file.writeBytes(bytes)
            file
        }
        synchronized(tempAudioFiles) { tempAudioFiles.add(tempFile) }

        val wordSpans = Regex("""\S+""").findAll(chunkText).map { it.range }.toList()

        return suspendCancellableCoroutine { cont ->
            var progressJob: Job? = null
            try {
                releaseMediaPlayer()
                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    setDataSource(tempFile.absolutePath)
                    setOnCompletionListener {
                        progressJob?.cancel()
                        releaseMediaPlayer()
                        if (cont.isActive) cont.resume(true)
                    }
                    setOnErrorListener { _, what, extra ->
                        Log.e(TAG, "MediaPlayer error what=$what extra=$extra ext=$ext")
                        progressJob?.cancel()
                        releaseMediaPlayer()
                        if (cont.isActive) cont.resume(false)
                        true
                    }
                    prepare()
                    start()
                }
                activeMediaPlayer = mp

                if (wordSpans.isNotEmpty()) {
                    progressJob = scope.launch {
                        while (isActive) {
                            val player = activeMediaPlayer ?: break
                            val duration = try { player.duration } catch (_: Exception) { 0 }
                            val pos = try { player.currentPosition } catch (_: Exception) { 0 }
                            if (duration > 0) {
                                val fraction = (pos.toFloat() / duration.toFloat()).coerceIn(0f, 0.999f)
                                val idx = (fraction * wordSpans.size).toInt().coerceIn(0, wordSpans.lastIndex)
                                val span = wordSpans[idx]
                                _spokenRange.value = (baseOffset + span.first)..(baseOffset + span.last)
                            }
                            delay(50)
                        }
                    }
                }

                cont.invokeOnCancellation {
                    progressJob?.cancel()
                    releaseMediaPlayer()
                }
            } catch (e: Exception) {
                Log.e(TAG, "playAudioBytesWithWordSync exception: ${e.message}", e)
                progressJob?.cancel()
                releaseMediaPlayer()
                if (cont.isActive) cont.resume(false)
            }
        }
    }

    private suspend fun speakLocalChunkAndAwait(uttId: String, chunkText: String, baseOffset: Int) {
        if (!isInitialized || tts == null) return
        val deferred = CompletableDeferred<Unit>()
        utteranceWaiters[uttId] = deferred
        chunkBaseOffsets[uttId] = baseOffset
        tts?.speak(chunkText, TextToSpeech.QUEUE_FLUSH, null, uttId)
        try {
            deferred.await()
        } finally {
            utteranceWaiters.remove(uttId)
            chunkBaseOffsets.remove(uttId)
        }
    }

    fun feedStreamingText(fullRawText: String) {
        val sid = streamSessionId ?: return
        val clean = cleanForSpeech(fullRawText)
        if (clean.length <= streamSpokenOffset) return

        val remaining = clean.substring(streamSpokenOffset)
        // Find the last clean sentence boundary ('. ', '! ', '? ', '; ') with at least 12 chars
        var splitAt = -1
        for (i in remaining.length - 1 downTo 12) {
            val ch = remaining[i - 1]
            val next = remaining[i]
            if ((ch == '.' || ch == '!' || ch == '?' || ch == ';') && next == ' ') {
                splitAt = i
                break
            }
        }
        if (splitAt > 0) {
            val sentence = remaining.substring(0, splitAt).trim()
            streamSpokenOffset += splitAt
            if (sentence.isNotBlank()) {
                if (neuralChannel != null) {
                    enqueueNeuralChunk(sid, sentence)
                } else if (isInitialized && tts != null) {
                    enqueueLocalStreamChunk(sid, sentence)
                }
            }
        }
    }

    fun finishStreamingSession(finalRawText: String? = null) {
        val sid = streamSessionId ?: return
        if (finalRawText != null) {
            val clean = cleanForSpeech(finalRawText)
            if (clean.length > streamSpokenOffset) {
                val tail = clean.substring(streamSpokenOffset).trim()
                streamSpokenOffset = clean.length
                if (tail.isNotBlank()) {
                    if (neuralChannel != null) {
                        enqueueNeuralChunk(sid, tail)
                    } else if (isInitialized && tts != null) {
                        enqueueLocalStreamChunk(sid, tail)
                    }
                }
            }
        }
        streamFinished.set(true)
        if (neuralChannel != null) {
            neuralChannel?.close()
            return
        }
        if (!isInitialized || tts == null || streamPendingChunks.get() <= 0) {
            val cb = onDoneCallback
            streamSessionId = null
            _speakingMessageId.value = null
            _spokenRange.value = null
            onDoneCallback = null
            cb?.invoke()
        }
    }

    private fun enqueueLocalStreamChunk(sid: String, chunk: String) {
        val uttId = "${sid}_${streamChunkCounter++}"
        val baseOffset = if (streamTextBuffer.isEmpty()) 0 else streamTextBuffer.length + 1
        if (streamTextBuffer.isNotEmpty()) streamTextBuffer.append(' ')
        streamTextBuffer.append(chunk)
        _spokenText.value = streamTextBuffer.toString()
        chunkBaseOffsets[uttId] = baseOffset
        streamPendingChunks.incrementAndGet()
        val mode = if (streamChunkCounter == 1) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        tts?.speak(chunk, mode, null, uttId)
    }

    private fun releaseMediaPlayer() {
        try {
            activeMediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.stop()
                mp.reset()
                mp.release()
            }
        } catch (_: Exception) {
        } finally {
            activeMediaPlayer = null
        }
    }

    private fun cleanupTempFiles() {
        val snapshot = synchronized(tempAudioFiles) {
            val list = tempAudioFiles.toList()
            tempAudioFiles.clear()
            list
        }
        snapshot.forEach { file ->
            try { file.delete() } catch (_: Exception) {}
        }
    }

    fun stop() {
        streamSessionId = null
        streamFinished.set(false)
        streamPendingChunks.set(0)
        chunkBaseOffsets.clear()
        streamTextBuffer.setLength(0)

        neuralChannel?.close()
        neuralChannel = null
        neuralSessionJob?.cancel()
        neuralSessionJob = null

        utteranceWaiters.values.forEach { it.cancel() }
        utteranceWaiters.clear()

        releaseMediaPlayer()
        cleanupTempFiles()
        tts?.stop()
        _speakingMessageId.value = null
        _spokenRange.value = null
        onDoneCallback = null
    }

    fun destroy() {
        stop()
        scope.cancel()
        tts?.shutdown()
        tts = null
    }
}
