package com.gemini.hw.nativeapp.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import java.util.concurrent.ConcurrentLinkedQueue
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
 *    playback via AudioTrack, native server-side `interrupted` barge-in, optional 1 FPS camera frames,
 *    and live user & model transcripts so the caller can save every turn into the chat history).
 */
class AiStudioLiveClient(private val context: Context? = null) {
    companion object {
        private const val TAG = "AiStudioLive"
        private const val WS_BASE =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContent"
        private const val MODELS_URL_BETA =
            "https://generativelanguage.googleapis.com/v1beta/models"
        private const val MODELS_URL_ALPHA =
            "https://generativelanguage.googleapis.com/v1alpha/models"
        private const val OUTPUT_SAMPLE_RATE = 24000

        /**
         * Discovers ALL bidiGenerateContent-capable models available for the given AI Studio API key
         * across both v1alpha and v1beta with full pagination (pageSize=1000 + nextPageToken),
         * prioritizing newest Gemini 4 / 3.8 / 3.5 / 3.1 / 3.0 / 2.5 models.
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
                    val key = apiKey.trim()
                    val bidiSet = LinkedHashSet<String>()
                    var lastErr: String? = null
                    var anySuccess = false

                    suspend fun fetchAllPages(baseUrl: String, label: String) {
                        var pageToken: String? = null
                        var pages = 0
                        while (pages < 10) {
                            pages++
                            val url = buildString {
                                append(baseUrl)
                                append("?pageSize=1000&key=")
                                append(key)
                                if (!pageToken.isNullOrBlank()) {
                                    append("&pageToken=")
                                    append(java.net.URLEncoder.encode(pageToken, "UTF-8"))
                                }
                            }
                            val req = Request.Builder().url(url).get().build()
                            http.newCall(req).execute().use { resp ->
                                val body = resp.body?.string().orEmpty()
                                NetworkDebugLog.log(
                                    event = "AISTUDIO_MODELS",
                                    target = "$label (p$pages)",
                                    ttfbMs = System.currentTimeMillis() - t0,
                                    code = resp.code,
                                    isError = !resp.isSuccessful
                                )
                                if (!resp.isSuccessful) {
                                    lastErr = "HTTP ${resp.code}: ${body.take(120)}"
                                    return
                                }
                                anySuccess = true
                                val root = JSONObject(body)
                                val arr = root.optJSONArray("models") ?: JSONArray()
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
                                    if (supportsBidi && name.isNotBlank() && !name.contains("transcribe", ignoreCase = true)) {
                                        bidiSet.add(name)
                                    }
                                }
                                pageToken = root.optString("nextPageToken", "").takeIf { it.isNotBlank() }
                                if (pageToken == null) return
                            }
                        }
                    }

                    fetchAllPages(MODELS_URL_ALPHA, "v1alpha/models")
                    fetchAllPages(MODELS_URL_BETA, "v1beta/models")

                    if (!anySuccess) {
                        return@withContext Result.failure(IllegalStateException(lastErr ?: "Не удалось загрузить модели"))
                    }

                    val bidi = bidiSet.toList()
                    NetworkDebugLog.log(
                        event = "AISTUDIO_MODELS",
                        target = "bidi_total=${bidi.size}",
                        ttfbMs = System.currentTimeMillis() - t0,
                        note = bidi.joinToString(",") { it.removePrefix("models/") }.take(180)
                    )

                    fun versionScore(m: String): Int {
                        val lower = m.lowercase()
                        val verMatch = Regex("gemini-(\\d+)(?:\\.(\\d+))?").find(lower)
                        val major = verMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
                        val minor = verMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
                        var score = major * 1000 + minor * 100
                        if (lower.contains("latest")) score += 30
                        if (lower.contains("native-audio")) score += 20
                        if (lower.contains("live")) score += 10
                        return score
                    }

                    val translateModels = bidi
                        .filter { it.contains("translate", ignoreCase = true) }
                        .sortedByDescending(::versionScore)
                        .ifEmpty {
                            listOf(
                                "models/gemini-3.5-live-translate-preview",
                                "models/gemini-2.5-flash-native-audio-latest"
                            )
                        }
                    val liveModels = bidi
                        .filter { !it.contains("translate", ignoreCase = true) }
                        .sortedByDescending(::versionScore)
                        .ifEmpty {
                            listOf(
                                "models/gemini-2.5-flash-native-audio-latest",
                                "models/gemini-2.5-flash-native-audio-preview-12-2025",
                                "models/gemini-2.0-flash-exp"
                            )
                        }
                    Result.success(translateModels to liveModels)
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }

        private fun normalizeModel(name: String): String {
            val trimmed = name.trim()
            return if (trimmed.startsWith("models/")) trimmed else "models/$trimmed"
        }

        private fun isGemini3OrNewer(modelName: String): Boolean {
            val verMatch = Regex("gemini-(\\d+)").find(modelName.lowercase())
            val major = verMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 2
            return major >= 3
        }

        private fun buildThinkingConfig(modelName: String): JSONObject =
            if (isGemini3OrNewer(modelName)) {
                JSONObject().put("thinkingLevel", "minimal")
            } else {
                JSONObject().put("thinkingBudget", 0)
            }

        private fun buildFallbackChain(requestedModel: String, isStt: Boolean): List<String> {
            val defaults = if (isStt) {
                listOf(
                    "models/gemini-3.5-live-translate-preview",
                    "models/gemini-2.5-flash-native-audio-latest"
                )
            } else {
                listOf(
                    "models/gemini-4-live",
                    "models/gemini-3.8-live",
                    "models/gemini-3.1-flash-live-preview",
                    "models/gemini-2.5-flash-native-audio-latest",
                    "models/gemini-2.0-flash-exp"
                )
            }
            val list = mutableListOf<String>()
            if (requestedModel.isNotBlank()) list.add(normalizeModel(requestedModel))
            for (d in defaults) {
                if (d !in list) list.add(d)
            }
            return list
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
    @Volatile
    private var activeModelName: String = ""
    private val isConnected = AtomicBoolean(false)
    private val isSetupComplete = AtomicBoolean(false)
    private val isClosedManually = AtomicBoolean(false)
    private val loggedFirstTx = AtomicBoolean(false)
    private val loggedFirstRx = AtomicBoolean(false)

    private var audioTrack: AudioTrack? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null
    private val audioLock = Any()
    private val pcmQueue = ConcurrentLinkedQueue<ByteArray>()
    private val isPlaybackRunning = AtomicBoolean(false)
    private val isPlaybackActive = AtomicBoolean(false)
    @Volatile
    private var playbackThread: Thread? = null
    @Volatile
    private var onPlaybackActiveChanged: ((Boolean) -> Unit)? = null
    @Volatile
    private var isHeadsetConnectedNow: Boolean = false
    @Volatile
    private var savedVoiceCallVolume: Int = -1

    fun isHeadsetOutputActive(): Boolean = isHeadsetConnectedNow

    /**
     * Real-time STT session using `gemini-*-live-translate-*` (or any bidi model).
     * Streams 16 kHz PCM in and delivers live transcript updates.
     * Automatically fails over across fallback models if setup is rejected.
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
        val candidates = buildFallbackChain(modelName, isStt = true)
        connectSttCandidate(
            apiKey = apiKey.trim(),
            candidates = candidates,
            index = 0,
            languageCode = languageCode,
            onPartial = onPartial,
            onFinal = onFinal,
            onError = onError
        )
        return true
    }

    private fun connectSttCandidate(
        apiKey: String,
        candidates: List<String>,
        index: Int,
        languageCode: String,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (isClosedManually.get()) return
        val normalizedModel = candidates[index]
        val isTranslateModel = normalizedModel.contains("translate", ignoreCase = true)
        val transcriptBuf = StringBuilder()
        isConnected.set(false)
        isSetupComplete.set(false)
        loggedFirstTx.set(false)
        loggedFirstRx.set(false)
        activeModelName = normalizedModel

        val req = Request.Builder()
            .url("$WS_BASE?key=$apiKey")
            .build()

        val wsRef = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== activeWs) return
                isConnected.set(true)
                val setup = JSONObject().apply {
                    put("model", normalizedModel)
                    put("generationConfig", JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        if (!isTranslateModel || !isGemini3OrNewer(normalizedModel)) {
                            put("thinkingConfig", buildThinkingConfig(normalizedModel))
                        }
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
                        NetworkDebugLog.log("AISTUDIO_SETUP_OK", normalizedModel, note = "stt ready")
                        return
                    }
                    if (obj.has("error")) {
                        val errMsg = obj.optJSONObject("error")?.optString("message", raw.take(120)) ?: raw.take(120)
                        NetworkDebugLog.log("AISTUDIO_ERR", normalizedModel, note = errMsg, isError = true)
                        return
                    }
                    val sc = obj.optJSONObject("serverContent") ?: return
                    if (loggedFirstRx.compareAndSet(false, true)) {
                        NetworkDebugLog.log("AISTUDIO_RX_FIRST", normalizedModel, note = raw.take(120))
                    }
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

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Log.w(TAG, "STT server closing ($normalizedModel): $code ($reason)")
                NetworkDebugLog.log("AISTUDIO_CLOSE", normalizedModel, code = code, note = reason.take(120), isError = code != 1000)
                webSocket.close(1000, null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== activeWs) return
                val wasReady = isSetupComplete.get()
                isConnected.set(false)
                isSetupComplete.set(false)
                if (!isClosedManually.get()) {
                    val msg = "HTTP ${response?.code ?: 0}: ${t.message ?: "WebSocket error"}"
                    NetworkDebugLog.log("AISTUDIO_ERR", normalizedModel, note = msg, isError = true)
                    if (!wasReady && index + 1 < candidates.size) {
                        connectSttCandidate(apiKey, candidates, index + 1, languageCode, onPartial, onFinal, onError)
                    } else {
                        onError(msg)
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== activeWs) return
                val wasReady = isSetupComplete.get()
                isConnected.set(false)
                isSetupComplete.set(false)
                if (!isClosedManually.get() && code != 1000) {
                    if (!wasReady && index + 1 < candidates.size) {
                        NetworkDebugLog.log("AISTUDIO_FALLBACK", candidates[index + 1], note = "from $normalizedModel ($code)")
                        connectSttCandidate(apiKey, candidates, index + 1, languageCode, onPartial, onFinal, onError)
                    } else {
                        onError("Соединение закрыто ($code): $reason")
                    }
                }
            }
        })
        activeWs = wsRef
    }

    /**
     * Full direct audio-to-audio Gemini Live session (24 kHz PCM playback + native server barge-in +
     * live user & model transcripts so every turn can be saved into chat history).
     * Automatically fails over to the next working model if setup is rejected.
     */
    fun startDirectLiveSession(
        apiKey: String,
        modelName: String,
        contextSummary: String = "",
        voiceName: String = "Aoede",
        onStatus: (String) -> Unit = {},
        onConnected: (activeModel: String) -> Unit,
        onUserTranscript: (String) -> Unit,
        onModelTranscript: (String) -> Unit,
        onPlaybackChanged: (isPlaying: Boolean) -> Unit = {},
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
        onPlaybackActiveChanged = onPlaybackChanged
        initAudioTrack()

        val sysPrompt = buildString {
            append("Ты голосовой ассистент Gemini. Отвечай на языке пользователя, естественно и по делу.")
            if (contextSummary.isNotBlank()) {
                append("\n\nКонтекст предыдущей переписки:\n")
                append(contextSummary.takeLast(2500))
            }
        }
        val candidates = buildFallbackChain(modelName, isStt = false)
        connectDirectLiveCandidate(
            apiKey = apiKey.trim(),
            candidates = candidates,
            index = 0,
            sysPrompt = sysPrompt,
            voiceName = voiceName,
            onStatus = onStatus,
            onConnected = onConnected,
            onUserTranscript = onUserTranscript,
            onModelTranscript = onModelTranscript,
            onInterrupted = onInterrupted,
            onTurnComplete = onTurnComplete,
            onError = onError
        )
        return true
    }

    private fun connectDirectLiveCandidate(
        apiKey: String,
        candidates: List<String>,
        index: Int,
        sysPrompt: String,
        voiceName: String,
        includeThinkingConfig: Boolean = true,
        onStatus: (String) -> Unit,
        onConnected: (activeModel: String) -> Unit,
        onUserTranscript: (String) -> Unit,
        onModelTranscript: (String) -> Unit,
        onInterrupted: () -> Unit,
        onTurnComplete: (userText: String, modelText: String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (isClosedManually.get()) return
        val normalizedModel = candidates[index]
        val shortName = normalizedModel.substringAfter("models/")
        val userBuf = StringBuilder()
        val modelBuf = StringBuilder()
        isConnected.set(false)
        isSetupComplete.set(false)
        loggedFirstTx.set(false)
        loggedFirstRx.set(false)
        activeModelName = normalizedModel
        onStatus("Подключение к $shortName...")

        val req = Request.Builder()
            .url("$WS_BASE?key=$apiKey")
            .build()

        val wsRef = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (webSocket !== activeWs) return
                isConnected.set(true)
                val setup = JSONObject().apply {
                    put("model", normalizedModel)
                    put("generationConfig", JSONObject().apply {
                        put("responseModalities", JSONArray().put("AUDIO"))
                        if (includeThinkingConfig) {
                            put("thinkingConfig", buildThinkingConfig(normalizedModel))
                        }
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
                        NetworkDebugLog.log("AISTUDIO_SETUP_OK", normalizedModel, note = "live ready")
                        onConnected(normalizedModel)
                        return
                    }
                    if (obj.has("error") || obj.has("goAway")) {
                        NetworkDebugLog.log("AISTUDIO_MSG", normalizedModel, note = raw.take(140), isError = true)
                        return
                    }
                    val sc = obj.optJSONObject("serverContent") ?: return
                    if (loggedFirstRx.compareAndSet(false, true)) {
                        NetworkDebugLog.log("AISTUDIO_RX_FIRST", normalizedModel, note = raw.take(120))
                    }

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
                    val hadOutputTranscript = !sc.optJSONObject("outputTranscription")?.optString("text", "").isNullOrBlank()
                    if (parts != null) {
                        for (i in 0 until parts.length()) {
                            val p = parts.optJSONObject(i) ?: continue
                            val inline = p.optJSONObject("inlineData")
                            val b64 = inline?.optString("data", "").orEmpty()
                            if (b64.isNotEmpty()) {
                                val pcm = Base64.decode(b64, Base64.DEFAULT)
                                writePcmAudio(pcm)
                            }
                            if (!hadOutputTranscript && !p.optBoolean("thought", false)) {
                                val txt = p.optString("text", "")
                                if (txt.isNotBlank()) {
                                    modelBuf.append(txt)
                                    onModelTranscript(modelBuf.toString().trim())
                                }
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

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Log.w(TAG, "Live server closing ($normalizedModel): $code ($reason)")
                NetworkDebugLog.log("AISTUDIO_CLOSE", normalizedModel, code = code, note = reason.take(140), isError = code != 1000)
                webSocket.close(1000, null)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (webSocket !== activeWs) return
                val wasReady = isSetupComplete.get()
                isConnected.set(false)
                isSetupComplete.set(false)
                if (!isClosedManually.get()) {
                    val msg = "HTTP ${response?.code ?: 0}: ${t.message ?: "WebSocket error"}"
                    NetworkDebugLog.log("AISTUDIO_ERR", normalizedModel, note = msg, isError = true)
                    if (!wasReady && index + 1 < candidates.size) {
                        connectDirectLiveCandidate(
                            apiKey, candidates, index + 1, sysPrompt, voiceName, true,
                            onStatus, onConnected, onUserTranscript, onModelTranscript,
                            onInterrupted, onTurnComplete, onError
                        )
                    } else {
                        onError(msg)
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (webSocket !== activeWs) return
                val wasReady = isSetupComplete.get()
                isConnected.set(false)
                isSetupComplete.set(false)
                if (!isClosedManually.get() && code != 1000) {
                    if (!wasReady && code == 1007 && includeThinkingConfig && reason.contains("thinking", ignoreCase = true)) {
                        // Retry the SAME model without thinkingConfig before falling back to an older model
                        NetworkDebugLog.log("AISTUDIO_RETRY", normalizedModel, note = "retry without thinkingConfig")
                        connectDirectLiveCandidate(
                            apiKey, candidates, index, sysPrompt, voiceName, false,
                            onStatus, onConnected, onUserTranscript, onModelTranscript,
                            onInterrupted, onTurnComplete, onError
                        )
                    } else if (!wasReady && index + 1 < candidates.size) {
                        NetworkDebugLog.log("AISTUDIO_FALLBACK", candidates[index + 1], note = "from $normalizedModel ($code)")
                        connectDirectLiveCandidate(
                            apiKey, candidates, index + 1, sysPrompt, voiceName, true,
                            onStatus, onConnected, onUserTranscript, onModelTranscript,
                            onInterrupted, onTurnComplete, onError
                        )
                    } else {
                        onError("Соединение закрыто ($code): ${reason.ifBlank { "неизвестная причина" }}")
                    }
                }
            }
        })
        activeWs = wsRef
    }

    fun sendPcmChunk(pcm16k: ByteArray) {
        val ws = activeWs ?: return
        if (!isSetupComplete.get()) return
        if (ws.queueSize() > 24 * 1024) return
        val b64 = Base64.encodeToString(pcm16k, Base64.NO_WRAP)
        val blob = JSONObject()
            .put("mimeType", "audio/pcm;rate=16000")
            .put("data", b64)
        // Gemini 3.x / 4.x Live API uses `realtimeInput.audio` (mediaChunks is deprecated & ignored on 3.1+/4.x)
        val payload = JSONObject().put(
            "realtimeInput",
            if (isGemini3OrNewer(activeModelName)) {
                JSONObject().put("audio", blob)
            } else {
                JSONObject().put("mediaChunks", JSONArray().put(blob))
            }
        ).toString()
        ws.send(payload)
        if (loggedFirstTx.compareAndSet(false, true)) {
            NetworkDebugLog.log(
                "AISTUDIO_TX_FIRST",
                activeModelName,
                note = if (isGemini3OrNewer(activeModelName)) "audio (${pcm16k.size}B)" else "mediaChunks (${pcm16k.size}B)"
            )
        }
    }

    fun sendVideoFrame(jpegBytes: ByteArray) {
        val ws = activeWs ?: return
        if (!isSetupComplete.get()) return
        if (ws.queueSize() > 64 * 1024) return
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val blob = JSONObject()
            .put("mimeType", "image/jpeg")
            .put("data", b64)
        val payload = JSONObject().put(
            "realtimeInput",
            if (isGemini3OrNewer(activeModelName)) {
                JSONObject().put("video", blob)
            } else {
                JSONObject().put("mediaChunks", JSONArray().put(blob))
            }
        ).toString()
        ws.send(payload)
    }

    fun sendActivityEnd() {
        val ws = activeWs ?: return
        if (!isSetupComplete.get()) return
        // With automaticActivityDetection enabled, Gemini 3.x / 4.x expects `audioStreamEnd: true`
        // (manual `activityEnd` triggers 1007 when automaticActivityDetection is not disabled).
        val payload = JSONObject().put(
            "realtimeInput",
            if (isGemini3OrNewer(activeModelName)) {
                JSONObject().put("audioStreamEnd", true)
            } else {
                JSONObject().put("activityEnd", JSONObject())
            }
        ).toString()
        ws.send(payload)
    }

    fun flushAudioTrack() {
        pcmQueue.clear()
        synchronized(audioLock) {
            try {
                audioTrack?.pause()
                audioTrack?.flush()
                audioTrack?.play()
            } catch (_: Exception) {}
        }
        if (isPlaybackActive.compareAndSet(true, false)) {
            onPlaybackActiveChanged?.invoke(false)
        }
    }

    private fun findExternalOutputDevice(am: AudioManager): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return outputs.find {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_HEARING_AID ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    (it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        }
    }

    private fun buildConfiguredAudioTrack(): AudioTrack {
        val am = context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val external = am?.let(::findExternalOutputDevice)
        val useHeadset = external != null
        isHeadsetConnectedNow = useHeadset

        // Full-duplex hardware AEC on speakerphone requires MODE_IN_COMMUNICATION +
        // USAGE_VOICE_COMMUNICATION + isSpeakerphoneOn=true (paired with AudioSource.VOICE_COMMUNICATION).
        // In headphones/BT there is no acoustic echo, so use USAGE_MEDIA for best audio quality.
        if (am != null) {
            try {
                if (useHeadset) {
                    am.mode = AudioManager.MODE_NORMAL
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = false
                } else {
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = true
                    // Match STREAM_VOICE_CALL volume percentage to STREAM_MUSIC so speakerphone is equally loud
                    val musicVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    val musicMax = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val voiceVol = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
                    val voiceMax = am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL).coerceAtLeast(1)
                    val targetVoiceVol = ((musicVol.toFloat() / musicMax) * voiceMax).toInt().coerceIn(1, voiceMax)
                    if (voiceVol < targetVoiceVol) {
                        if (savedVoiceCallVolume < 0) savedVoiceCallVolume = voiceVol
                        am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, targetVoiceVol, 0)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "AudioManager mode/volume setup error: ${e.message}")
            }
        }

        val minBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val usage = if (useHeadset) AudioAttributes.USAGE_MEDIA else AudioAttributes.USAGE_VOICE_COMMUNICATION
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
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
            .setBufferSizeInBytes(maxOf(minBuf * 2, 16384))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && am != null) {
            try {
                if (external != null) {
                    track.preferredDevice = external
                    Log.i(TAG, "Auto-route output -> headset/BT (USAGE_MEDIA): ${external.productName}")
                } else {
                    val speaker = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                        .find { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    if (speaker != null) track.preferredDevice = speaker
                    Log.i(TAG, "Auto-route output -> speakerphone (MODE_IN_COMMUNICATION + hardware AEC)")
                }
            } catch (_: Exception) {}
        }
        track.play()
        return track
    }

    private fun initAudioTrack() {
        synchronized(audioLock) {
            releaseAudioTrack()
            audioTrack = buildConfiguredAudioTrack()

            // Live hot-plug detection: switch between headphones (USAGE_MEDIA) and speakerphone (AEC)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && context != null) {
                try {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    val cb = object : AudioDeviceCallback() {
                        private fun refreshIfRouteChanged() {
                            if (am == null || !isPlaybackRunning.get()) return
                            val nowHeadset = findExternalOutputDevice(am) != null
                            if (nowHeadset != isHeadsetConnectedNow) {
                                synchronized(audioLock) {
                                    try {
                                        audioTrack?.stop()
                                        audioTrack?.release()
                                    } catch (_: Exception) {}
                                    audioTrack = buildConfiguredAudioTrack()
                                }
                            }
                        }
                        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refreshIfRouteChanged()
                        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refreshIfRouteChanged()
                    }
                    am?.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper()))
                    audioDeviceCallback = cb
                } catch (_: Exception) {}
            }

            // Non-blocking playback thread (modeled on liveTranslate AudioPlaybackManager)
            // Tracks active playback accurately so caller can duck mic on speakerphone to prevent echo
            isPlaybackRunning.set(true)
            playbackThread = Thread({
                var idleTicks = 0
                while (isPlaybackRunning.get()) {
                    val chunk = pcmQueue.poll()
                    if (chunk != null) {
                        idleTicks = 0
                        if (isPlaybackActive.compareAndSet(false, true)) {
                            onPlaybackActiveChanged?.invoke(true)
                        }
                        synchronized(audioLock) {
                            try {
                                audioTrack?.write(chunk, 0, chunk.size)
                            } catch (_: Exception) {}
                        }
                    } else {
                        if (isPlaybackActive.get()) {
                            idleTicks++
                            // Wait ~260ms after last chunk so hardware buffer drains cleanly
                            if (idleTicks >= 13) {
                                if (isPlaybackActive.compareAndSet(true, false)) {
                                    onPlaybackActiveChanged?.invoke(false)
                                }
                                idleTicks = 0
                            }
                        }
                        try { Thread.sleep(20) } catch (_: InterruptedException) { break }
                    }
                }
            }, "AiStudioLiveAudio").apply {
                priority = Thread.MAX_PRIORITY
                start()
            }
        }
    }

    private fun writePcmAudio(pcm: ByteArray) {
        if (isPlaybackRunning.get()) {
            pcmQueue.offer(pcm)
        }
    }

    private fun releaseAudioTrack() {
        isPlaybackRunning.set(false)
        pcmQueue.clear()
        try { playbackThread?.interrupt() } catch (_: Exception) {}
        playbackThread = null
        if (isPlaybackActive.compareAndSet(true, false)) {
            onPlaybackActiveChanged?.invoke(false)
        }
        synchronized(audioLock) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && context != null) {
                try {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    audioDeviceCallback?.let { am?.unregisterAudioDeviceCallback(it) }
                    @Suppress("DEPRECATION")
                    am?.isSpeakerphoneOn = false
                    am?.mode = AudioManager.MODE_NORMAL
                    if (savedVoiceCallVolume >= 0 && am != null) {
                        am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, savedVoiceCallVolume, 0)
                        savedVoiceCallVolume = -1
                    }
                } catch (_: Exception) {}
                audioDeviceCallback = null
            }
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
