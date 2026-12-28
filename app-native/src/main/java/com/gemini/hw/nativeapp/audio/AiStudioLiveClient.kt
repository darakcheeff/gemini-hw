package com.gemini.hw.nativeapp.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import android.util.Log
import com.gemini.hw.core.network.NetworkDebugLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * AI Studio BidiGenerateContent WebSocket client (modeled on darakcheeff/liveTranslate).
 * Works on Huawei devices without GMS using an optional AI Studio API key.
 *
 * Supports two modes:
 * 1. Real-time STT (`startSttSession`): streams 16 kHz PCM to `live-translate` (Gemini 4 / 3.8 / 3.5)
 *    and emits live `inputTranscription` / `outputTranscription` chunks for chat dictation & Live STT.
 * 2. Direct Audio Live (`startDirectLiveSession`): full real-time audio-to-audio dialogue (24 kHz PCM
 *    playback via AudioTrack, native server-side `interrupted` barge-in, live user & model transcripts
 *    so the caller can save every turn into the chat history).
 */
class AiStudioLiveClient {
    companion object {
        private const val TAG = "AiStudioLive"
        private const val WS_BASE =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContent"
        private const val MODELS_URL =
            "https://generativelanguage.googleapis.com/v1beta/models"
        private const val OUTPUT_SAMPLE_RATE = 24000

        /**
         * Discovers all bidiGenerateContent-capable models available for the given AI Studio API key,
         * prioritizing newest Gemini 4 / 3.8 / 3.5 / 2.5 models.
         */
        suspend fun discoverBidiModels(apiKey: String): Result<Pair<List<String>, List<String>>> =
            withContext(Dispatchers.IO) {
                if (apiKey.isBlank()) return@withContext Result.failure(IllegalArgumentException("Пустой API ключ"))
                val t0 = System.currentTimeMillis()
                try {
                    val http = OkHttpClient.Builder()
                        .connectTimeout(15, TimeUnit.SECONDS)
                        .readTimeout(20, TimeUnit.SECONDS)
                        .build()
                    val req = Request.Builder().url("$MODELS_URL?key=${apiKey.trim()}").get().build()
                    http.newCall(req).execute().use { resp ->
                        val body = resp.body?.string().orEmpty()
                        NetworkDebugLog.log(
                            event = "AISTUDIO_MODELS",
                            target = "v1beta/models",
                            ttfbMs = System.currentTimeMillis() - t0,
                            code = resp.code,
                            isError = !resp.isSuccessful
                        )
                        if (!resp.isSuccessful) {
                            return@withContext Result.failure(IllegalStateException("HTTP ${resp.code}: ${body.take(120)}"))
                        }
                        val root = JSONObject(body)
                        val arr = root.optJSONArray("models") ?: JSONArray()
                        val bidi = mutableListOf<String>()
                        for (i in 0 until arr.length()) {
                            val m = arr.optJSONObject(i) ?: continue
                            val name = m.optString("name", "")
                            val methods = m.optJSONArray("supportedGenerationMethods") ?: continue
                            var supportsBidi = false
                            for (j in 0 until methods.length()) {
                                if (methods.optString(j).contains("bidi", ignoreCase = true)) {
                                    supportsBidi = true
                                    break
                                }
                            }
                            if (supportsBidi && name.isNotBlank()) {
                                bidi.add(name)
                            }
                        }

                        fun versionScore(m: String): Int = when {
                            m.contains("gemini-4") -> 400
                            m.contains("gemini-3.8") -> 380
                            m.contains("gemini-3.5") -> 350
                            m.contains("gemini-3") -> 300
                            m.contains("gemini-2.5") -> 250
                            else -> 100
                        } + (if (m.contains("latest")) 10 else 0)

                        val translateModels = bidi
                            .filter { it.contains("translate", ignoreCase = true) }
                            .sortedByDescending(::versionScore)
                            .ifEmpty {
                                listOf(
                                    "models/gemini-4-live-translate-preview",
                                    "models/gemini-3.8-live-translate-preview",
                                    "models/gemini-3.5-live-translate-preview"
                                )
                            }
                        val liveModels = bidi
                            .filter { !it.contains("translate", ignoreCase = true) }
                            .sortedByDescending(::versionScore)
                            .ifEmpty {
                                listOf(
                                    "models/gemini-4-live-preview",
                                    "models/gemini-3.8-live-preview",
                                    "models/gemini-2.5-flash-native-audio-latest"
                                )
                            }
                        Result.success(translateModels to liveModels)
                    }
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
    }

    private val wsClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(true)
        .build()

    @Volatile
    private var activeWs: WebSocket? = null
    private val isConnected = AtomicBoolean(false)
    private val isSetupComplete = AtomicBoolean(false)
    private val isClosedManually = AtomicBoolean(false)

    private var audioTrack: AudioTrack? = null
    private val audioLock = Any()

    /**
     * Real-time STT session using `gemini-*-live-translate-*` (or any bidi model).
     * Streams 16 kHz PCM in and delivers live transcript updates.
     */
    fun startSttSession(
        apiKey: String,
        modelName: String,
        languageCode: String = "ru",
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        if (apiKey.isBlank()) {
            onError("Не указан API ключ AI Studio")
            return false
        }
        stopSession()
        isClosedManually.set(false)
        isConnected.set(false)
        isSetupComplete.set(false)

        val normalizedModel = if (modelName.startsWith("models/")) modelName else "models/$modelName"
        val isTranslateModel = normalizedModel.contains("translate", ignoreCase = true)
        val transcriptBuf = StringBuilder()

        val req = Request.Builder()
            .url("$WS_BASE?key=${apiKey.trim()}")
            .build()

        activeWs = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                isConnected.set(true)
                val setup = JSONObject().apply {
                    put("model", normalizedModel)
                    put("generationConfig", JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                        if (isTranslateModel) {
                            put("translationConfig", JSONObject().apply {
                                put("targetLanguageCode", languageCode)
                                put("echoTargetLanguage", false)
                            })
                        }
                    })
                    put("inputAudioTranscription", JSONObject())
                    put("outputAudioTranscription", JSONObject())
                    if (!isTranslateModel) {
                        put("systemInstruction", JSONObject().apply {
                            put("parts", JSONArray().put(JSONObject().put("text", "Повторяй речь пользователя дословно, ничего не добавляй.")))
                        })
                    }
                }
                webSocket.send(JSONObject().put("setup", setup).toString())
                NetworkDebugLog.log("AISTUDIO_STT", normalizedModel, code = response.code)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleSttJson(bytes.utf8())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleSttJson(text)
            }

            private fun handleSttJson(raw: String) {
                try {
                    val obj = JSONObject(raw)
                    if (obj.has("setupComplete")) {
                        isSetupComplete.set(true)
                        return
                    }
                    val sc = obj.optJSONObject("serverContent") ?: return
                    val inText = sc.optJSONObject("inputTranscription")?.optString("text", "").orEmpty()
                    val outText = sc.optJSONObject("outputTranscription")?.optString("text", "").orEmpty()
                    val piece = inText.ifBlank { outText }
                    if (piece.isNotBlank()) {
                        transcriptBuf.append(piece)
                        val cur = transcriptBuf.toString().trim()
                        if (cur.isNotBlank()) onPartial(cur)
                    }
                    if (sc.optBoolean("turnComplete", false)) {
                        val finalText = transcriptBuf.toString().trim()
                        transcriptBuf.setLength(0)
                        if (finalText.isNotBlank()) {
                            onFinal(finalText)
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "STT parse error: ${e.message}")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                isConnected.set(false)
                if (!isClosedManually.get() && webSocket === activeWs) {
                    val msg = "HTTP ${response?.code ?: 0}: ${t.message ?: "WebSocket error"}"
                    NetworkDebugLog.log("AISTUDIO_ERR", normalizedModel, note = msg, isError = true)
                    onError(msg)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isConnected.set(false)
                if (!isClosedManually.get() && webSocket === activeWs && code != 1000) {
                    onError("Соединение закрыто ($code): $reason")
                }
            }
        })
        return true
    }

    /**
     * Full direct audio-to-audio Gemini Live session (24 kHz PCM playback + native server barge-in +
     * live user & model transcripts so every turn can be saved into chat history).
     */
    fun startDirectLiveSession(
        apiKey: String,
        modelName: String,
        contextSummary: String = "",
        voiceName: String = "Aoede",
        onConnected: () -> Unit,
        onUserTranscript: (String) -> Unit,
        onModelTranscript: (String) -> Unit,
        onInterrupted: () -> Unit,
        onTurnComplete: (userText: String, modelText: String) -> Unit,
        onError: (String) -> Unit
    ): Boolean {
        if (apiKey.isBlank()) {
            onError("Не указан API ключ AI Studio")
            return false
        }
        stopSession()
        isClosedManually.set(false)
        isConnected.set(false)
        isSetupComplete.set(false)
        initAudioTrack()

        val normalizedModel = if (modelName.startsWith("models/")) modelName else "models/$modelName"
        val userBuf = StringBuilder()
        val modelBuf = StringBuilder()

        val sysPrompt = buildString {
            append("Ты голосовой ассистент Gemini. Отвечай на языке пользователя, естественно и по делу.")
            if (contextSummary.isNotBlank()) {
                append("\n\nКонтекст предыдущей переписки:\n")
                append(contextSummary.takeLast(2500))
            }
        }

        val req = Request.Builder()
            .url("$WS_BASE?key=${apiKey.trim()}")
            .build()

        activeWs = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                isConnected.set(true)
                val setup = JSONObject().apply {
                    put("model", normalizedModel)
                    put("generationConfig", JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        put("speechConfig", JSONObject().apply {
                            put("voiceConfig", JSONObject().apply {
                                put("prebuiltVoiceConfig", JSONObject().put("voiceName", voiceName))
                            })
                        })
                    })
                    put("systemInstruction", JSONObject().apply {
                        put("parts", JSONArray().put(JSONObject().put("text", sysPrompt)))
                    })
                    put("inputAudioTranscription", JSONObject())
                    put("outputAudioTranscription", JSONObject())
                }
                webSocket.send(JSONObject().put("setup", setup).toString())
                NetworkDebugLog.log("AISTUDIO_LIVE", normalizedModel, code = response.code)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleLiveJson(bytes.utf8())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleLiveJson(text)
            }

