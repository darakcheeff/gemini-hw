package com.gemini.hw.nativeapp.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.core.content.ContextCompat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.gemini.hw.nativeapp.audio.HybridVoiceCaptureManager
import com.gemini.hw.nativeapp.audio.TtsManager
import com.gemini.hw.nativeapp.audio.VoiceInputManager
import com.gemini.hw.nativeapp.audio.VoiceRecognitionMode
import com.gemini.hw.nativeapp.viewmodel.MainViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

enum class LiveState {
    LISTENING,
    THINKING,
    SPEAKING
}

@Composable
fun GeminiLiveDialog(
    onDismiss: () -> Unit,
    viewModel: MainViewModel,
    ttsManager: TtsManager,
    @Suppress("UNUSED_PARAMETER") voiceInputManager: VoiceInputManager
) {
    val context = LocalContext.current
    val voiceMode by viewModel.voiceMode.collectAsState()
    val vadPauseMs by viewModel.vadPauseMs.collectAsState()
    val voiceDebugEnabled by viewModel.voiceDebugEnabled.collectAsState()
    val liveAutoDetect by viewModel.liveAutoDetect.collectAsState()
    val aiStudioApiKey by viewModel.aiStudioApiKey.collectAsState()
    val aiStudioSttModel by viewModel.aiStudioSttModel.collectAsState()
    val aiStudioLiveModel by viewModel.aiStudioLiveModel.collectAsState()
    val liveDirectAiStudio by viewModel.liveDirectAiStudio.collectAsState()
    val useDirectAiStudio = liveDirectAiStudio && aiStudioApiKey.isNotBlank()

    // Active engine can auto-fallback from S3 to Local VAD if S3 fails
    var activeMode by remember(voiceMode) { mutableStateOf(voiceMode) }
    var liveState by remember { mutableStateOf(LiveState.LISTENING) }
    var userSubtitle by remember { mutableStateOf("Говорите, Gemini слушает...") }
    var geminiResponseText by remember { mutableStateOf("") }
    var currentAmplitude by remember { mutableFloatStateOf(0f) }
    var listenCycleKey by remember { mutableIntStateOf(0) }
    var isSpritzMode by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var isCameraEnabled by remember { mutableStateOf(false) }
    var useFrontCamera by remember { mutableStateOf(false) }
    var showCaptions by remember { mutableStateOf(true) }
    val cameraController = remember { LiveCameraController() }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            isCameraEnabled = true
        } else {
            Toast.makeText(context, "Нет разрешения на доступ к камере", Toast.LENGTH_SHORT).show()
        }
    }

    val ttsSpokenText by ttsManager.spokenText.collectAsState()
    val ttsSpokenRange by ttsManager.spokenRange.collectAsState()
    val ttsSpeakingId by ttsManager.speakingMessageId.collectAsState()

    val captureManager = remember(vadPauseMs, voiceDebugEnabled, liveAutoDetect) {
        HybridVoiceCaptureManager(
            context = context,
            pauseSilenceChunks = if (liveAutoDetect) (maxOf(vadPauseMs, 1100) / 100).coerceIn(10, 25) else Int.MAX_VALUE,
            debugEnabled = voiceDebugEnabled
        )
    }
    val debugTelemetry by captureManager.debugTelemetry.collectAsState()
    val s3Client = remember { viewModel.createS3StreamingClient() }
    val aiStudioClient = remember { com.gemini.hw.nativeapp.audio.AiStudioLiveClient(context.applicationContext) }

    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val idlePulse by infiniteTransition.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(
            animation = tween(1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "idleScale"
    )

    fun resumeListening(statusText: String = "Слушаю вас...") {
        liveState = LiveState.LISTENING
        userSubtitle = if (isMuted) "Микрофон выключен" else statusText
        captureManager.setDucking(isMuted)
        listenCycleKey++
    }

    fun handleRecognizedText(text: String) {
        if (liveState != LiveState.LISTENING) return
        val clean = text.trim()
        if (clean.isBlank()) {
            resumeListening("Голос не распознан. Попробуйте ещё раз.")
            return
        }
        s3Client.stopSession(sendEnd = false)
        captureManager.setDucking(true)
        liveState = LiveState.THINKING
        userSubtitle = clean
        geminiResponseText = ""

        val sessionId = "live_msg_${System.currentTimeMillis()}"
        val frameFile = if (isCameraEnabled) cameraController.captureFrameFile(context) else null
        ttsManager.startStreamingSession(sessionId) {
            resumeListening()
        }

        viewModel.sendLiveTextMessage(
            recognizedText = clean,
            cameraFrameFile = frameFile,
            onStreamingChunk = { chunk ->
                liveState = LiveState.SPEAKING
                geminiResponseText = chunk
                ttsManager.feedStreamingText(chunk)
            },
            onDone = { fullAnswer ->
                liveState = LiveState.SPEAKING
                geminiResponseText = fullAnswer
                ttsManager.finishStreamingSession(fullAnswer)
            },
            onError = { err ->
                ttsManager.stop()
                resumeListening("Ошибка: $err")
            }
        )
    }

    fun handleCompletedWav(wavFile: File) {
        if (liveState != LiveState.LISTENING) {
            wavFile.delete()
            return
        }
        captureManager.setDucking(true)
        liveState = LiveState.THINKING
        userSubtitle = "Распознавание речи..."
        geminiResponseText = ""

        val sessionId = "live_msg_${System.currentTimeMillis()}"
        val frameFile = if (isCameraEnabled) cameraController.captureFrameFile(context) else null
        ttsManager.startStreamingSession(sessionId) {
            resumeListening()
        }

        viewModel.sendLiveAudioMessage(
            audioFile = wavFile,
            mimeType = "audio/wav",
            cameraFrameFile = frameFile,
            onStreamingChunk = { chunk ->
                liveState = LiveState.SPEAKING
                geminiResponseText = chunk
                ttsManager.feedStreamingText(chunk)
            },
            onDone = { fullAnswer ->
                liveState = LiveState.SPEAKING
                geminiResponseText = fullAnswer
                ttsManager.finishStreamingSession(fullAnswer)
            },
            onError = { err ->
                ttsManager.stop()
                resumeListening("Ошибка: $err")
            }
        )
    }

    fun triggerManualSend() {
        if (liveState != LiveState.LISTENING) return
        if (useDirectAiStudio || activeMode == VoiceRecognitionMode.AI_STUDIO_LIVE_TRANSLATE) {
            aiStudioClient.sendActivityEnd()
            userSubtitle = "Завершение распознавания..."
        } else if (activeMode == VoiceRecognitionMode.GOOGLE_S3_STREAMING) {
            s3Client.finishAudioInput()
            userSubtitle = "Завершение распознавания..."
        } else {
            val wav = captureManager.stopAndFlushWav()
            if (wav != null) {
                handleCompletedWav(wav)
            } else {
                resumeListening("Запись слишком короткая, говорите...")
            }
        }
    }

    // Dedicated long-lived session for Direct Audio-to-Audio AI Studio Live
    // (must NOT be tied to liveState, otherwise LISTENING -> SPEAKING kills the WebSocket!)
    LaunchedEffect(useDirectAiStudio, aiStudioApiKey, aiStudioLiveModel) {
        if (!useDirectAiStudio) return@LaunchedEffect

        if (!captureManager.isActiveCapture) {
            captureManager.startCapture { err ->
                userSubtitle = err
            }
        }
        captureManager.setDucking(isMuted)

        val rmsJob = launch {
            captureManager.waveformRmsFlow.collect { amp ->
                currentAmplitude = amp
            }
        }
        // Drain local VAD wav emissions so no orphan temp files accumulate during Direct Live
        val wavDrainJob = launch {
            captureManager.completedPhraseWavFlow.collect { wav ->
                wav.delete()
            }
        }
        // Continuous ~1 FPS video frames into BidiGenerateContent when camera is ON
        val videoStreamJob = launch {
            while (true) {
                delay(1200)
                if (isCameraEnabled) {
                    val frameFile = cameraController.captureFrameFile(context)
                    if (frameFile != null) {
                        try {
                            aiStudioClient.sendVideoFrame(frameFile.readBytes())
                        } catch (_: Exception) {}
                        frameFile.delete()
                    }
                }
            }
        }

        val ctxSummary = viewModel.messages.value.takeLast(6).joinToString("\n") { m ->
            "${if (m.role == com.gemini.hw.core.model.MessageRole.USER) "Пользователь" else "Gemini"}: ${m.text.take(300)}"
        }
        val started = aiStudioClient.startDirectLiveSession(
            apiKey = aiStudioApiKey,
            modelName = aiStudioLiveModel,
            contextSummary = ctxSummary,
            onStatus = { st ->
                userSubtitle = st
            },
            onConnected = { activeModel ->
                val shortName = activeModel.substringAfter("models/")
                userSubtitle = "Live подключён ($shortName) • Говорите..."
            },
            onUserTranscript = { uText ->
                userSubtitle = uText
            },
            onModelTranscript = { mText ->
                liveState = LiveState.SPEAKING
                geminiResponseText = mText
            },
            onPlaybackChanged = { isPlaying ->
                // Exact liveTranslate pattern: duck mic during speakerphone playback (prevents echo),
                // keep full-duplex when headphones/BT are connected!
                val shouldDuck = isMuted || (isPlaying && !aiStudioClient.isHeadsetOutputActive())
                captureManager.setDucking(shouldDuck)
            },
            onInterrupted = {
                liveState = LiveState.LISTENING
                userSubtitle = "Слушаю вас..."
            },
            onTurnComplete = { uText, mText ->
                viewModel.appendDirectLiveTurn(uText, mText)
                liveState = LiveState.LISTENING
            },
            onError = { err ->
                userSubtitle = "AI Studio Live ошибка: $err"
            }
        )
        if (!started) {
            rmsJob.cancel()
            wavDrainJob.cancel()
            videoStreamJob.cancel()
            return@LaunchedEffect
        }
        val directStreamJob = launch {
            captureManager.audioChunkFlow.collect { pcm ->
                if (!isMuted) {
                    aiStudioClient.sendPcmChunk(pcm)
                }
            }
        }
        try {
            directStreamJob.join()
        } finally {
            rmsJob.cancel()
            wavDrainJob.cancel()
            videoStreamJob.cancel()
            aiStudioClient.stopSession()
        }
    }

    // Hands-free voice barge-in for standard (non-Direct) Live mode:
    // must stay alive during LiveState.SPEAKING so loud speech interrupts TTS immediately.
    LaunchedEffect(useDirectAiStudio) {
        if (useDirectAiStudio) return@LaunchedEffect
        captureManager.bargeInFlow.collect {
            if (liveState == LiveState.SPEAKING && !isMuted) {
                ttsManager.stop()
                resumeListening("Слушаю вас...")
            }
        }
    }

    // Start/restart listening cycle for standard Gemini Account Live (STT + full Gemini account answer)
    LaunchedEffect(useDirectAiStudio, liveState, activeMode, listenCycleKey) {
        if (useDirectAiStudio || liveState != LiveState.LISTENING) return@LaunchedEffect

        if (!captureManager.isActiveCapture) {
            captureManager.startCapture { err ->
                userSubtitle = err
            }
        }
        captureManager.setDucking(isMuted)

        val rmsJob = launch {
            captureManager.waveformRmsFlow.collect { amp ->
                currentAmplitude = amp
            }
        }

        if (activeMode == VoiceRecognitionMode.AI_STUDIO_LIVE_TRANSLATE && aiStudioApiKey.isNotBlank()) {
            // Unlimited real-time STT via AI Studio Live Translate -> full Gemini account answer + history!
            var sttFlushed = false
            val started = aiStudioClient.startSttSession(
                apiKey = aiStudioApiKey,
                modelName = aiStudioSttModel,
                languageCode = "ru",
                onPartial = { partial ->
                    if (liveState == LiveState.LISTENING) userSubtitle = partial
                },
                onFinal = { finalText ->
                    handleRecognizedText(finalText)
                },
                onError = { err ->
                    if (liveState == LiveState.LISTENING) {
                        aiStudioClient.stopSession()
                        activeMode = VoiceRecognitionMode.LOCAL_VAD_GEMINI
                        userSubtitle = "AI Studio STT ошибка ($err) — переключено на VAD"
                    }
                }
            )
            if (!started) {
                activeMode = VoiceRecognitionMode.LOCAL_VAD_GEMINI
                rmsJob.cancel()
                return@LaunchedEffect
            }
            val streamJob = launch {
                captureManager.audioChunkFlow.collect { pcm ->
                    if (liveState == LiveState.LISTENING && !sttFlushed) {
                        aiStudioClient.sendPcmChunk(pcm)
                    }
                }
            }
            val vadFlushJob = launch {
                captureManager.completedPhraseWavFlow.collect { wav ->
                    wav.delete()
                    if (liveState == LiveState.LISTENING && liveAutoDetect && !sttFlushed) {
                        sttFlushed = true
                        aiStudioClient.sendActivityEnd()
                        userSubtitle = "Распознавание..."
                    }
                }
            }
            try {
                streamJob.join()
            } finally {
                rmsJob.cancel()
                vadFlushJob.cancel()
                aiStudioClient.stopSession()
            }
        } else if (activeMode == VoiceRecognitionMode.GOOGLE_S3_STREAMING) {
            var s3Failed = false
            val started = s3Client.startSession(
                language = "ru",
                onPartialResult = { partial ->
                    if (liveState == LiveState.LISTENING) {
                        userSubtitle = partial
                    }
                },
                onFinalResult = { finalText ->
                    handleRecognizedText(finalText)
                },
                onEndOfSpeech = {
                    if (liveState == LiveState.LISTENING) {
                        captureManager.setDucking(true)
                    }
                },
                onError = { err ->
                    if (liveState == LiveState.LISTENING && !s3Failed) {
                        s3Failed = true
                        s3Client.stopSession(sendEnd = false)
                        activeMode = VoiceRecognitionMode.LOCAL_VAD_GEMINI
                        userSubtitle = "S3 недоступен ($err) — переключено на локальный VAD"
                    }
                }
            )
            if (!started) {
                activeMode = VoiceRecognitionMode.LOCAL_VAD_GEMINI
                rmsJob.cancel()
                return@LaunchedEffect
            }

            // Stream 16 kHz PCM chunks straight into Google S3 WebChannel until VAD/manual flush
            var s3Flushed = false
            val streamJob = launch {
                captureManager.audioChunkFlow.collect { pcm ->
                    if (liveState == LiveState.LISTENING && !s3Flushed) {
                        s3Client.sendPcmChunk(pcm)
                    }
                }
            }
            // Local VAD end-of-speech: stop feeding silent PCM and immediately flush S3
            val vadFlushJob = launch {
                captureManager.completedPhraseWavFlow.collect { wav ->
                    wav.delete()
                    if (liveState == LiveState.LISTENING && liveAutoDetect && !s3Flushed) {
                        s3Flushed = true
                        s3Client.finishAudioInput()
                        userSubtitle = "Распознавание..."
                    }
                }
            }
            try {
                streamJob.join()
            } finally {
                rmsJob.cancel()
                vadFlushJob.cancel()
                s3Client.stopSession(sendEnd = false)
            }
        } else {
            // Mode 1: Offline GoogleEndpointer + Adaptive VAD
            val speechStatusJob = launch {
                captureManager.speechActiveFlow.collect { speaking ->
                    if (liveState == LiveState.LISTENING) {
                        userSubtitle = if (speaking) "Слушаю речь..." else "Слушаю вас..."
                    }
                }
            }
            val wavJob = launch {
                captureManager.completedPhraseWavFlow.collect { wavFile ->
                    handleCompletedWav(wavFile)
                }
            }
            try {
                wavJob.join()
            } finally {
                rmsJob.cancel()
                speechStatusJob.cancel()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            s3Client.stopSession(sendEnd = false)
            aiStudioClient.stopSession()
            captureManager.stopCapture()
            ttsManager.stop()
        }
    }

    Dialog(
        onDismissRequest = {
            s3Client.stopSession(sendEnd = false)
            aiStudioClient.stopSession()
            captureManager.stopCapture()
            ttsManager.stop()
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = if (isCameraEnabled) Color.Black else MaterialTheme.colorScheme.surface
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Full-screen Camera2 preview behind Live controls (matches official Honor/Android Gemini Live)
                if (isCameraEnabled) {
                    LiveCameraPreview(
                        controller = cameraController,
                        useFrontCamera = useFrontCamera,
                        modifier = Modifier.fillMaxSize()
                    )
                    // Subtle top/bottom gradient scrims for readability
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .align(Alignment.TopCenter)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)
                                )
                            )
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f))
                                )
                            )
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    // Top Bar — Honor floating translucent controls when camera is ON
                    if (isCameraEnabled) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Subtle mode chip on left
                            Surface(
                                shape = CircleShape,
                                color = Color.Black.copy(alpha = 0.45f),
                                onClick = {
                                    val next = if (activeMode == VoiceRecognitionMode.GOOGLE_S3_STREAMING) {
                                        VoiceRecognitionMode.LOCAL_VAD_GEMINI
                                    } else {
                                        VoiceRecognitionMode.GOOGLE_S3_STREAMING
                                    }
                                    viewModel.setVoiceMode(next)
                                    activeMode = next
                                    s3Client.stopSession(sendEnd = false)
                                    if (liveState == LiveState.LISTENING) listenCycleKey++
                                }
                            ) {
                                Text(
                                    text = if (activeMode == VoiceRecognitionMode.GOOGLE_S3_STREAMING) "S3" else "VAD",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                // Flip Camera button
                                IconButton(
                                    onClick = { useFrontCamera = !useFrontCamera },
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.5f))
                                ) {
                                    Icon(
                                        Icons.Default.Cameraswitch,
                                        contentDescription = "Переключить камеру",
                                        tint = Color.White
                                    )
                                }

                                // Translucent pill: Captions (CC) + Close
                                Surface(
                                    shape = CircleShape,
                                    color = Color.Black.copy(alpha = 0.5f)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 4.dp)
                                    ) {
                                        IconButton(
                                            onClick = { showCaptions = !showCaptions },
                                            modifier = Modifier.size(42.dp)
                                        ) {
                                            Icon(
                                                if (showCaptions) Icons.Default.ClosedCaption else Icons.Default.ClosedCaptionOff,
                                                contentDescription = "Субтитры",
                                                tint = if (showCaptions) Color.White else Color.White.copy(alpha = 0.55f)
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                isCameraEnabled = false
                                                s3Client.stopSession(sendEnd = false)
                                                captureManager.stopCapture()
                                                ttsManager.stop()
                                                onDismiss()
                                            },
                                            modifier = Modifier.size(42.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Close,
                                                contentDescription = "Закрыть",
                                                tint = Color.White
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        // Standard top bar with live engine switcher chip
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(26.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Gemini Live",
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = when {
                                            useDirectAiStudio -> "AI Studio Audio Live (${aiStudioLiveModel.removePrefix("models/")})"
                                            activeMode == VoiceRecognitionMode.AI_STUDIO_LIVE_TRANSLATE -> "AI Studio STT (${aiStudioSttModel.removePrefix("models/")})"
                                            activeMode == VoiceRecognitionMode.GOOGLE_S3_STREAMING -> "Потоковый S3 (как в браузере)"
                                            else -> {
                                                val neural = if (captureManager.isNeuralEngineActive) "GoogleEndpointer" else "Адаптивный VAD"
                                                "Локальный VAD • $neural (${vadPauseMs} мс)"
                                            }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                FilterChip(
                                    selected = activeMode == VoiceRecognitionMode.GOOGLE_S3_STREAMING,
                                    onClick = {
                                        val next = if (activeMode == VoiceRecognitionMode.GOOGLE_S3_STREAMING) {
                                            VoiceRecognitionMode.LOCAL_VAD_GEMINI
                                        } else {
                                            VoiceRecognitionMode.GOOGLE_S3_STREAMING
                                        }
                                        viewModel.setVoiceMode(next)
                                        activeMode = next
                                        s3Client.stopSession(sendEnd = false)
                                        if (liveState == LiveState.LISTENING) {
                                            listenCycleKey++
                                        }
                                    },
                                    label = {
                                        Text(
                                            if (activeMode == VoiceRecognitionMode.GOOGLE_S3_STREAMING) "S3" else "VAD",
                                            fontSize = 12.sp,
                                            maxLines = 1
                                        )
                                    }
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                IconButton(
                                    onClick = {
                                        isCameraEnabled = false
                                        s3Client.stopSession(sendEnd = false)
                                        captureManager.stopCapture()
                                        ttsManager.stop()
                                        onDismiss()
                                    }
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Закрыть")
                                }
                            }
                        }
                    }

                if (voiceDebugEnabled && debugTelemetry.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                    ) {
                        Text(
                            text = debugTelemetry,
                            fontSize = 11.sp,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                // Center Pulsing Orb & Status (shrinks & moves up when Gemini is speaking so text gets full space)
                val isShowingAnswer = liveState == LiveState.SPEAKING && geminiResponseText.isNotBlank()
                val orbSize by animateDpAsState(
                    targetValue = if (isShowingAnswer) 76.dp else 176.dp,
                    animationSpec = tween(300),
                    label = "orbSize"
                )
                val iconSize by animateDpAsState(
                    targetValue = if (isShowingAnswer) 30.dp else 60.dp,
                    animationSpec = tween(300),
                    label = "iconSize"
                )

                val cleanDisplayResponse = remember(geminiResponseText) {
                    geminiResponseText
                        .replace(Regex("""<ElicitationsGroup[\s\S]*?</ElicitationsGroup>"""), "")
                        .replace(Regex("""[*_`#]+"""), "")
                        .replace(Regex("""\n{3,}"""), "\n\n")
                        .trim()
                }
                val responseScrollState = rememberScrollState()

                // Fallback word index when a device's TTS engine doesn't fire onRangeStart
                val responseWords = remember(cleanDisplayResponse) {
                    cleanDisplayResponse.split(Regex("""\s+""")).filter { it.isNotBlank() }
                }
                var fallbackWordIdx by remember(cleanDisplayResponse) { mutableIntStateOf(0) }

                LaunchedEffect(isShowingAnswer, ttsSpeakingId, ttsSpokenRange, cleanDisplayResponse) {
                    if (!isShowingAnswer) {
                        fallbackWordIdx = 0
                        return@LaunchedEffect
                    }
                    // If TTS fires real-time onRangeStart, scroll proportionally to spoken character offset
                    val range = ttsSpokenRange
                    if (range != null && ttsSpokenText.isNotEmpty()) {
                        val progress = (range.first.toFloat() / ttsSpokenText.length.toFloat()).coerceIn(0f, 1f)
                        if (responseScrollState.maxValue > 0) {
                            responseScrollState.animateScrollTo((responseScrollState.maxValue * progress).toInt())
                        }
                    } else if (ttsSpeakingId != null && responseWords.isNotEmpty()) {
                        // Smooth cadence fallback (~240 WPM ~ 250ms/word) when TTS doesn't report range
                        while (fallbackWordIdx < responseWords.lastIndex && ttsSpokenRange == null && ttsSpeakingId != null) {
                            delay(250)
                            fallbackWordIdx++
                            val progress = (fallbackWordIdx.toFloat() / responseWords.size.toFloat()).coerceIn(0f, 1f)
                            if (responseScrollState.maxValue > 0) {
                                responseScrollState.animateScrollTo((responseScrollState.maxValue * progress).toInt())
                            }
                        }
                    } else if (responseScrollState.maxValue > 0) {
                        // While streaming text before TTS starts, follow the bottom
                        responseScrollState.animateScrollTo(responseScrollState.maxValue)
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    verticalArrangement = when {
                        isCameraEnabled -> Arrangement.Bottom
                        isShowingAnswer -> Arrangement.Top
                        else -> Arrangement.Center
                    }
                ) {
                    if (!isCameraEnabled) {
                        val orbScale = when (liveState) {
                            LiveState.LISTENING -> (1f + currentAmplitude * 0.4f) * idlePulse
                            LiveState.THINKING -> idlePulse * 0.95f
                            LiveState.SPEAKING -> 1.04f * idlePulse
                        }

                        val gradientColors = when (liveState) {
                            LiveState.LISTENING -> listOf(
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.colorScheme.tertiary
                            )
                            LiveState.THINKING -> listOf(
                                MaterialTheme.colorScheme.secondary,
                                MaterialTheme.colorScheme.outline
                            )
                            LiveState.SPEAKING -> listOf(
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.colorScheme.secondary
                            )
                        }

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(orbSize)
                                .scale(orbScale)
                                .clip(CircleShape)
                                .background(Brush.radialGradient(gradientColors))
                                .clickable {
                                    if (liveState == LiveState.LISTENING) {
                                        triggerManualSend()
                                    }
                                }
                        ) {
                            Icon(
                                imageVector = when (liveState) {
                                    LiveState.LISTENING -> Icons.Default.Mic
                                    LiveState.THINKING -> Icons.Default.HourglassEmpty
                                    LiveState.SPEAKING -> Icons.Default.VolumeUp
                                },
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(iconSize)
                            )
                        }

                        Spacer(modifier = Modifier.height(if (isShowingAnswer) 10.dp else 24.dp))
                    }

                    if (!isCameraEnabled || showCaptions) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = when (liveState) {
                                    LiveState.LISTENING -> if (isCameraEnabled) "Камера активна • Слушаю..." else "Слушаю вас..."
                                    LiveState.THINKING -> "Gemini думает..."
                                    LiveState.SPEAKING -> "Gemini говорит..."
                                },
                                style = if (isShowingAnswer || isCameraEnabled) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isCameraEnabled) Color.White else MaterialTheme.colorScheme.primary,
                                textAlign = if (isShowingAnswer || isCameraEnabled) TextAlign.Start else TextAlign.Center,
                                modifier = Modifier.weight(1f)
                            )
                            FilterChip(
                                selected = liveAutoDetect,
                                onClick = { viewModel.setLiveAutoDetect(!liveAutoDetect) },
                                label = {
                                    Text(if (liveAutoDetect) "Авто" else "Вручную", fontSize = 11.sp)
                                },
                                modifier = Modifier.padding(end = if (isShowingAnswer && !isCameraEnabled) 6.dp else 0.dp)
                            )
                            if (isShowingAnswer && !isCameraEnabled) {
                                FilterChip(
                                    selected = isSpritzMode,
                                    onClick = { isSpritzMode = !isSpritzMode },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Speed,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    label = { Text("Spritz", fontSize = 12.sp) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        if (isShowingAnswer && isSpritzMode && !isCameraEnabled) {
                            // Spritz RSVP single-word display with ORP letter & red triangle underneath
                            val currentWord = remember(ttsSpokenRange, ttsSpokenText, fallbackWordIdx, responseWords) {
                                val r = ttsSpokenRange
                                if (r != null && r.first >= 0 && r.last < ttsSpokenText.length) {
                                    ttsSpokenText.substring(r.first, r.last + 1).trim()
                                } else {
                                    responseWords.getOrElse(fallbackWordIdx.coerceIn(0, (responseWords.size - 1).coerceAtLeast(0))) { "" }
                                }
                            }
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                ),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                SpritzWordView(
                                    word = currentWord,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 16.dp)
                                )
                            }
                        } else if (isShowingAnswer) {
                            // Wide, left-aligned, auto-scrolling response card
                            Card(
                                modifier = if (isCameraEnabled) {
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 220.dp)
                                } else {
                                    Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                },
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isCameraEnabled) Color.Black.copy(alpha = 0.62f)
                                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                ),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp)
                                        .verticalScroll(responseScrollState)
                                ) {
                                    Text(
                                        text = cleanDisplayResponse,
                                        style = MaterialTheme.typography.bodyLarge,
                                        lineHeight = 23.sp,
                                        textAlign = TextAlign.Start,
                                        color = if (isCameraEnabled) Color.White else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        } else {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = if (isCameraEnabled) 100.dp else 160.dp),
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isCameraEnabled) Color.Black.copy(alpha = 0.55f)
                                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                ),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp)
                                        .verticalScroll(rememberScrollState()),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = userSubtitle,
                                        style = MaterialTheme.typography.bodyMedium,
                                        textAlign = TextAlign.Center,
                                        color = if (isCameraEnabled) Color.White else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }

                // Bottom Aurora Action Pill (matches official Honor/Android Gemini Live)
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    shape = RoundedCornerShape(32.dp),
                    color = if (isCameraEnabled) Color.Black.copy(alpha = 0.62f)
                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                    tonalElevation = 4.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color(0xFF4285F4).copy(alpha = if (liveState == LiveState.LISTENING && !isMuted) 0.30f else 0.14f)
                                    )
                                )
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Camera toggle (ONLY inside running Live mode)
                        IconButton(
                            onClick = {
                                if (isCameraEnabled) {
                                    isCameraEnabled = false
                                } else {
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.CAMERA
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) {
                                        isCameraEnabled = true
                                    } else {
                                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                    }
                                }
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isCameraEnabled -> Color.White.copy(alpha = 0.25f)
                                        else -> MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)
                                    }
                                )
                        ) {
                            Icon(
                                if (isCameraEnabled) Icons.Default.Videocam else Icons.Default.VideocamOff,
                                contentDescription = if (isCameraEnabled) "Выключить камеру" else "Включить камеру",
                                tint = if (isCameraEnabled) Color.White else MaterialTheme.colorScheme.onSurface
                            )
                        }

                        // Mute / Unmute mic
                        IconButton(
                            onClick = {
                                isMuted = !isMuted
                                captureManager.setDucking(isMuted || (!useDirectAiStudio && liveState != LiveState.LISTENING))
                                if (liveState == LiveState.LISTENING) {
                                    userSubtitle = if (isMuted) "Микрофон выключен" else "Слушаю вас..."
                                }
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isMuted -> MaterialTheme.colorScheme.errorContainer
                                        isCameraEnabled -> Color.White.copy(alpha = 0.14f)
                                        else -> MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)
                                    }
                                )
                        ) {
                            Icon(
                                if (isMuted) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = if (isMuted) "Включить микрофон" else "Выключить микрофон",
                                tint = when {
                                    isMuted -> MaterialTheme.colorScheme.onErrorContainer
                                    isCameraEnabled -> Color.White
                                    else -> MaterialTheme.colorScheme.onSurface
                                }
                            )
                        }

                        // Primary action: Send now (when listening) / Instant Interrupt (when speaking)
                        Button(
                            onClick = {
                                if (liveState == LiveState.LISTENING && !isMuted) {
                                    triggerManualSend()
                                } else if (liveState == LiveState.SPEAKING) {
                                    if (useDirectAiStudio) {
                                        aiStudioClient.flushAudioTrack()
                                        captureManager.setDucking(isMuted)
                                        liveState = LiveState.LISTENING
                                        userSubtitle = "Слушаю вас..."
                                    } else {
                                        ttsManager.stop()
                                        resumeListening()
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (liveState == LiveState.SPEAKING) Color(0xFF3949AB) else MaterialTheme.colorScheme.primary,
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(24.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Icon(
                                if (liveState == LiveState.LISTENING) Icons.Default.ArrowUpward else Icons.Default.Stop,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (liveState == LiveState.LISTENING) "Отправить" else "Перебить",
                                fontSize = 13.sp
                            )
                        }

                        // End Live session
                        IconButton(
                            onClick = {
                                isCameraEnabled = false
                                s3Client.stopSession(sendEnd = false)
                                aiStudioClient.stopSession()
                                captureManager.stopCapture()
                                ttsManager.stop()
                                onDismiss()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.errorContainer)
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Завершить",
                                tint = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }
                }
            }
            }
        }
    }
}

