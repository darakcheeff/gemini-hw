package com.gemini.hw.nativeapp.ui.components

import androidx.compose.animation.core.*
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.gemini.hw.nativeapp.audio.HybridVoiceCaptureManager
import com.gemini.hw.nativeapp.audio.TtsManager
import com.gemini.hw.nativeapp.audio.VoiceInputManager
import com.gemini.hw.nativeapp.audio.VoiceRecognitionMode
import com.gemini.hw.nativeapp.viewmodel.MainViewModel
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

    // Active engine can auto-fallback from S3 to Local VAD if S3 fails
    var activeMode by remember(voiceMode) { mutableStateOf(voiceMode) }
    var liveState by remember { mutableStateOf(LiveState.LISTENING) }
    var userSubtitle by remember { mutableStateOf("Говорите, Gemini слушает...") }
    var geminiResponseText by remember { mutableStateOf("") }
    var currentAmplitude by remember { mutableFloatStateOf(0f) }
    var listenCycleKey by remember { mutableIntStateOf(0) }

    val captureManager = remember(vadPauseMs) {
        HybridVoiceCaptureManager(
            context = context,
            pauseSilenceChunks = (vadPauseMs / 100).coerceIn(5, 18)
        )
    }
    val s3Client = remember { viewModel.createS3StreamingClient() }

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
        userSubtitle = statusText
        captureManager.setDucking(false)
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

        viewModel.sendLiveTextMessage(
            recognizedText = clean,
            onStreamingChunk = { chunk ->
                liveState = LiveState.SPEAKING
                geminiResponseText = chunk
            },
            onDone = { fullAnswer ->
                liveState = LiveState.SPEAKING
                geminiResponseText = fullAnswer
                ttsManager.speak("live_msg_${System.currentTimeMillis()}", fullAnswer) {
                    resumeListening()
                }
            },
            onError = { err ->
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

        viewModel.sendLiveAudioMessage(
            audioFile = wavFile,
            mimeType = "audio/wav",
            onStreamingChunk = { chunk ->
                liveState = LiveState.SPEAKING
                geminiResponseText = chunk
            },
            onDone = { fullAnswer ->
                liveState = LiveState.SPEAKING
                geminiResponseText = fullAnswer
                ttsManager.speak("live_msg_${System.currentTimeMillis()}", fullAnswer) {
                    resumeListening()
                }
            },
            onError = { err ->
                resumeListening("Ошибка: $err")
            }
        )
    }

    fun triggerManualSend() {
        if (liveState != LiveState.LISTENING) return
        if (activeMode == VoiceRecognitionMode.GOOGLE_S3_STREAMING) {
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

    // Start/restart listening cycle whenever liveState == LISTENING or mode changes
    LaunchedEffect(liveState, activeMode, listenCycleKey) {
        if (liveState != LiveState.LISTENING) return@LaunchedEffect

        if (!captureManager.isActiveCapture) {
            captureManager.startCapture { err ->
                userSubtitle = err
            }
        }
        captureManager.setDucking(false)

        // Collect live RMS amplitude for orb animation
        val rmsJob = launch {
            captureManager.waveformRmsFlow.collect { amp ->
                currentAmplitude = amp
            }
        }

        if (activeMode == VoiceRecognitionMode.GOOGLE_S3_STREAMING) {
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

            // Stream 16 kHz PCM chunks straight into Google S3 WebChannel
            val streamJob = launch {
                captureManager.audioChunkFlow.collect { pcm ->
                    if (liveState == LiveState.LISTENING) {
                        s3Client.sendPcmChunk(pcm)
                    }
                }
            }
            // Local VAD safety net: if user finishes speaking and S3 hasn't closed yet, flush S3
            val vadFlushJob = launch {
                captureManager.completedPhraseWavFlow.collect { wav ->
                    wav.delete()
                    if (liveState == LiveState.LISTENING) {
                        s3Client.finishAudioInput()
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
            captureManager.stopCapture()
            ttsManager.stop()
        }
    }

    Dialog(
        onDismissRequest = {
            s3Client.stopSession(sendEnd = false)
            captureManager.stopCapture()
            ttsManager.stop()
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Top Bar with live engine switcher chip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "Gemini Live",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (activeMode == VoiceRecognitionMode.GOOGLE_S3_STREAMING) {
                                    "Потоковый S3 (как в браузере)"
                                } else {
                                    val neural = if (captureManager.isNeuralEngineActive) "GoogleEndpointer" else "Адаптивный VAD"
                                    "Локальный VAD • $neural (${vadPauseMs} мс)"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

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
                                    fontSize = 12.sp
                                )
                            }
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        IconButton(
                            onClick = {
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

                // Center Pulsing Orb & Status
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.Center
                ) {
                    val orbScale = when (liveState) {
                        LiveState.LISTENING -> (1f + currentAmplitude * 0.4f) * idlePulse
                        LiveState.THINKING -> idlePulse * 0.95f
                        LiveState.SPEAKING -> 1.08f * idlePulse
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
                            .size(190.dp)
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
                            modifier = Modifier.size(64.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(32.dp))

                    Text(
                        text = when (liveState) {
                            LiveState.LISTENING -> "Слушаю вас..."
                            LiveState.THINKING -> "Gemini думает..."
                            LiveState.SPEAKING -> "Gemini говорит..."
                        },
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Card(
                        modifier = Modifier
                            .fillMaxWidth(0.9f)
                            .heightIn(max = 180.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        ),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp)
                                .verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = if (liveState == LiveState.SPEAKING && geminiResponseText.isNotBlank()) {
                                    geminiResponseText
                                } else {
                                    userSubtitle
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                // Bottom Action Controls
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            if (liveState == LiveState.LISTENING) {
                                triggerManualSend()
                            } else if (liveState == LiveState.SPEAKING) {
                                ttsManager.stop()
                                resumeListening()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        shape = RoundedCornerShape(24.dp)
                    ) {
                        Icon(
                            if (liveState == LiveState.LISTENING) Icons.Default.Check else Icons.Default.SkipNext,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (liveState == LiveState.LISTENING) "Отправить" else "Продолжить")
                    }

                    IconButton(
                        onClick = {
                            s3Client.stopSession(sendEnd = false)
                            captureManager.stopCapture()
                            ttsManager.stop()
                            onDismiss()
                        },
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Icon(
                            Icons.Default.CallEnd,
                            contentDescription = "Завершить",
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
            }
        }
    }
}