            private fun handleLiveJson(raw: String) {
                try {
                    val obj = JSONObject(raw)
                    if (obj.has("setupComplete")) {
                        isSetupComplete.set(true)
                        onConnected()
                        return
                    }
                    val sc = obj.optJSONObject("serverContent") ?: return

                    if (sc.optBoolean("interrupted", false)) {
                        flushAudioTrack()
                        onInterrupted()
                    }

                    sc.optJSONObject("inputTranscription")?.optString("text", "")?.takeIf { it.isNotBlank() }?.let { t ->
                        userBuf.append(t)
                        onUserTranscript(userBuf.toString().trim())
                    }

                    sc.optJSONObject("outputTranscription")?.optString("text", "")?.takeIf { it.isNotBlank() }?.let { t ->
                        modelBuf.append(t)
                        onModelTranscript(modelBuf.toString().trim())
                    }

                    val parts = sc.optJSONObject("modelTurn")?.optJSONArray("parts")
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val p = parts.optJSONObject(i) ?: continue
                            val inline = p.optJSONObject("inlineData")
                            val b64 = inline?.optString("data", "").orEmpty()
                            if (b64.isNotEmpty()) {
                                val pcm = Base64.decode(b64, Base64.DEFAULT)
                                writePcmAudio(pcm)
                            }
                        }
                    }