/**
 * Spritz-style RSVP (Rapid Serial Visual Presentation) single-word display:
 * Locks the Optimal Recognition Point (ORP) letter in red directly above a red upward triangle.
 */
@Composable
private fun SpritzWordView(
    word: String,
    modifier: Modifier = Modifier
) {
    val clean = word.trim()
    val orpIndex = when {
        clean.length <= 1 -> 0
        clean.length <= 5 -> 1
        clean.length <= 9 -> 2
        clean.length <= 13 -> 3
        else -> 4
    }.coerceIn(0, (clean.length - 1).coerceAtLeast(0))

    val prefix = if (clean.isNotEmpty()) clean.substring(0, orpIndex) else ""
    val focusChar = if (clean.isNotEmpty()) clean[orpIndex].toString() else ""
    val suffix = if (clean.length > orpIndex + 1) clean.substring(orpIndex + 1) else ""
    val accentRed = Color(0xFFE53935)
    val guideColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Top guide line
        HorizontalDivider(color = guideColor, thickness = 1.dp)
        Spacer(modifier = Modifier.height(14.dp))

        // Word row locked on ORP letter (40% left / center ORP / 60% right)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = prefix,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.End,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = focusChar,
                fontSize = 34.sp,
                fontWeight = FontWeight.ExtraBold,
                color = accentRed,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = suffix,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Start,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.weight(1.45f)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Red upward focus triangle directly below ORP letter
        Row(modifier = Modifier.fillMaxWidth()) {
            Spacer(modifier = Modifier.weight(1f))
            Canvas(modifier = Modifier.size(width = 16.dp, height = 10.dp)) {
                val path = Path().apply {
                    moveTo(size.width / 2f, 0f)
                    lineTo(size.width, size.height)
                    lineTo(0f, size.height)
                    close()
                }
                drawPath(path = path, color = accentRed)
            }
            Spacer(modifier = Modifier.weight(1.45f))
        }

        Spacer(modifier = Modifier.height(10.dp))
        // Bottom guide line
        HorizontalDivider(color = guideColor, thickness = 1.dp)
    }
}