                    if (sc.optBoolean("turnComplete", false)) {
                        val u = userBuf.toString().trim()
                        val m = modelBuf.toString().trim()
                        userBuf.setLength(0)
                        modelBuf.setLength(0)
                        onTurnComplete(u, m)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Live parse error: ${e.message}")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                isConnected.set(false)
                if (!isClosedManually.get() && webSocket === activeWs) {
                    val msg = "HTTP ${response?.code ?: 0}: ${t.message ?: "WebSocket error"}"
                    NetworkDebugLog.log("AISTUDIO_ERR", normalizedModel, note = msg, isError = true)
                    onError(msg)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isConnected.set(false)
                if (!isClosedManually.get() && webSocket === activeWs && code != 1000) {
                    onError("Соединение закрыто ($code): $reason")
                }
            }
        })
        return true
    }

    fun sendPcmChunk(pcm16k: ByteArray) {
        val ws = activeWs ?: return
        if (!isConnected.get()) return
        if (ws.queueSize() > 24 * 1024) return
        val b64 = Base64.encodeToString(pcm16k, Base64.NO_WRAP)
        val payload = JSONObject().put(
            "realtimeInput",
            JSONObject().put(
                "mediaChunks",
                JSONArray().put(
                    JSONObject()
                        .put("mimeType", "audio/pcm;rate=16000")
                        .put("data", b64)
                )
            )
        ).toString()
        ws.send(payload)
    }

    fun sendActivityEnd() {
        val ws = activeWs ?: return
        if (!isConnected.get()) return
        val payload = JSONObject().put(
            "realtimeInput",
            JSONObject().put("activityEnd", JSONObject())
        ).toString()
        ws.send(payload)
    }

    fun flushAudioTrack() {
        synchronized(audioLock) {
            try {
                audioTrack?.pause()
                audioTrack?.flush()
                audioTrack?.play()
            } catch (_: Exception) {}
        }
    }

    private fun initAudioTrack() {
        synchronized(audioLock) {
            releaseAudioTrack()
            val minBuf = AudioTrack.getMinBufferSize(
                OUTPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(OUTPUT_SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf * 2, 8192))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build().apply { play() }
        }
    }

    private fun writePcmAudio(pcm: ByteArray) {
        synchronized(audioLock) {
            try {
                audioTrack?.write(pcm, 0, pcm.size)
            } catch (_: Exception) {}
        }
    }

    private fun releaseAudioTrack() {
        synchronized(audioLock) {
            try {
                audioTrack?.stop()
                audioTrack?.release()
            } catch (_: Exception) {}
            audioTrack = null
        }
    }

    fun stopSession() {
        isClosedManually.set(true)
        isConnected.set(false)
        isSetupComplete.set(false)
        try {
            activeWs?.close(1000, "Stopped")
        } catch (_: Exception) {}
        activeWs = null
        releaseAudioTrack()
    }
}
