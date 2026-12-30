package com.gemini.hw.core.network

import android.util.Base64
import android.util.Log
import com.gemini.hw.core.auth.AuthRepository
import com.gemini.hw.core.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

class GeminiWebClient(
    private val authRepository: AuthRepository,
    private val okHttpClient: OkClientProvider = OkClientProvider
) {
    private val client: OkHttpClient = okHttpClient.get()

    var cachedSnlm0e: String? = null
        internal set
    var cachedFdrFJe: String? = null
        internal set
    var cachedBuildLabel: String? = null
        internal set
    var cachedPushId: String? = null
        internal set
    var cachedPctx: String? = null
        internal set
    var cachedSpeechApiKey: String? = null
        internal set
    var cachedWebChannelApiKey: String? = null
        internal set
    var cachedServerToken: String? = null
        internal set

    fun getHttpClient(): OkHttpClient = client

    fun getActiveAccountIndex(): Int = authRepository.getActiveAccountIndex()

    private fun accountPrefix(): String = "/u/${authRepository.getActiveAccountIndex()}"
    private fun appUrl(): String = "https://gemini.google.com${accountPrefix()}/app"
    private fun batchExecuteUrl(): String = "https://gemini.google.com${accountPrefix()}/_/BardChatUi/data/batchexecute"
    private fun streamGenerateUrl(): String = "https://gemini.google.com${accountPrefix()}/_/BardChatUi/data/assistant.lamda.BardFrontendService/StreamGenerate"
    private fun graphqlUrl(querySig: String): String =
        "https://gemini.google.com${accountPrefix()}/_/BardChatUi/graphql/schemas/GEMINI_WEB_GRAPHQL/executeQuery?query_signature=$querySig"

    fun resetSessionCacheForAccountSwitch() {
        cachedSnlm0e = null
        cachedFdrFJe = null
        cachedBuildLabel = null
        cachedPushId = null
        cachedPctx = null
        conversationContextMap.clear()
    }

    /**
     * Fetches all signed-in Google accounts in the current cookie jar via Google's ListAccounts endpoint,
     * falling back to Gemini's o30O0e profile RPC for the active account.
     */
    suspend fun fetchAccounts(): Result<List<com.gemini.hw.core.auth.GoogleAccount>> = withContext(Dispatchers.IO) {
        try {
            authRepository.syncFromSystemCookieManager()
            val cookieStr = authRepository.getCookieString()
            if (cookieStr.isBlank()) return@withContext Result.success(emptyList())

            val accounts = mutableListOf<com.gemini.hw.core.auth.GoogleAccount>()
            try {
                val req = Request.Builder()
                    .url("https://accounts.google.com/ListAccounts?gpsia=1&source=ogb&mo=1&origin=https%3A%2F%2Fgemini.google.com")
                    .post(" ".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    .addHeader("User-Agent", USER_AGENT)
                    .addHeader("Cookie", cookieStr)
                    .addHeader("Origin", "https://gemini.google.com")
                    .addHeader("Referer", "https://gemini.google.com/")
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val raw = resp.body?.string().orEmpty()
                        val start = raw.indexOf('[')
                        if (start >= 0) {
                            val root = JSONArray(raw.substring(start))
                            val list = root.optJSONArray(1)
                            if (list != null) {
                                for (i in 0 until list.length()) {
                                    val acc = list.optJSONArray(i) ?: continue
                                    val name = acc.optString(2, "").takeIf { it.isNotBlank() && it != "null" } ?: ""
                                    val email = acc.optString(3, "").takeIf { it.isNotBlank() && it != "null" } ?: continue
                                    val photo = acc.optString(4, "").takeIf { it.startsWith("http") }
                                    accounts.add(
                                        com.gemini.hw.core.auth.GoogleAccount(
                                            index = i,
                                            name = name.ifBlank { email.substringBefore("@") },
                                            email = email,
                                            photoUrl = photo
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("GeminiWebClient", "ListAccounts failed: ${e.message}")
            }

            if (accounts.isEmpty()) {
                // Fallback: fetch active account profile via o30O0e RPC
                val o30Payload = """[["me"],[[["person.photo","person.name","person.email"]],null,[1,7]]]"""
                val res = callBatchexecuteRPC("o30O0e", o30Payload)
                if (res.isSuccess) {
                    val body = res.getOrThrow()
                    val emailMatch = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""").find(body)?.value
                    val photoMatch = Regex("""https://lh3\.googleusercontent\.com/[^"\\]+""").find(body)?.value
                    if (!emailMatch.isNullOrBlank()) {
                        accounts.add(
                            com.gemini.hw.core.auth.GoogleAccount(
                                index = authRepository.getActiveAccountIndex(),
                                name = emailMatch.substringBefore("@"),
                                email = emailMatch,
                                photoUrl = photoMatch
                            )
                        )
                    }
                }
            }

            Result.success(accounts)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Returns (cookieHeader, authorizationHeader, apiKey) for Google S3 Speech WebChannel.
     */
    fun getS3SpeechAuth(): Triple<String, String, String>? {
        authRepository.syncFromSystemCookieManager()
        val cookie = authRepository.getCookieString()
        if (cookie.isBlank()) return null
        val sapisid = cookie.split(";")
            .map { it.trim() }
            .firstOrNull { it.startsWith("SAPISID=") || it.startsWith("__Secure-3PAPISID=") }
            ?.substringAfter("=")
            ?.trim()
            .orEmpty()
        if (sapisid.isBlank()) return null
        val ts = System.currentTimeMillis() / 1000L
        val origin = "https://gemini.google.com"
        val sha1 = MessageDigest.getInstance("SHA-1")
            .digest("$ts $sapisid $origin".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val authHeader = "SAPISIDHASH ${ts}_${sha1}"
        val apiKey = cachedSpeechApiKey?.takeIf { it.isNotBlank() } ?: DEFAULT_SPEECH_API_KEY
        return Triple(cookie, authHeader, apiKey)
    }

    var webViewTokenRefresher: (suspend () -> Boolean)? = null

    val conversationContextMap = java.util.concurrent.ConcurrentHashMap<String, Pair<String?, String?>>()

    private var reqIdCounter = 100000

    private fun nextReqId(): Int {
        reqIdCounter += 100000
        return reqIdCounter
    }

    /**
     * Initializes tokens (at/SNlM0e, FdrFJe, cfb2h) by fetching the Gemini Web app page,
     * then queries Google's live model list via otAQ7b RPC.
     */
    suspend fun refreshTokensAndFetchModels(): Result<List<GeminiModel>> = withContext(Dispatchers.IO) {
        try {
            authRepository.syncFromSystemCookieManager()
            val cookieStr = authRepository.getCookieString()
            if (cookieStr.isBlank() || !authRepository.hasValidSession()) {
                return@withContext Result.failure(IllegalStateException("Требуется вход в аккаунт Google"))
            }

            val requestBuilder = Request.Builder()
                .url(appUrl())
                .addHeader("User-Agent", USER_AGENT)
                .addHeader("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .addHeader("Cookie", cookieStr)

            client.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.e("GeminiWebClient", "Token fetch HTTP ${response.code}")
                    return@withContext Result.failure(Exception("HTTP error ${response.code} fetching tokens"))
                }
                val finalUrl = response.request.url.toString()
                val html = response.body?.string() ?: ""
                if (finalUrl.contains("accounts.google.com") || html.contains("boq_identityfrontendauthuiserver")) {
                    Log.w("GeminiWebClient", "Redirected to accounts.google.com ($finalUrl), trying WebView token refresh...")
                    val refreshed = try { webViewTokenRefresher?.invoke() ?: false } catch (_: Exception) { false }
                    if (!refreshed || cachedSnlm0e.isNullOrBlank()) {
                        cachedSnlm0e = null
                        cachedFdrFJe = null
                        cachedBuildLabel = null
                        return@withContext Result.failure(IllegalStateException("Требуется повторный вход в аккаунт Google"))
                    }
                } else {
                    extractTokensFromHtml(html)
                }
                Log.w("GeminiWebClient", "Tokens extracted: snlm0eLen=${cachedSnlm0e?.length ?: 0}, fsid=${cachedFdrFJe}, bl=${cachedBuildLabel}")
            }

            // 1. Fetch live models directly from Google otAQ7b RPC
            val refreshedCookie = authRepository.getCookieString()
            val rpcModels = fetchModelsViaRpc(refreshedCookie)
            if (rpcModels.isNotEmpty()) {
                return@withContext Result.success(rpcModels)
            }

            // 2. Fallback to clean default lineup matching gemini.google.com
            Result.success(GeminiModel.CURRENT_MODELS)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    internal fun extractTokensFromHtml(html: String) {
        val snlmMatcher = PATTERN_SNLM0E.matcher(html)
        if (snlmMatcher.find()) {
            cachedSnlm0e = snlmMatcher.group(1)
            cachedSnlm0e?.let { authRepository.saveSnlm0eToken(it) }
        } else {
            val thykhdMatcher = PATTERN_THYKHD.matcher(html)
            if (thykhdMatcher.find()) {
                cachedSnlm0e = thykhdMatcher.group(1)
                cachedSnlm0e?.let { authRepository.saveSnlm0eToken(it) }
            } else {
                val afwMatcher = PATTERN_AFW_TOKEN.matcher(html)
                if (afwMatcher.find()) {
                    cachedSnlm0e = afwMatcher.group(1)
                    cachedSnlm0e?.let { authRepository.saveSnlm0eToken(it) }
                }
            }
        }

        val fdrMatcher = PATTERN_FDRFJE.matcher(html)
        if (fdrMatcher.find()) {
            cachedFdrFJe = fdrMatcher.group(1)
        }

        val cfbMatcher = PATTERN_CFB2H.matcher(html)
        if (cfbMatcher.find()) {
            cachedBuildLabel = cfbMatcher.group(1)
        } else {
            val boqMatcher = PATTERN_BOQ_BL.matcher(html)
            if (boqMatcher.find()) {
                cachedBuildLabel = boqMatcher.group(1)
            }
        }

        val speechKeyMatcher = PATTERN_SPEECH_API_KEY.matcher(html)
        if (speechKeyMatcher.find()) {
            cachedSpeechApiKey = speechKeyMatcher.group(1)
        }

        val wcKeyMatcher = PATTERN_WEBCHANNEL_API_KEY.matcher(html)
        if (wcKeyMatcher.find()) {
            cachedWebChannelApiKey = wcKeyMatcher.group(1)
        }

        val serverTokenMatcher = PATTERN_SERVER_TOKEN.matcher(html)
        if (serverTokenMatcher.find()) {
            cachedServerToken = serverTokenMatcher.group(1)
        }

        val pushMatcher = PATTERN_PUSH_ID.matcher(html)
        if (pushMatcher.find()) {
            cachedPushId = pushMatcher.group(1)
        }

        val pctxMatcher = PATTERN_PCTX.matcher(html)
        if (pctxMatcher.find()) {
            cachedPctx = pctxMatcher.group(1)
        }
    }

    fun applyWizTokensJson(jsonStr: String): Boolean {
        return try {
            val clean = jsonStr.trim().removeSurrounding("\"").replace("\\\"", "\"")
            val obj = JSONObject(clean)
            val snlm = obj.optString("SNlM0e", "").ifBlank { obj.optString("thykhd", "") }
            val fsid = obj.optString("FdrFJe", "")
            val bl = obj.optString("cfb2h", "")
            val push = obj.optString("qKIAYe", "")
            val pctx = obj.optString("Ylro7b", "")
            val pi9 = obj.optString("PI9WOb", "")
            if (snlm.isNotBlank()) {
                cachedSnlm0e = snlm
                authRepository.saveSnlm0eToken(snlm)
            }
            if (fsid.isNotBlank()) cachedFdrFJe = fsid
            if (bl.startsWith("boq_gemini-web-uiserver")) cachedBuildLabel = bl
            if (push.isNotBlank()) cachedPushId = push
            if (pctx.isNotBlank()) cachedPctx = pctx
            if (pi9.isNotBlank()) cachedServerToken = pi9
            snlm.isNotBlank() && cachedBuildLabel != null
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Query Google's otAQ7b RPC to fetch the user's authentic model list.
     */
    private fun fetchModelsViaRpc(cookie: String): List<GeminiModel> {
        return try {
            val at = cachedSnlm0e ?: return emptyList()
            val fsid = cachedFdrFJe ?: ""
            val bl = cachedBuildLabel ?: DEFAULT_BUILD_LABEL

            val fReq = "[[[\"otAQ7b\",\"[]\",null,\"generic\"]]]"
            val postData = "f.req=" + URLEncoder.encode(fReq, "UTF-8") + "&at=" + URLEncoder.encode(at, "UTF-8")
            val url = "${batchExecuteUrl()}?rpcids=otAQ7b&f.sid=$fsid&bl=$bl&hl=ru&_reqid=${nextReqId()}&rt=c"

            val request = Request.Builder()
                .url(url)
                .addHeader("User-Agent", USER_AGENT)
                .addHeader("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                .addHeader("Origin", "https://gemini.google.com")
                .addHeader("Referer", "https://gemini.google.com/")
                .addHeader("X-Same-Domain", "1")
                .addHeader("Cookie", cookie)
                .post(postData.toRequestBody("application/x-www-form-urlencoded;charset=UTF-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return emptyList()
                val body = response.body?.string() ?: ""
                parseModelsFromRpcResponse(body)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    internal fun parseModelsFromRpcResponse(body: String): List<GeminiModel> {
        val result = mutableListOf<GeminiModel>()
        try {
            for (line in body.split("\n")) {
                if (line.contains("otAQ7b") && line.contains("wrb.fr")) {
                    val array = JSONArray(line)
                    val innerStr = array.getJSONArray(0).optString(2, "")
                    if (innerStr.isNotBlank()) {
                        val innerJson = JSONArray(innerStr)
                        val modelsArr = innerJson.optJSONArray(15) ?: continue
                        for (i in 0 until modelsArr.length()) {
                            val m = modelsArr.optJSONArray(i) ?: continue
                            val id = m.optString(0)
                            val shortName = m.optString(10).ifBlank { m.optString(1) }
                            val displayName = m.optString(11).ifBlank { m.optString(1) }
                            val description = m.optString(12).ifBlank { m.optString(2) }

                            if (displayName.isNotBlank()) {
                                result.add(
                                    GeminiModel(
                                        id = id,
                                        displayName = displayName,
                                        shortName = shortName,
                                        description = description,
                                        isDefault = displayName.contains("3.8") || displayName.contains("Flash", ignoreCase = true) && !displayName.contains("Lite", ignoreCase = true),
                                        isThinking = displayName.contains("thinking", ignoreCase = true),
                                        isLiveVoiceSupported = true,
                                        badge = shortName
                                    )
                                )
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        return result
    }

    /**
     * Exact MIME -> fileType enum mapping extracted from gemini.google.com (_.zD / _.Pld / _.Qz + Old).
     */
    private fun resolveFileType(mimeType: String, fileName: String): Int =
        Companion.resolveFileType(mimeType, fileName)

    private fun _unusedResolveFileTypeBody(mimeType: String, fileName: String): Int {
        val m = mimeType.lowercase().trim()
        return when {
            m.startsWith("image/") -> 1
            m.startsWith("video/") -> 2
            m.startsWith("audio/") -> 4
            m == "application/json" -> 5
            m == "application/vnd.google-apps.spreadsheet" || m == "application/vnd.google-apps.ritz" -> 6
            m == "application/vnd.ms-excel" || m == "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> 7
            m == "application/vnd.google-apps.document" || m == "application/vnd.google-apps.kix" -> 8
            m == "application/gzip" || m == "application/zip" || m == "application/x-zip-compressed" -> 9
            m == "application/msword" || m == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> 10
            m == "application/pdf" -> 11
            m == "application/vnd.ms-powerpoint" || m == "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> 12
            m == "application/vnd.google-apps.presentation" || m == "application/vnd.google-apps.punch" -> 13
            m == "application/vnd.oasis.opendocument.text" -> 14
            m == "application/hwp" || m == "application/hwp+zip" -> 15
            m == "application/vnd.google-apps.folder" -> 17
            m.startsWith("text/") -> 3
            else -> {
                val ext = fileName.substringAfterLast('.', "").lowercase()
                when (ext) {
                    "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp" -> 1
                    "mp4", "mov", "webm", "mkv", "avi" -> 2
                    "mp3", "wav", "m4a", "ogg", "aac", "flac" -> 4
                    "json" -> 5
                    "xls", "xlsx" -> 7
                    "zip", "gz" -> 9
                    "doc", "docx" -> 10
                    "pdf" -> 11
                    "ppt", "pptx" -> 12
                    "odt" -> 14
                    else -> 3
                }
            }
        }
    }

    /**
     * Send a prompt and stream the response from Google's official StreamGenerate endpoint.
     */
    fun sendMessageStream(
        conversationId: String?,
        prompt: String,
        modelId: String,
        parentMessageId: String? = null,
        audioBytes: ByteArray? = null,
        attachments: List<Attachment> = emptyList(),
        notebookId: String? = null,
        thinkingLevel: String = "Авто",
        isCanvasMode: Boolean = false
    ): Flow<ChatMessage> = flow {
        if (cachedSnlm0e.isNullOrBlank()) {
            refreshTokensAndFetchModels()
        }

        val snlm0e = cachedSnlm0e ?: authRepository.getSnlm0eToken() ?: ""
        val cookie = authRepository.getCookieString()

        val promptArr = JSONArray().apply {
            put(prompt)
            put(0)
            put(if (conversationId.isNullOrBlank()) null else conversationId)
            val refs = JSONArray()
            if (attachments.isNotEmpty()) {
                for (att in attachments) {
                    val kind = resolveFileType(att.mimeType, att.name)
                    when {
                        !att.driveId.isNullOrBlank() -> {
                            // Zero-download Google Drive reference (field 5 / index 4 in FileAttachment proto)
                            // Matches Brave's exact payload: images (kind==1) use lh3 thumbnail URL; docs/sheets use Drive URL
                            val uIdx = authRepository.getActiveAccountIndex()
                            val resolvedDriveUrl = if (kind == 1) {
                                att.previewUrl?.takeIf { it.startsWith("https://") }
                                    ?: "https://lh3.google.com/u/$uIdx/d/${att.driveId}=s2048?auditContext=thumbnail"
                            } else {
                                att.url?.takeIf { it.startsWith("https://") }
                                    ?: when (att.mimeType) {
                                        "application/vnd.google-apps.spreadsheet", "application/vnd.google-apps.ritz" ->
                                            "https://docs.google.com/spreadsheets/d/${att.driveId}/edit"
                                        "application/vnd.google-apps.document", "application/vnd.google-apps.kix" ->
                                            "https://docs.google.com/document/d/${att.driveId}/edit"
                                        "application/vnd.google-apps.presentation", "application/vnd.google-apps.punch" ->
                                            "https://docs.google.com/presentation/d/${att.driveId}/edit"
                                        else -> "https://drive.google.com/file/d/${att.driveId}/view"
                                    }
                            }
                            val driveObj = JSONArray().apply {
                                put(JSONArray().put(att.driveId))
                                put(kind)
                                put(resolvedDriveUrl)
                                put(att.mimeType.ifBlank { "application/octet-stream" })
                            }
                            val item = JSONArray().apply {
                                put(JSONObject.NULL)
                                put(att.name)
                                put(JSONObject.NULL)
                                put(JSONObject.NULL)
                                put(driveObj)
                                for (i in 5..7) put(JSONObject.NULL)
                                put(JSONArray().apply { put(0) })
                            }
                            refs.put(item)
                        }
                        !att.photosMediaKey.isNullOrBlank() -> {
                            // Zero-download Google Photos reference (field 8 / index 7 in FileAttachment proto)
                            val photosObj = JSONArray().apply {
                                put(JSONArray().put(att.photosMediaKey))
                                put(att.mimeType.ifBlank { "image/jpeg" })
                            }
                            val item = JSONArray().apply {
                                put(JSONObject.NULL)
                                put(att.name)
                                for (i in 2..6) put(JSONObject.NULL)
                                put(photosObj)
                                put(JSONArray().apply { put(0) })
                            }
                            refs.put(item)
                        }
                        !att.url.isNullOrBlank() -> {
                            val meta = JSONArray().apply {
                                put(att.url)
                                put(kind)
                                put(JSONObject.NULL)
                                put(att.mimeType)
                            }
                            val item = JSONArray().apply {
                                put(meta)
                                put(att.name)
                                for (i in 2..7) put(JSONObject.NULL)
                                put(JSONArray().apply { put(0) })
                            }
                            refs.put(item)
                        }
                    }
                }
            }
            if (!notebookId.isNullOrBlank()) {
                val targetId = if (notebookId.startsWith("notebooks/")) notebookId else "notebooks/$notebookId"
                val nbAtt = JSONArray().apply {
                    put(JSONObject.NULL)
                    put("notebook")
                    for (i in 2..10) put(JSONObject.NULL)
                    put(JSONArray().apply {
                        put(JSONArray().apply {
                            put(targetId)
                        })
                    })
                }
                refs.put(nbAtt)
            }
            if (refs.length() > 0) {
                Log.d("GeminiWebClient", "StreamGenerate refs: $refs")
                put(refs)
            } else {
                put(JSONObject.NULL)
            }
            put(JSONObject.NULL)
            put(JSONObject.NULL)
        }

        var ctx = when {
            !conversationId.isNullOrBlank() && !parentMessageId.isNullOrBlank() -> {
                val parts = parentMessageId.split("|")
                val rId = parts.getOrNull(0)?.takeIf { it.isNotBlank() }
                val cId = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
                Pair(rId, cId)
            }
            !conversationId.isNullOrBlank() -> conversationContextMap[conversationId]
            else -> null
        }
        // If we are continuing an existing conversation but lost (responseId, choiceId) in memory,
        // fetch the latest turn context from hNvQHb so the model never loses thread context!
        if (!conversationId.isNullOrBlank() && conversationId.startsWith("c_") && ctx?.first.isNullOrBlank()) {
            try {
                val historyRes = getConversationMessages(conversationId)
                val lastModel = historyRes.getOrNull()?.lastOrNull { it.role == MessageRole.MODEL && !it.responseId.isNullOrBlank() }
                if (lastModel != null) {
                    val recovered = Pair(lastModel.responseId, lastModel.choiceId)
                    conversationContextMap[conversationId] = recovered
                    ctx = recovered
                    Log.d("GeminiWebClient", "Recovered missing ctx from hNvQHb for $conversationId: rId=${recovered.first}, cId=${recovered.second}")
                }
            } catch (e: Exception) {
                Log.w("GeminiWebClient", "Failed to recover ctx for $conversationId: ${e.message}")
            }
        }
        val contextArr = if (ctx != null && !ctx.first.isNullOrBlank()) {
            JSONArray().apply {
                put(conversationId)
                put(ctx.first)
                if (!ctx.second.isNullOrBlank()) put(ctx.second)
            }
        } else if (!conversationId.isNullOrBlank()) {
            JSONArray().apply {
                put(conversationId)
            }
        } else null

        val msgStruct = JSONArray().apply {
            put(promptArr)
            put(JSONArray().put("ru"))
            if (contextArr != null) {
                put(contextArr) // index 2
            }
            if (!notebookId.isNullOrBlank()) {
                val targetId = if (notebookId.startsWith("notebooks/")) notebookId else "notebooks/$notebookId"
                if (contextArr == null) {
                    put(JSONObject.NULL) // index 2
                }
                for (i in 3 until 20) {
                    put(JSONObject.NULL)
                }
                put(targetId) // index 20: projectId (Workspace notebook grounding)
            }
        }

        val fReq = JSONArray().apply {
            put(null)
            put(msgStruct.toString())
        }

        val postData = "f.req=" + URLEncoder.encode(fReq.toString(), "UTF-8") +
                "&at=" + URLEncoder.encode(snlm0e, "UTF-8")

        val bl = cachedBuildLabel ?: DEFAULT_BUILD_LABEL
        val fsid = cachedFdrFJe ?: ""
        val url = "${streamGenerateUrl()}?bl=$bl&f.sid=$fsid&hl=ru&_reqid=${nextReqId()}&rt=c"

        Log.d("GeminiWebClient", "Sending StreamGenerate request, convoId=$conversationId, rId=${ctx?.first}, cId=${ctx?.second}, modelId=$modelId, thinking=$thinkingLevel, canvas=$isCanvasMode, notebookId=$notebookId")

        val requestBuilder = Request.Builder()
            .url(url)
            .addHeader("User-Agent", USER_AGENT)
            .addHeader("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
            .addHeader("Origin", "https://gemini.google.com")
            .addHeader("Referer", "https://gemini.google.com/")
            .addHeader("X-Same-Domain", "1")
            .addHeader("Cookie", cookie)
            .post(postData.toRequestBody("application/x-www-form-urlencoded;charset=UTF-8".toMediaType()))

        val resolvedModelHex = modelId.trim()
        if (resolvedModelHex.length == 16 && resolvedModelHex.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) {
            requestBuilder.addHeader("x-goog-ext-525001261-jspb", "[1,null,null,null,\"$resolvedModelHex\"]")
        }

        val request = requestBuilder.build()

        val fullTextBuilder = StringBuilder()
        var currentConvoId = conversationId ?: ""
        val messageId = "m_" + System.currentTimeMillis()

        client.newCall(request).execute().use { response ->
            Log.w("GeminiWebClient", "StreamGenerate response code: ${response.code}, snlm0eLen=${snlm0e.length}, fsid=$fsid")
            if (!response.isSuccessful) {
                val errBody = response.body?.string()?.replace("\n", " ")?.take(120) ?: ""
                Log.e("GeminiWebClient", "StreamGenerate HTTP ${response.code}: $errBody")
                emit(
                    ChatMessage(
                        id = messageId,
                        conversationId = currentConvoId,
                        role = MessageRole.MODEL,
                        text = "Ошибка связи с сервером (${response.code}). [at=${snlm0e.length}, fsid=${fsid.isNotBlank()}, bl=$bl, body=$errBody]"
                    )
                )
                return@flow
            }

            val source = response.body?.source() ?: return@flow
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (line.contains("wrb.fr")) {
                    try {
                        val chunkArray = JSONArray(line)
                        val innerStr = chunkArray.getJSONArray(0).optString(2, "")
                        if (innerStr.isNotBlank()) {
                            val innerData = JSONArray(innerStr)
                            val convoInfo = innerData.optJSONArray(1)
                            val candidates = innerData.optJSONArray(4)
                            var lastRespId: String? = null
                            var lastChoiceId: String? = null
                            if (convoInfo != null && convoInfo.length() > 0) {
                                val parsedCid = convoInfo.optString(0, "")
                                if (parsedCid.startsWith("c_")) {
                                    currentConvoId = parsedCid
                                }
                                val respId = convoInfo.optString(1, "")
                                val choiceId = candidates?.optJSONArray(0)?.optString(0, "") ?: ""
                                lastRespId = respId.ifBlank { null }
                                lastChoiceId = choiceId.ifBlank { null }
                                if (currentConvoId.startsWith("c_") && (lastRespId != null || lastChoiceId != null)) {
                                    conversationContextMap[currentConvoId] = Pair(lastRespId, lastChoiceId)
                                }
                            }
                            if (candidates != null && candidates.length() > 0) {
                                val firstCandidate = candidates.optJSONArray(0)
                                val textParts = firstCandidate?.optJSONArray(1)
                                val rawModelText = when (val firstEl = textParts?.opt(0)) {
                                    is String -> firstEl
                                    is JSONArray -> (firstEl.opt(0) as? String).orEmpty()
                                    else -> ""
                                }
                                var replyChunk = sanitizeModelText(rawModelText)

                                val rawThoughts = extractThoughts(firstCandidate)
                                val (cleanReply, extractedThoughts) = extractToolCodeBlocks(replyChunk, rawThoughts)
                                replyChunk = cleanReply

                                val generatedAttachments = extractCandidateMedia(
                                    firstCandidate,
                                    allowRecursiveImageFallback = rawModelText.contains("image_generation_content")
                                )

                                val canvasDoc = extractCanvasDocument(firstCandidate, "canvas_${System.currentTimeMillis()}")

                                if (replyChunk.isNotBlank() || canvasDoc != null) {
                                    fullTextBuilder.setLength(0)
                                    fullTextBuilder.append(replyChunk)

                                    emit(
                                        ChatMessage(
                                            id = messageId,
                                            conversationId = currentConvoId,
                                            role = MessageRole.MODEL,
                                            text = fullTextBuilder.toString(),
                                            thoughts = extractedThoughts,
                                            attachments = generatedAttachments,
                                            canvas = canvasDoc,
                                            responseId = lastRespId,
                                            choiceId = lastChoiceId
                                        )
                                    )
                                }
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e("GeminiWebClient", "Error parsing chunk: ${e.message}")
                    }
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Load conversation list from Gemini Web using MaZiqc RPC with pagination support.
     */
    suspend fun getConversations(): Result<List<Conversation>> = withContext(Dispatchers.IO) {
        try {
            if (cachedSnlm0e.isNullOrBlank()) {
                refreshTokensAndFetchModels()
            }
            val snlm0e = cachedSnlm0e ?: authRepository.getSnlm0eToken() ?: ""
            val cookie = authRepository.getCookieString()
            val fsid = cachedFdrFJe ?: ""
            val bl = cachedBuildLabel ?: DEFAULT_BUILD_LABEL

            val allConvos = mutableListOf<Conversation>()
            var continuationToken: String? = null

            // Fetch page 1 (filter [null,null,1,null,null,null,null,null,null,1] includes both regular chats and Spark/remy_actor tasks)
            val fReq1 = "[[[\"MaZiqc\",\"[50,null,[null,null,1,null,null,null,null,null,null,1]]\",null,\"generic\"]]]"
            val postData1 = "f.req=" + URLEncoder.encode(fReq1, "UTF-8") + "&at=" + URLEncoder.encode(snlm0e, "UTF-8")
            val url1 = "${batchExecuteUrl()}?rpcids=MaZiqc&f.sid=$fsid&bl=$bl&hl=ru&_reqid=${nextReqId()}&rt=c"

            val (page1Convos, nextToken) = fetchMaZiqcPage(url1, postData1, cookie)
            allConvos.addAll(page1Convos)
            continuationToken = nextToken

            // If there are more conversations, fetch page 2 (to cover all 85+ chats)
            if (!continuationToken.isNullOrBlank()) {
                val fReq2 = "[[[\"MaZiqc\",\"[50,\\\"${continuationToken.replace("\"", "\\\"")}\\\",[null,null,1,null,null,null,null,null,null,1]]\",null,\"generic\"]]]"
                val postData2 = "f.req=" + URLEncoder.encode(fReq2, "UTF-8") + "&at=" + URLEncoder.encode(snlm0e, "UTF-8")
                val url2 = "${batchExecuteUrl()}?rpcids=MaZiqc&f.sid=$fsid&bl=$bl&hl=ru&_reqid=${nextReqId()}&rt=c"
                val (page2Convos, _) = fetchMaZiqcPage(url2, postData2, cookie)
                allConvos.addAll(page2Convos)
            }

            Log.d("GeminiWebClient", "getConversations total parsed across pages: ${allConvos.size}")
            Result.success(allConvos)
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "getConversations failed: ${e.message}", e)
            Result.failure(e)
        }
    }

    private fun fetchMaZiqcPage(url: String, postData: String, cookie: String): Pair<List<Conversation>, String?> {
        val request = Request.Builder()
            .url(url)
            .addHeader("User-Agent", USER_AGENT)
            .addHeader("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
            .addHeader("Origin", "https://gemini.google.com")
            .addHeader("Referer", "https://gemini.google.com/")
            .addHeader("X-Same-Domain", "1")
            .addHeader("Cookie", cookie)
            .post(postData.toRequestBody("application/x-www-form-urlencoded;charset=UTF-8".toMediaType()))
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                Log.e("GeminiWebClient", "fetchMaZiqcPage HTTP ${response.code}")
                return Pair(emptyList(), null)
            }
            val body = response.body?.string() ?: ""
            return parseConversationsWithToken(body)
        }
    }

    /**
     * Load conversations inside a specific notebook using MaZiqc RPC with notebookId filter.
     */
    suspend fun getNotebookConversations(notebookId: String): Result<List<Conversation>> = withContext(Dispatchers.IO) {
        try {
            if (cachedSnlm0e.isNullOrBlank()) {
                refreshTokensAndFetchModels()
            }
            val snlm0e = cachedSnlm0e ?: authRepository.getSnlm0eToken() ?: ""
            val cookie = authRepository.getCookieString()
            val fsid = cachedFdrFJe ?: ""
            val bl = cachedBuildLabel ?: DEFAULT_BUILD_LABEL

            val targetId = if (notebookId.startsWith("notebooks/")) notebookId else "notebooks/$notebookId"
            val payload = JSONArray().apply {
                put(50)
                put(JSONObject.NULL)
                put(JSONArray().apply {
                    put(0)
                    put(JSONObject.NULL)
                    put(1)
                    put(targetId)
                })
            }
            val fReq = "[[[\"MaZiqc\",\"${payload.toString().replace("\"", "\\\"")}\",null,\"generic\"]]]"
            val postData = "f.req=" + URLEncoder.encode(fReq, "UTF-8") + "&at=" + URLEncoder.encode(snlm0e, "UTF-8")
            val url = "${batchExecuteUrl()}?rpcids=MaZiqc&f.sid=$fsid&bl=$bl&hl=ru&_reqid=${nextReqId()}&rt=c"

            Log.d("GeminiWebClient", "getNotebookConversations calling URL: $url for $targetId")

            val request = Request.Builder()
                .url(url)
                .addHeader("User-Agent", USER_AGENT)
                .addHeader("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                .addHeader("Origin", "https://gemini.google.com")
                .addHeader("Referer", "https://gemini.google.com/")
                .addHeader("X-Same-Domain", "1")
                .addHeader("Cookie", cookie)
                .post(postData.toRequestBody("application/x-www-form-urlencoded;charset=UTF-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(Exception("HTTP ${response.code}"))
                }
                val body = response.body?.string() ?: ""
                val (convos, _) = parseConversationsWithToken(body, defaultNotebookId = targetId)
                Log.d("GeminiWebClient", "getNotebookConversations parsed ${convos.size} convos for $targetId")
                Result.success(convos)
            }
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "getNotebookConversations error: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Rename a notebook using kHv0Vd (UpdateBot RPC).
     */
    suspend fun renameNotebook(notebookId: String, newTitle: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val targetId = if (notebookId.startsWith("notebooks/")) notebookId else "notebooks/$notebookId"
            // kHv0Vd (UpdateBot): [id, botProto]; botProto mirrors the oMH3Zd create payload
            val botProto = JSONArray().apply {
                put(newTitle)
                put("")
                for (i in 2..15) put(JSONObject.NULL)
                put(JSONArray().apply {
                    put(2)
                    put(JSONObject.NULL)
                    put(JSONObject.NULL)
                    put(JSONObject.NULL)
                    put(1)
                })
            }
            val updateReq = JSONArray().apply {
                put(targetId)
                put(botProto)
            }
            val res = callBatchexecuteRPC("kHv0Vd", updateReq.toString())
            Result.success(res.isSuccess)
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "renameNotebook error: ${e.message}", e)
            Result.failure(e)
        }
    }

    internal fun parseConversationsWithToken(body: String, defaultNotebookId: String? = null): Pair<List<Conversation>, String?> {
        val result = mutableListOf<Conversation>()
        val seenIds = mutableSetOf<String>()
        var continuationToken: String? = null

        fun formatTimestamp(seconds: Long): String {
            if (seconds <= 0) return ""
            return try {
                val now = System.currentTimeMillis()
                val msgTime = seconds * 1000L
                val diffDays = (now - msgTime) / (1000 * 60 * 60 * 24)
                when {
                    diffDays <= 0 -> "Сегодня"
                    diffDays == 1L -> "Вчера"
                    else -> java.text.SimpleDateFormat("d MMM", java.util.Locale("ru")).format(java.util.Date(msgTime))
                }
            } catch (_: Exception) {
                ""
            }
        }

        fun inspectArray(arr: JSONArray) {
            for (i in 0 until arr.length()) {
                val sub = arr.optJSONArray(i)
                if (sub != null) {
                    val id = sub.optString(0, "")
                    val title = sub.optString(1, "")
                    if (id.startsWith("c_") || (id.length in 8..64 && !id.contains(" ") && title.isNotBlank())) {
                        val finalId = if (id.startsWith("c_")) id else "c_$id"
                        if (finalId !in seenIds) {
                            seenIds.add(finalId)
                            var projectRef: String? = defaultNotebookId
                            if (projectRef == null) {
                                for (idx in 0 until sub.length()) {
                                    val cand = sub.optString(idx, "")
                                    if (cand.startsWith("notebooks/") || cand.startsWith("projects/") || cand.startsWith("nb_")) {
                                        projectRef = cand
                                        break
                                    }
                                }
                            }
                            val timeArr = sub.optJSONArray(5)
                            val timeSec = timeArr?.optLong(0, 0L) ?: 0L
                            val dateLabel = formatTimestamp(timeSec)
                            val actorRef = sub.optString(21, "")
                            val itemType = sub.optInt(24, 1)
                            val isTask = itemType == 4 || actorRef.contains("remy_actor")
                            val isUnread = sub.optBoolean(19, false)

                            result.add(
                                Conversation(
                                    id = finalId,
                                    title = title.ifBlank { "Новый чат" },
                                    notebookId = projectRef,
                                    dateText = dateLabel.ifBlank { null },
                                    isTask = isTask,
                                    isUnread = isUnread
                                )
                            )
                        }
                    } else {
                        inspectArray(sub)
                    }
                }
            }
        }

        try {
            for (line in body.split("\n")) {
                if (line.contains("MaZiqc") && line.contains("wrb.fr")) {
                    val start = line.indexOf("[")
                    if (start >= 0) {
                        val chunkArray = JSONArray(line.substring(start))
                        for (j in 0 until chunkArray.length()) {
                            val chunk = chunkArray.optJSONArray(j) ?: continue
                            if (chunk.optString(0) == "wrb.fr" && chunk.optString(1) == "MaZiqc") {
                                val innerStr = chunk.optString(2, "")
                                if (innerStr.isNotBlank() && innerStr != "null") {
                                    val innerData = JSONArray(innerStr)
                                    val token = innerData.optString(1, "")
                                    if (token.isNotBlank() && token != "null") {
                                        continuationToken = token
                                    }
                                    val convosArr = innerData.optJSONArray(2) ?: innerData
                                    inspectArray(convosArr)
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "parseConversationsWithToken error: ${e.message}", e)
        }
        return Pair(result, continuationToken)
    }

    internal fun parseConversationsFromBody(body: String): List<Conversation> {
        return parseConversationsWithToken(body).first
    }

    /**
     * Load message history for a specific conversation using hNvQHb RPC.
     */
    suspend fun getConversationMessages(conversationId: String): Result<List<ChatMessage>> = withContext(Dispatchers.IO) {
        try {
            if (cachedSnlm0e.isNullOrBlank()) {
                refreshTokensAndFetchModels()
            }
            val snlm0e = cachedSnlm0e ?: authRepository.getSnlm0eToken() ?: ""
            val cookie = authRepository.getCookieString()
            val fsid = cachedFdrFJe ?: ""
            val bl = cachedBuildLabel ?: DEFAULT_BUILD_LABEL

            val innerPayload = JSONArray().apply {
                put(conversationId)
                put(50)
                put(null)
                put(1)
                put(JSONArray().put(1))
                put(JSONArray().put(4).put(52).put(12))
                put(null)
                put(1)
            }
            val fReq = "[[[\"hNvQHb\",\"${innerPayload.toString().replace("\"", "\\\"")}\",null,\"generic\"]]]"
            val postData = "f.req=" + URLEncoder.encode(fReq, "UTF-8") + "&at=" + URLEncoder.encode(snlm0e, "UTF-8")
            val url = "${batchExecuteUrl()}?rpcids=hNvQHb&f.sid=$fsid&bl=$bl&hl=ru&_reqid=${nextReqId()}&rt=c"

            Log.d("GeminiWebClient", "getConversationMessages calling URL: $url for $conversationId")

            val request = Request.Builder()
                .url(url)
                .addHeader("User-Agent", USER_AGENT)
                .addHeader("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                .addHeader("Origin", "https://gemini.google.com")
                .addHeader("Referer", "https://gemini.google.com/")
                .addHeader("X-Same-Domain", "1")
                .addHeader("Cookie", cookie)
                .post(postData.toRequestBody("application/x-www-form-urlencoded;charset=UTF-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                Log.d("GeminiWebClient", "getConversationMessages responseCode: ${response.code}")
                if (!response.isSuccessful) {
                    val errBody = response.body?.string() ?: ""
                    Log.e("GeminiWebClient", "getConversationMessages error body: $errBody")
                    return@withContext Result.failure(Exception("HTTP ${response.code}: $errBody"))
                }
                val body = response.body?.string() ?: ""
                Log.d("GeminiWebClient", "getConversationMessages body len=${body.length}: ${body.take(500)}")
                val messages = parseMessagesFromBody(body, conversationId)
                Result.success(messages)
            }
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "getConversationMessages failed: ${e.message}", e)
            Result.failure(e)
        }
    }

    internal fun parseMessagesFromBody(body: String, conversationId: String): List<ChatMessage> {
        val chronologicalList = mutableListOf<ChatMessage>()
        try {
            for (line in body.split("\n")) {
                if (line.contains("hNvQHb") && line.contains("wrb.fr")) {
                    val start = line.indexOf("[")
                    if (start >= 0) {
                        val chunkArray = JSONArray(line.substring(start))
                        for (j in 0 until chunkArray.length()) {
                            val chunk = chunkArray.optJSONArray(j) ?: continue
                            if (chunk.optString(0) == "wrb.fr" && chunk.optString(1) == "hNvQHb") {
                                val innerStr = chunk.optString(2, "")
                                if (innerStr.isNotBlank() && innerStr != "null") {
                                    Log.d("GeminiWebClient", "hNvQHb innerStr: ${innerStr.take(500)}")
                                    val innerData = JSONArray(innerStr)
                                    var turns = innerData
                                    if (innerData.length() > 0 && innerData.optJSONArray(0) != null && (innerData.optJSONArray(0)?.length() ?: 0) > 0) {
                                        val candidate = innerData.optJSONArray(0)!!
                                        if (candidate.optJSONArray(0) != null) {
                                            turns = candidate
                                        }
                                    }
                                    val lastTurn = turns.optJSONArray(0)
                                    val lastRespId = lastTurn?.optJSONArray(0)?.optString(1) ?: lastTurn?.optJSONArray(0)?.optString(0)
                                    val lastCand = lastTurn?.optJSONArray(3)?.optJSONArray(0)?.optJSONArray(0)?.optString(0)
                                    if (!conversationId.isNullOrBlank() && (lastRespId != null || lastCand != null)) {
                                        conversationContextMap[conversationId] = Pair(lastRespId, lastCand)
                                    }

                                    for (t in (turns.length() - 1) downTo 0) {
                                        val turn = turns.optJSONArray(t) ?: continue
                                        val turnId = turn.optJSONArray(0)?.optString(1)
                                            ?: turn.optJSONArray(0)?.optString(0)
                                            ?: turn.optString(0, "turn_$t")

                                        // Check turn[3][1] for user speech transcription from Google server
                                        val modelData = turn.optJSONArray(3)
                                        var userTranscription = ""
                                        if (modelData != null && modelData.length() > 1) {
                                            val transArr = modelData.optJSONArray(1)
                                            val t1 = transArr?.optJSONArray(0)?.optString(0, "") ?: ""
                                            if (t1.isNotBlank()) {
                                                userTranscription = t1
                                            }
                                        }

                                        // User text (only turn[2]; never stringify nested JSONArray into text)
                                        var userText = ""
                                        val userArr = turn.optJSONArray(2)
                                        val firstEl = userArr?.optJSONArray(0)
                                        val rawUserText = if (firstEl != null) {
                                            firstEl.optString(0, "")
                                        } else {
                                            userArr?.optString(0, "") ?: ""
                                        }
                                        if (rawUserText.isNotBlank() &&
                                            rawUserText != "null" &&
                                            !rawUserText.startsWith("[") &&
                                            !rawUserText.startsWith("{") &&
                                            !rawUserText.startsWith("c_") &&
                                            !rawUserText.startsWith("r_") &&
                                            !rawUserText.startsWith("Ты собеседник в режиме живого разговора") &&
                                            !rawUserText.startsWith("Отвечай кратко, емко и разговорно")
                                        ) {
                                            userText = rawUserText
                                        }

                                        val userAttachments = extractUserAttachments(turn.optJSONArray(2))

                                        val finalUserText = when {
                                            userText.isNotBlank() -> userText
                                            userTranscription.isNotBlank() -> userTranscription
                                            userAttachments.isNotEmpty() -> ""
                                            else -> "🎤 [Голосовой разговор]"
                                        }

                                        chronologicalList.add(
                                            ChatMessage(
                                                id = "u_$turnId",
                                                conversationId = conversationId,
                                                role = MessageRole.USER,
                                                text = finalUserText,
                                                attachments = userAttachments
                                            )
                                        )

                                         // Model response
                                        var modelText = ""
                                        var modelThoughts: String? = null
                                        var modelChoiceId: String? = null
                                        var canvasDoc: CanvasDocument? = null
                                        var modelAttachments: List<Attachment> = emptyList()
                                        for (idx in listOf(3, 2, 4)) {
                                            val cArr = turn.optJSONArray(idx)
                                            if (cArr != null) {
                                                val candList = cArr.optJSONArray(0) ?: cArr
                                                val firstCand = candList.optJSONArray(0)
                                                if (firstCand != null) {
                                                    modelChoiceId = firstCand.optString(0, "").ifBlank { null }
                                                    modelThoughts = extractThoughts(firstCand)
                                                    val parts = firstCand.optJSONArray(1)
                                                    val m1 = (parts?.optJSONArray(0)?.opt(0) as? String).orEmpty()
                                                    val m2 = if (m1.isEmpty()) (parts?.opt(0) as? String).orEmpty() else m1
                                                    val m3 = if (m2.isEmpty()) (firstCand.opt(1) as? String).orEmpty() else m2
                                                    val extractedMedia = extractCandidateMedia(
                                                        firstCand,
                                                        allowRecursiveImageFallback = m3.contains("image_generation_content")
                                                    )
                                                    if (extractedMedia.isNotEmpty()) {
                                                        modelAttachments = extractedMedia
                                                    }
                                                    val parsedCanvas = extractCanvasDocument(firstCand, "canvas_$turnId")
                                                    if (parsedCanvas != null) {
                                                        canvasDoc = parsedCanvas
                                                    }

                                                    if (m3.isNotBlank() || modelAttachments.isNotEmpty()) {
                                                        val sanitized = sanitizeModelText(m3)
                                                        val (cleanModelText, combinedThoughts) = extractToolCodeBlocks(sanitized, modelThoughts)
                                                        modelText = cleanModelText
                                                        modelThoughts = combinedThoughts
                                                        break
                                                    }
                                                }
                                            }
                                        }
                                        if (modelText.isNotBlank() || canvasDoc != null || modelAttachments.isNotEmpty()) {
                                            chronologicalList.add(
                                                ChatMessage(
                                                    id = "m_$turnId",
                                                    conversationId = conversationId,
                                                    role = MessageRole.MODEL,
                                                    text = modelText,
                                                    thoughts = modelThoughts,
                                                    attachments = modelAttachments,
                                                    canvas = canvasDoc,
                                                    responseId = turnId,
                                                    choiceId = modelChoiceId
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "parseMessagesFromBody error: ${e.message}", e)
        }
        Log.d("GeminiWebClient", "parseMessagesFromBody parsed ${chronologicalList.size} messages for $conversationId")
        return chronologicalList
    }

    /**
     * Load Gems (bots) from Gemini Web using CNgdBe RPC.
     */
    suspend fun getGems(): Result<List<Gem>> = withContext(Dispatchers.IO) {
        try {
            if (cachedSnlm0e.isNullOrBlank()) {
                refreshTokensAndFetchModels()
            }
            val snlm0e = cachedSnlm0e ?: authRepository.getSnlm0eToken() ?: ""
            val cookie = authRepository.getCookieString()
            val fsid = cachedFdrFJe ?: ""
            val bl = cachedBuildLabel ?: DEFAULT_BUILD_LABEL

            val fReq = "[[[\"CNgdBe\",\"[3,[\\\"ru\\\"],0]\",null,\"system\"],[\"CNgdBe\",\"[2,[\\\"ru\\\"],0]\",null,\"custom\"]]]"
            val postData = "f.req=" + URLEncoder.encode(fReq, "UTF-8") + "&at=" + URLEncoder.encode(snlm0e, "UTF-8")
            val url = "${batchExecuteUrl()}?rpcids=CNgdBe&f.sid=$fsid&bl=$bl&hl=ru&_reqid=${nextReqId()}&rt=c"

            Log.d("GeminiWebClient", "getGems calling URL: $url")

            val request = Request.Builder()
                .url(url)
                .addHeader("User-Agent", USER_AGENT)
                .addHeader("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                .addHeader("Origin", "https://gemini.google.com")
                .addHeader("Referer", "https://gemini.google.com/")
                .addHeader("X-Same-Domain", "1")
                .addHeader("Cookie", cookie)
                .post(postData.toRequestBody("application/x-www-form-urlencoded;charset=UTF-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                Log.d("GeminiWebClient", "getGems responseCode: ${response.code}")
                if (!response.isSuccessful) {
                    return@withContext Result.failure(Exception("HTTP ${response.code}"))
                }
                val body = response.body?.string() ?: ""
                val gems = parseGemsFromBody(body)
                Result.success(gems)
            }
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "getGems failed: ${e.message}", e)
            Result.failure(e)
        }
    }

    internal fun parseGemsFromBody(body: String): List<Gem> {
        val result = mutableListOf<Gem>()
        val seenIds = mutableSetOf<String>()

        fun extractGemFromItem(item: JSONArray) {
            val id = item.optString(0, "")
            val details = item.optJSONArray(1)
            val name = if (details != null) details.optString(0, "") else item.optString(1, "")
            val desc = if (details != null) details.optString(1, "") else item.optString(2, "")
            val instructions = item.optJSONArray(2)?.optJSONArray(0)?.optString(0, "")
                ?: item.optJSONArray(2)?.optString(0, "")
                ?: ""

            if (id.isNotBlank() && name.isNotBlank() && !id.startsWith("c_") && !name.startsWith("[")) {
                if (id !in seenIds) {
                    seenIds.add(id)
                    result.add(
                        Gem(
                            id = id,
                            name = name,
                            description = desc,
                            systemInstructions = instructions,
                            isCustom = true
                        )
                    )
                }
            }
        }

        fun inspectArray(arr: JSONArray) {
            for (i in 0 until arr.length()) {
                val sub = arr.optJSONArray(i)
                if (sub != null) {
                    extractGemFromItem(sub)
                    inspectArray(sub)
                }
            }
        }

        try {
            for (line in body.split("\n")) {
                if (line.contains("CNgdBe") && line.contains("wrb.fr")) {
                    val start = line.indexOf("[")
                    if (start >= 0) {
                        val chunkArray = JSONArray(line.substring(start))
                        for (j in 0 until chunkArray.length()) {
                            val chunk = chunkArray.optJSONArray(j) ?: continue
                            if (chunk.optString(0) == "wrb.fr" && chunk.optString(1) == "CNgdBe") {
                                val innerStr = chunk.optString(2, "")
                                if (innerStr.isNotBlank() && innerStr != "null") {
                                    val innerData = JSONArray(innerStr)
                                    val gemsArr = innerData.optJSONArray(2) ?: innerData
                                    for (k in 0 until gemsArr.length()) {
                                        val gItem = gemsArr.optJSONArray(k)
                                        if (gItem != null) extractGemFromItem(gItem)
                                    }
                                    if (result.isEmpty()) {
                                        inspectArray(innerData)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "parseGemsFromBody error: ${e.message}", e)
        }
        Log.d("GeminiWebClient", "parseGemsFromBody parsed ${result.size} gems")
        return result
    }

    /**
     * Load Notebooks from Gemini Web using GraphQL executeQuery (and batchexecute fallback).
     */
    suspend fun getNotebooks(): Result<List<Notebook>> = withContext(Dispatchers.IO) {
        try {
            if (cachedSnlm0e.isNullOrBlank()) {
                refreshTokensAndFetchModels()
            }
            val cookie = authRepository.getCookieString()

            // 1. Primary: NotebooksDialogContentQuery via GEMINI_WEB_GRAPHQL executeQuery
            val querySig1 = URLEncoder.encode("2//7i/6hNce8+k21vSBk6MXemEMhzGDBdQT11Mb+ykkII=", "UTF-8")
            val url1 = graphqlUrl(querySig1)
            Log.d("GeminiWebClient", "getNotebooks calling GraphQL: $url1")

            val request1 = Request.Builder()
                .url(url1)
                .addHeader("User-Agent", USER_AGENT)
                .addHeader("Accept", "application/json")
                .addHeader("Origin", "https://gemini.google.com")
                .addHeader("Referer", "https://gemini.google.com/")
                .addHeader("X-Same-Domain", "1")
                .addHeader("Cookie", cookie)
                .get()
                .build()

            var notebooks = emptyList<Notebook>()
            client.newCall(request1).execute().use { response ->
                Log.d("GeminiWebClient", "getNotebooks GraphQL responseCode: ${response.code}")
                if (response.isSuccessful) {
                    val body = response.body?.string() ?: ""
                    Log.d("GeminiWebClient", "getNotebooks GraphQL body len=${body.length}: ${body.take(500)}")
                    notebooks = parseNotebooksFromGraphQL(body)
                }
            }

            // 2. Fallback: ConversationActionsMenuNotebooksQuery
            if (notebooks.isEmpty()) {
                val querySig2 = URLEncoder.encode("2/qS9gIrxih7jaGqabrvcI40IW6HsXmz9Jxm6ei90HrDI=", "UTF-8")
                val url2 = graphqlUrl(querySig2)
                Log.d("GeminiWebClient", "getNotebooks calling fallback GraphQL: $url2")
                val request2 = Request.Builder()
                    .url(url2)
                    .addHeader("User-Agent", USER_AGENT)
                    .addHeader("Accept", "application/json")
                    .addHeader("Origin", "https://gemini.google.com")
                    .addHeader("Referer", "https://gemini.google.com/")
                    .addHeader("X-Same-Domain", "1")
                    .addHeader("Cookie", cookie)
                    .get()
                    .build()
                client.newCall(request2).execute().use { response ->
                    Log.d("GeminiWebClient", "getNotebooks fallback responseCode: ${response.code}")
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: ""
                        Log.d("GeminiWebClient", "getNotebooks fallback body len=${body.length}: ${body.take(500)}")
                        notebooks = parseNotebooksFromGraphQL(body)
                    }
                }
            }

            Log.d("GeminiWebClient", "getNotebooks total parsed: ${notebooks.size}")
            Result.success(notebooks)
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "getNotebooks failed: ${e.message}", e)
            Result.failure(e)
        }
    }

    internal fun parseNotebooksFromGraphQL(body: String): List<Notebook> {
        val list = mutableListOf<Notebook>()
        val seenIds = mutableSetOf<String>()
        try {
            val clean = body.trim().removePrefix(")]}'").trim()
            val roots = mutableListOf<JSONObject>()
            if (clean.startsWith("[")) {
                val arr = JSONArray(clean)
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { roots.add(it) }
                }
            } else if (clean.startsWith("{")) {
                roots.add(JSONObject(clean))
            }

            for (root in roots) {
                val data = root.optJSONObject("data")
                val viewer = data?.optJSONObject("viewer")
                val rpcs = viewer?.optJSONObject("rpcs")

                // 1. Check listNotebooks.notebooks
                val listNb = rpcs?.optJSONObject("listNotebooks")
                val nbArray = listNb?.optJSONArray("notebooks")
                if (nbArray != null) {
                    for (i in 0 until nbArray.length()) {
                        val nb = nbArray.optJSONObject(i) ?: continue
                        val id = nb.optString("id", "")
                        val title = nb.optString("displayName", "").trim()
                        val count = nb.optDouble("sourceCount", 0.0).toInt()
                        if (id.isNotBlank() && title.isNotBlank() && id !in seenIds) {
                            seenIds.add(id)
                            list.add(Notebook(id = id, title = title, content = if (count > 0) "Источников: $count" else ""))
                        }
                    }
                }

                // 2. Check notebooks.bots
                val botsObj = rpcs?.optJSONObject("notebooks")
                val botsArray = botsObj?.optJSONArray("bots")
                if (botsArray != null) {
                    for (i in 0 until botsArray.length()) {
                        val bot = botsArray.optJSONObject(i) ?: continue
                        val id = bot.optString("externalUrlId", "")
                        val meta = bot.optJSONObject("publicMetadata")
                        val title = meta?.optString("name", "")?.trim() ?: ""
                        if (id.isNotBlank() && title.isNotBlank() && id !in seenIds) {
                            seenIds.add(id)
                            list.add(Notebook(id = id, title = title, content = ""))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "parseNotebooksFromGraphQL error: ${e.message}", e)
        }
        return list
    }

    internal fun parseNotebooksFromBody(body: String): List<Notebook> {
        val result = mutableListOf<Notebook>()
        val seenIds = mutableSetOf<String>()

        fun extractNotebookFromRow(row: JSONArray) {
            val title = row.optString(0, "").replace("thought\n", "").trim()
            val id = row.optString(2, "")
            val sources = row.optJSONArray(1)
            val sourcesCount = sources?.length() ?: 0
            if (id.isNotBlank() && title.isNotBlank() && id !in seenIds) {
                seenIds.add(id)
                result.add(
                    Notebook(
                        id = id,
                        title = title,
                        content = if (sourcesCount > 0) "Источников: $sourcesCount" else ""
                    )
                )
            }
        }

        fun inspectArray(arr: JSONArray) {
            for (i in 0 until arr.length()) {
                val sub = arr.optJSONArray(i)
                if (sub != null) {
                    extractNotebookFromRow(sub)
                    inspectArray(sub)
                }
            }
        }

        try {
            for (line in body.split("\n")) {
                if (line.contains("wXbhsf") && line.contains("wrb.fr")) {
                    val start = line.indexOf("[")
                    if (start >= 0) {
                        val chunkArray = JSONArray(line.substring(start))
                        for (j in 0 until chunkArray.length()) {
                            val chunk = chunkArray.optJSONArray(j) ?: continue
                            if (chunk.optString(0) == "wrb.fr" && chunk.optString(1) == "wXbhsf") {
                                val innerStr = chunk.optString(2, "")
                                if (innerStr.isNotBlank() && innerStr != "null") {
                                    val innerData = JSONArray(innerStr)
                                    val projects = innerData.optJSONArray(0) ?: innerData
                                    for (k in 0 until projects.length()) {
                                        val pRow = projects.optJSONArray(k)
                                        if (pRow != null) extractNotebookFromRow(pRow)
                                    }
                                    if (result.isEmpty()) {
                                        inspectArray(innerData)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "parseNotebooksFromBody error: ${e.message}", e)
        }
        Log.d("GeminiWebClient", "parseNotebooksFromBody parsed ${result.size} notebooks")
        return result
    }

    /**
     * Fork / Branch in new chat from a given message using Google RPC KDNZr.
     */
    suspend fun createBranchInNewChat(conversationId: String, messageId: String): Result<Conversation> = withContext(Dispatchers.IO) {
        try {
            val turnId = messageId.removePrefix("u_").removePrefix("m_")
            val payload = JSONArray().apply {
                put(conversationId)
                put(turnId)
            }
            val res = callBatchexecuteRPC("KDNZr", payload.toString())
            if (res.isSuccess) {
                val body = res.getOrThrow()
                var newConvoId = ""
                var newTitle = ""
                // callBatchexecuteRPC already extracts the inner wrb.fr payload string.
                try {
                    val innerArr = JSONArray(body)
                    val convoObj = innerArr.optJSONArray(0)
                    if (convoObj != null) {
                        val candidateId = convoObj.optString(0, "")
                        if (candidateId.isNotBlank() && candidateId != "null") {
                            newConvoId = candidateId
                            val t = convoObj.optString(1, "")
                            if (t != "null") newTitle = t
                        }
                    } else {
                        val directId = innerArr.optString(0, "")
                        if (directId.isNotBlank() && directId != "null" && !directId.startsWith("[")) {
                            newConvoId = directId
                        }
                    }
                } catch (_: Exception) {
                    // Fallback if raw batchexecute body was returned
                    for (line in body.split("\n")) {
                        if (line.contains("KDNZr") && line.contains("wrb.fr")) {
                            val start = line.indexOf("[")
                            if (start >= 0) {
                                val chunkArr = JSONArray(line.substring(start))
                                for (j in 0 until chunkArr.length()) {
                                    val chunk = chunkArr.optJSONArray(j) ?: continue
                                    if (chunk.optString(0) == "wrb.fr" && chunk.optString(1) == "KDNZr") {
                                        val innerStr = chunk.optString(2, "")
                                        if (innerStr.isNotBlank() && innerStr != "null") {
                                            val innerArr = JSONArray(innerStr)
                                            val convoObj = innerArr.optJSONArray(0)
                                            if (convoObj != null) {
                                                newConvoId = convoObj.optString(0, "")
                                                newTitle = convoObj.optString(1, "")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (newConvoId.isNotBlank()) {
                    return@withContext Result.success(
                        Conversation(id = newConvoId, title = newTitle.ifBlank { "Ветвь чата" })
                    )
                }
            }
            Result.failure(Exception("Не удалось создать ветвь чата на сервере"))
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "createBranchInNewChat error: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Executes a Google batchexecute RPC request with automatic token refresh on 400/401/403.
     */
    suspend fun callBatchexecuteRPC(
        rpcId: String,
        innerPayloadJson: String,
        allowRetry: Boolean = true
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            if (cachedSnlm0e.isNullOrBlank()) {
                refreshTokensAndFetchModels()
            }
            val snlm0e = cachedSnlm0e ?: authRepository.getSnlm0eToken() ?: ""
            val cookie = authRepository.getCookieString()
            val fsid = cachedFdrFJe ?: ""
            val bl = cachedBuildLabel ?: DEFAULT_BUILD_LABEL

            val fReq = "[[[\"$rpcId\",\"${innerPayloadJson.replace("\\", "\\\\").replace("\"", "\\\"")}\",null,\"generic\"]]]"
            val postData = "f.req=" + URLEncoder.encode(fReq, "UTF-8") + "&at=" + URLEncoder.encode(snlm0e, "UTF-8")
            val url = "${batchExecuteUrl()}?rpcids=$rpcId&f.sid=$fsid&bl=$bl&hl=ru&_reqid=${nextReqId()}&rt=c"

            Log.d("GeminiWebClient", "callBatchexecuteRPC $rpcId url: $url")
            Log.d("GeminiWebClient", "callBatchexecuteRPC $rpcId payload: $innerPayloadJson")

            val request = Request.Builder()
                .url(url)
                .addHeader("User-Agent", USER_AGENT)
                .addHeader("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                .addHeader("Origin", "https://gemini.google.com")
                .addHeader("Referer", "https://gemini.google.com/")
                .addHeader("X-Same-Domain", "1")
                .addHeader("Cookie", cookie)
                .post(postData.toRequestBody("application/x-www-form-urlencoded;charset=UTF-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                Log.d("GeminiWebClient", "callBatchexecuteRPC $rpcId status: ${response.code}")
                val body = response.body?.string() ?: ""
                if (!response.isSuccessful) {
                    if (allowRetry && response.code in listOf(400, 401, 403)) {
                        Log.w("GeminiWebClient", "RPC $rpcId HTTP ${response.code}, refreshing tokens and retrying...")
                        refreshTokensAndFetchModels()
                        return@withContext callBatchexecuteRPC(rpcId, innerPayloadJson, allowRetry = false)
                    }
                    Log.e("GeminiWebClient", "callBatchexecuteRPC $rpcId failed HTTP ${response.code}: $body")
                    return@withContext Result.failure(Exception("HTTP ${response.code}: $body"))
                }

                for (line in body.split("\n")) {
                    if (line.contains(rpcId) && line.contains("wrb.fr")) {
                        val start = line.indexOf("[")
                        if (start >= 0) {
                            val chunkArray = JSONArray(line.substring(start))
                            for (j in 0 until chunkArray.length()) {
                                val chunk = chunkArray.optJSONArray(j) ?: continue
                                if (chunk.optString(0) == "wrb.fr" && chunk.optString(1) == rpcId) {
                                    if (chunk.isNull(2)) {
                                        Log.w("GeminiWebClient", "callBatchexecuteRPC $rpcId wrb.fr payload is null")
                                        return@withContext Result.failure(Exception("RPC $rpcId returned null"))
                                    }
                                    val innerStr = chunk.optString(2, "")
                                    if (innerStr.isBlank() || innerStr == "null") {
                                        Log.w("GeminiWebClient", "callBatchexecuteRPC $rpcId wrb.fr payload is blank/null")
                                        return@withContext Result.failure(Exception("RPC $rpcId returned empty payload"))
                                    }
                                    Log.d("GeminiWebClient", "callBatchexecuteRPC $rpcId wrb.fr: $innerStr")
                                    return@withContext Result.success(innerStr)
                                }
                            }
                        }
                    }
                }
                Result.success(body)
            }
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "callBatchexecuteRPC $rpcId exception: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Synthesizes natural neural speech using Gemini Web's official ReadAloud RPC (`XqA3Ic`).
     * Returns Pair(audioBytes, fileExtension) where fileExtension is "ogg", "mp3", "wav", or "m4a".
     */
    suspend fun synthesizeSpeech(
        text: String,
        languageCode: String? = null
    ): Result<Pair<ByteArray, String>> = withContext(Dispatchers.IO) {
        try {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("Empty text for TTS"))
            }
            val lang = languageCode ?: if (trimmed.any { it in '\u0400'..'\u04FF' }) "ru-RU" else "en-US"
            val payload = JSONArray().apply {
                put(JSONObject.NULL)
                put(trimmed.take(4000))
                put(lang)
                put(JSONObject.NULL)
                put(2)
            }.toString()

            val rpcResult = callBatchexecuteRPC("XqA3Ic", payload)
            if (rpcResult.isFailure) {
                return@withContext Result.failure(rpcResult.exceptionOrNull() ?: Exception("XqA3Ic failed"))
            }
            val innerStr = rpcResult.getOrNull() ?: ""
            val parsed: Any? = try {
                when {
                    innerStr.trimStart().startsWith("[") -> JSONArray(innerStr)
                    innerStr.trimStart().startsWith("{") -> JSONObject(innerStr)
                    else -> innerStr
                }
            } catch (_: Exception) {
                innerStr
            }

            val b64 = findLongestBase64Audio(parsed)
                ?: return@withContext Result.failure(Exception("XqA3Ic: audio payload not found (len=${innerStr.length})"))

            val cleanB64 = b64.substringAfter("base64,", b64).replace("\\s".toRegex(), "")
            val bytes = Base64.decode(cleanB64, Base64.DEFAULT)
            if (bytes.size < 64) {
                return@withContext Result.failure(Exception("XqA3Ic: decoded audio too small (${bytes.size} bytes)"))
            }
            val ext = detectAudioExtension(bytes)
            Log.d("GeminiWebClient", "synthesizeSpeech XqA3Ic ok: ${bytes.size} bytes (.$ext) lang=$lang")
            Result.success(bytes to ext)
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "synthesizeSpeech XqA3Ic error: ${e.message}", e)
            Result.failure(e)
        }
    }

    private fun findLongestBase64Audio(node: Any?): String? {
        var best: String? = null
        fun visit(item: Any?) {
            when (item) {
                is String -> {
                    val trimmed = item.trim()
                    val candidate = trimmed.substringAfter("base64,", trimmed)
                    if (candidate.length >= 120 &&
                        (best == null || candidate.length > best!!.length) &&
                        candidate.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '/' || it == '=' || it == '-' || it == '_' || it == '\n' || it == '\r' }
                    ) {
                        best = candidate
                    }
                }
                is JSONArray -> {
                    for (i in 0 until item.length()) {
                        visit(item.opt(i))
                    }
                }
                is JSONObject -> {
                    val keys = item.keys()
                    while (keys.hasNext()) {
                        visit(item.opt(keys.next()))
                    }
                }
            }
        }
        visit(node)
        return best
    }

    private fun detectAudioExtension(bytes: ByteArray): String {
        if (bytes.size >= 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            // "OggS"
            if (b0 == 0x4F && b1 == 0x67 && b2 == 0x67 && b3 == 0x53) return "ogg"
            // "RIFF" (WAV)
            if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46) return "wav"
            // "ID3" or MP3 frame sync (0xFF 0xE0+)
            if ((b0 == 0x49 && b1 == 0x44 && b2 == 0x33) || (b0 == 0xFF && (b1 and 0xE0) == 0xE0)) return "mp3"
            // "fLaC"
            if (b0 == 0x66 && b1 == 0x4C && b2 == 0x61 && b3 == 0x43) return "flac"
            // MP4/M4A ftyp at offset 4
            if (bytes.size >= 8 &&
                bytes[4] == 'f'.code.toByte() &&
                bytes[5] == 't'.code.toByte() &&
                bytes[6] == 'y'.code.toByte() &&
                bytes[7] == 'p'.code.toByte()
            ) return "m4a"
        }
        return "ogg"
    }

    /**
     * Rename conversation using MUAZcd (UpdateConversation RPC).
     */
    suspend fun renameConversation(conversationId: String, newTitle: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val fieldMask = JSONArray().put(JSONArray().put("title"))
            val convoProto = JSONArray().apply {
                put(conversationId)
                put(newTitle)
            }
            val updateReq = JSONArray().apply {
                put(JSONObject.NULL)
                put(fieldMask)
                put(convoProto)
            }
            val res = callBatchexecuteRPC("MUAZcd", updateReq.toString())
            Result.success(res.isSuccess)
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "renameConversation error: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Delete conversation using GzXR5e (DeleteConversation RPC).
     */
    suspend fun deleteConversation(conversationId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val deleteReq = JSONArray().apply {
                put(conversationId)
            }
            val res = callBatchexecuteRPC("GzXR5e", deleteReq.toString())
            Result.success(res.isSuccess)
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "deleteConversation error: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Move conversation to notebook using MUAZcd (UpdateConversation RPC with bot_id, bot_project_metadata, and project_id).
     */
    suspend fun addConversationToNotebook(conversationId: String, notebookId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val targetId = if (notebookId.startsWith("notebooks/")) notebookId else "notebooks/$notebookId"
            val fieldMask = JSONArray().apply {
                put(JSONArray().apply {
                    put("bot_id")
                    put("bot_project_metadata")
                    put("project_id")
                })
            }
            val convoProto = JSONArray().apply {
                put(conversationId)
                for (i in 1..6) {
                    put(JSONObject.NULL)
                }
                put(targetId) // field 8 (index 7): bot_id
                for (i in 8..12) {
                    put(JSONObject.NULL)
                }
                put(JSONArray().apply { put(2) }) // field 14 (index 13): bot_project_metadata [2] (BOT_PROJECT_TYPE_NOTEBOOK)
                for (i in 14..26) {
                    put(JSONObject.NULL)
                }
                put(targetId) // field 28 (index 27): project_id
            }
            val updateReq = JSONArray().apply {
                put(JSONObject.NULL)
                put(fieldMask)
                put(convoProto)
            }
            val res = callBatchexecuteRPC("MUAZcd", updateReq.toString())
            Result.success(res.isSuccess)
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "addConversationToNotebook error: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Remove conversation from notebook using MUAZcd (UpdateConversation RPC clearing bot_id, bot_project_metadata and project_id).
     */
    suspend fun removeConversationFromNotebook(conversationId: String, notebookId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val fieldMask = JSONArray().apply {
                put(JSONArray().apply {
                    put("bot_id")
                    put("bot_project_metadata")
                    put("project_id")
                })
            }
            val convoProto = JSONArray().apply {
                put(conversationId)
                for (i in 1..6) {
                    put(JSONObject.NULL)
                }
                put("") // field 8 (index 7): bot_id cleared
                for (i in 8..12) {
                    put(JSONObject.NULL)
                }
                put(JSONArray()) // field 14 (index 13): bot_project_metadata cleared
                for (i in 14..26) {
                    put(JSONObject.NULL)
                }
                put("") // field 28 (index 27): project_id cleared
            }
            val updateReq = JSONArray().apply {
                put(JSONObject.NULL)
                put(fieldMask)
                put(convoProto)
            }
            val res = callBatchexecuteRPC("MUAZcd", updateReq.toString())
            Result.success(res.isSuccess)
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "removeConversationFromNotebook error: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Create a notebook using oMH3Zd (CreateBot RPC with project metadata).
     */
    suspend fun createNotebook(title: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val botProto = JSONArray().apply {
                put(title)
                put("")
                for (i in 2..15) {
                    put(JSONObject.NULL)
                }
                put(JSONArray().apply {
                    put(2)
                    put(JSONObject.NULL)
                    put(JSONObject.NULL)
                    put(JSONObject.NULL)
                    put(1)
                })
            }
            val createReq = JSONArray().apply {
                put(botProto)
            }
            val res = callBatchexecuteRPC("oMH3Zd", createReq.toString())
            if (res.isSuccess) {
                val innerStr = res.getOrThrow()
                Log.w("GeminiWebClient", "oMH3Zd response: ${innerStr.take(300)}")
                var newId = ""
                fun extractFirstBotId(obj: Any?): String? {
                    return when (obj) {
                        is String -> obj.takeIf { it.isNotBlank() && it != "null" && !it.startsWith("[") }
                        is JSONArray -> {
                            for (idx in 0 until obj.length()) {
                                val found = extractFirstBotId(obj.opt(idx))
                                if (found != null) return found
                            }
                            null
                        }
                        else -> null
                    }
                }
                try {
                    val arr = JSONArray(innerStr)
                    newId = extractFirstBotId(arr) ?: ""
                } catch (_: Exception) {}
                if (newId.isNotBlank()) {
                    Log.w("GeminiWebClient", "createNotebook success id: $newId")
                    Result.success(newId)
                } else {
                    Result.failure(Exception("Сервер не вернул ID созданного блокнота"))
                }
            } else {
                Result.failure(res.exceptionOrNull() ?: Exception("createNotebook RPC failed"))
            }
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "createNotebook error: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Delete a notebook using UXcSJb (DeleteBot RPC).
     */
    suspend fun deleteNotebook(notebookId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val id = if (notebookId.startsWith("notebooks/")) notebookId else "notebooks/$notebookId"
            val deleteReq = JSONArray().apply {
                put(id)
            }
            val res = callBatchexecuteRPC("UXcSJb", deleteReq.toString())
            Result.success(res.isSuccess)
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "deleteNotebook error: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Upload an image or file using Google's Scotty resumable push uploader.
     * Returns the server reference path (e.g. /contrib_service/ttl_1d/...).
     */
    suspend fun uploadFile(
        data: ByteArray,
        fileName: String,
        mimeType: String
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            if (cachedPushId.isNullOrBlank()) {
                refreshTokensAndFetchModels()
            }
            val pushId = cachedPushId ?: return@withContext Result.failure(Exception("Missing pushId parameter"))
            val pctx = cachedPctx ?: ""
            val cookie = authRepository.getCookieString()

            val cleanName = fileName.replace("\r", "").replace("\n", "").trim().ifEmpty { "upload.bin" }

            val startReqBuilder = Request.Builder()
                .url("https://push.clients6.google.com/upload/")
                .addHeader("Origin", "https://gemini.google.com")
                .addHeader("Referer", "https://gemini.google.com/")
                .addHeader("X-Tenant-Id", "bard-storage")
                .addHeader("Push-ID", pushId)
                .addHeader("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                .addHeader("X-Goog-Upload-Command", "start")
                .addHeader("X-Goog-Upload-Protocol", "resumable")
                .addHeader("X-Goog-Upload-Header-Content-Length", data.size.toString())
                .addHeader("Cookie", cookie)

            if (pctx.isNotBlank()) {
                startReqBuilder.addHeader("X-Client-Pctx", pctx)
            }

            val startPost = "File name: $cleanName"
            val startReq = startReqBuilder
                .post(startPost.toRequestBody("application/x-www-form-urlencoded;charset=UTF-8".toMediaType()))
                .build()

            var uploadUrl: String? = null
            client.newCall(startReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(Exception("Scotty start failed: HTTP ${resp.code}"))
                }
                uploadUrl = resp.header("x-goog-upload-url") ?: resp.header("X-Goog-Upload-URL")
            }

            val putUrl = uploadUrl ?: return@withContext Result.failure(Exception("Scotty start did not return upload url"))

            val finalizeReqBuilder = Request.Builder()
                .url(putUrl)
                .addHeader("Origin", "https://gemini.google.com")
                .addHeader("Referer", "https://gemini.google.com/")
                .addHeader("X-Tenant-Id", "bard-storage")
                .addHeader("Push-ID", pushId)
                .addHeader("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
                .addHeader("X-Goog-Upload-Command", "upload, finalize")
                .addHeader("X-Goog-Upload-Offset", "0")
                .addHeader("Cookie", cookie)

            if (pctx.isNotBlank()) {
                finalizeReqBuilder.addHeader("X-Client-Pctx", pctx)
            }

            val finalizeReq = finalizeReqBuilder
                .post(data.toRequestBody("application/octet-stream".toMediaType()))
                .build()

            client.newCall(finalizeReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(Exception("Scotty finalize failed: HTTP ${resp.code}"))
                }
                val ref = resp.body?.string()?.trim() ?: ""
                if (!ref.startsWith("/")) {
                    return@withContext Result.failure(Exception("Invalid ref received: $ref"))
                }
                Log.d("GeminiWebClient", "File uploaded successfully: $cleanName -> $ref")
                Result.success(ref)
            }
        } catch (e: Exception) {
            Log.e("GeminiWebClient", "Upload error: ${e.message}", e)
            Result.failure(e)
        }
    }

    /**
     * Transcribes an audio recording autonomously using Gemini's native multimodal audio engine,
     * with zero dependencies on GMS or Google speech services.
     */
    suspend fun transcribeAttachment(
        att: Attachment
    ): Result<String> = withContext(Dispatchers.IO) {
        var tempConvoId: String? = null
        try {
            var recognizedText = ""
            sendMessageStream(
                conversationId = null,
                prompt = "Транскрибируй эту аудиозапись дословно на языке оригинала. Выведи ТОЛЬКО расшифрованный текст без кавычек, без оформления, без пояснений и без дополнительных слов.",
                modelId = "default",
                attachments = listOf(att)
            ).collect { msg ->
                if (msg.conversationId.startsWith("c_")) {
                    tempConvoId = msg.conversationId
                }
                if (msg.text.isNotBlank()) {
                    recognizedText = msg.text
                }
            }
            val clean = recognizedText.trim().removeSurrounding("\"").removeSurrounding("'")
            Result.success(clean)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            val convoToDelete = tempConvoId
            if (!convoToDelete.isNullOrBlank()) {
                try {
                    deleteConversation(convoToDelete)
                    Log.d("GeminiWebClient", "Deleted temp transcription chat: $convoToDelete")
                } catch (e: Exception) {
                    Log.w("GeminiWebClient", "Failed to delete temp transcription chat $convoToDelete: ${e.message}")
                }
            }
        }
    }

    suspend fun transcribeAudio(
        audioBytes: ByteArray,
        mimeType: String = "audio/mp4"
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val uploadRes = uploadFile(audioBytes, "voice_record.m4a", mimeType)
            if (uploadRes.isFailure) {
                return@withContext Result.failure(uploadRes.exceptionOrNull() ?: Exception("Не удалось загрузить аудио"))
            }
            val ref = uploadRes.getOrNull() ?: return@withContext Result.failure(Exception("Пустой ответ от сервера загрузки"))
            val att = Attachment(
                id = java.util.UUID.randomUUID().toString(),
                name = "voice_record.m4a",
                mimeType = mimeType,
                url = ref,
                sizeBytes = audioBytes.size.toLong()
            )
            transcribeAttachment(att)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Downloads a Google Drive file (or exports Google Docs/Sheets/Slides) or a Google Photos image
     * using the active authenticated Google session cookies, returning (bytes, resolvedMimeType).
     */
    suspend fun downloadCloudFileBytes(
        fileId: String,
        pageUrl: String,
        directImageUrl: String? = null,
        fallbackMime: String = "application/octet-stream"
    ): Result<Pair<ByteArray, String>> = withContext(Dispatchers.IO) {
        try {
            authRepository.syncFromSystemCookieManager()
            val cookieStr = authRepository.getCookieString()
            if (cookieStr.isBlank()) return@withContext Result.failure(Exception("Нет активной сессии Google"))

            val candidates = mutableListOf<Pair<String, String>>()
            if (!directImageUrl.isNullOrBlank() && directImageUrl.startsWith("https://")) {
                candidates.add(directImageUrl to "image/jpeg")
            }
            val accIdx = authRepository.getActiveAccountIndex()
            when {
                pageUrl.contains("docs.google.com/document/d/") -> {
                    candidates.add("https://docs.google.com/u/$accIdx/document/d/$fileId/export?format=pdf" to "application/pdf")
                }
                pageUrl.contains("docs.google.com/spreadsheets/d/") -> {
                    candidates.add("https://docs.google.com/u/$accIdx/spreadsheets/d/$fileId/export?format=csv" to "text/csv")
                }
                pageUrl.contains("docs.google.com/presentation/d/") -> {
                    candidates.add("https://docs.google.com/u/$accIdx/presentation/d/$fileId/export/pdf" to "application/pdf")
                }
                fileId.length >= 15 && !pageUrl.contains("photos.google.com") -> {
                    candidates.add("https://drive.usercontent.google.com/download?id=$fileId&export=download&authuser=$accIdx" to fallbackMime)
                    candidates.add("https://drive.google.com/u/$accIdx/uc?export=download&id=$fileId" to fallbackMime)
                    // Fallback for Google Docs/Sheets opened via drive.google.com/file/d/
                    candidates.add("https://docs.google.com/u/$accIdx/document/d/$fileId/export?format=pdf" to "application/pdf")
                    candidates.add("https://docs.google.com/u/$accIdx/spreadsheets/d/$fileId/export?format=csv" to "text/csv")
                }
            }

            var lastErr = "Не удалось скачать файл"
            for ((url, expectedMime) in candidates) {
                try {
                    val req = Request.Builder()
                        .url(url)
                        .addHeader("User-Agent", USER_AGENT)
                        .addHeader("Cookie", cookieStr)
                        .addHeader("Referer", "https://drive.google.com/")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val ct = resp.header("Content-Type")?.substringBefore(";")?.trim().orEmpty()
                            val bytes = resp.body?.bytes() ?: ByteArray(0)
                            if (bytes.isNotEmpty() && !ct.startsWith("text/html")) {
                                val finalMime = ct.takeIf { it.isNotBlank() && it != "application/octet-stream" } ?: expectedMime
                                return@withContext Result.success(bytes to finalMime)
                            } else {
                                lastErr = "Получен HTML вместо файла ($ct)"
                            }
                        } else {
                            lastErr = "HTTP ${resp.code}"
                        }
                    }
                } catch (e: Exception) {
                    lastErr = e.message ?: "Ошибка сети"
                }
            }
            Result.failure(Exception(lastErr))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Fetch task metadata/summary via mXV10b RPC.
     */
    suspend fun getTaskMetadata(conversationId: String): Result<String?> = withContext(Dispatchers.IO) {
        try {
            val payload = JSONArray().put(conversationId)
            val res = callBatchexecuteRPC("mXV10b", payload.toString())
            if (res.isSuccess) {
                val arr = JSONArray(res.getOrThrow())
                val item = arr.optJSONArray(0)
                val summary = item?.optString(6, "")?.takeIf { it.isNotBlank() && it != "null" }
                    ?: item?.optString(15, "")?.takeIf { it.isNotBlank() && it != "null" }
                Result.success(summary)
            } else {
                Result.failure(res.exceptionOrNull() ?: Exception("mXV10b failed"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Clear unread indicator (blue dot) on a task/conversation via MUAZcd unread_metadata RPC.
     */
    suspend fun markConversationRead(conversationId: String, lastResponseId: String?): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val respPair = if (!lastResponseId.isNullOrBlank()) {
                JSONArray().apply {
                    put(JSONArray().put(conversationId).put(lastResponseId))
                    put(0)
                }
            } else JSONObject.NULL
            val convoObj = JSONArray().apply {
                put(conversationId)
                for (i in 1..5) put(JSONObject.NULL)
                put(respPair)
            }
            val payload = JSONArray().apply {
                put(JSONObject.NULL)
                put(JSONArray().put(JSONArray().put("unread_metadata")))
                put(convoObj)
            }
            val res = callBatchexecuteRPC("MUAZcd", payload.toString())
            Result.success(res.isSuccess)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Mobile Safari/537.36"
        const val GEMINI_APP_URL = "https://gemini.google.com/app"
        const val BATCH_EXECUTE_URL = "https://gemini.google.com/_/BardChatUi/data/batchexecute"
        const val STREAM_GENERATE_URL = "https://gemini.google.com/_/BardChatUi/data/assistant.lamda.BardFrontendService/StreamGenerate"
        const val DEFAULT_BUILD_LABEL = "boq_gemini-web-uiserver_20261025.09_p0"

        /**
         * Extracts a Canvas document (HTML or Markdown/table) from candidate[30][0].
         * Supports both HTML documents (cItem[19]) and text/markdown documents (cItem[4]/[11]/[15]/[20]).
         */
        internal fun extractCanvasDocument(cand: JSONArray?, fallbackId: String): CanvasDocument? {
            val cand30 = cand?.optJSONArray(30) ?: return null
            if (cand30.length() == 0) return null
            val cItem = cand30.optJSONArray(0) ?: return null
            val docId = cItem.optString(0, fallbackId).takeIf { it.isNotBlank() && it != "null" } ?: fallbackId
            val docTitle = cItem.optString(2, "Документ Canvas").takeIf { it.isNotBlank() && it != "null" } ?: "Документ Canvas"
            val docFileName = cItem.optString(9, "").takeIf { it != "null" } ?: ""

            fun extractTextFromSlot(slotIdx: Int): String {
                if (slotIdx >= cItem.length() || cItem.isNull(slotIdx)) return ""
                val arr = cItem.optJSONArray(slotIdx)
                if (arr != null) {
                    for (i in (arr.length() - 1) downTo 0) {
                        if (!arr.isNull(i)) {
                            val s = arr.optString(i, "")
                            if (s.isNotBlank() && s != "null" && !s.startsWith("[")) return s
                        }
                    }
                    return ""
                }
                val s = cItem.optString(slotIdx, "")
                return if (s.isNotBlank() && s != "null" && !s.startsWith("[")) s else ""
            }

            var docContent = extractTextFromSlot(19)
            if (docContent.isBlank()) {
                for (slot in listOf(4, 11, 15, 20, 3)) {
                    val candidate = extractTextFromSlot(slot)
                    if (candidate.length > docContent.length) {
                        docContent = candidate
                    }
                }
            }
            if (docContent.isBlank()) return null

            val isHtml = docFileName.endsWith(".html", ignoreCase = true) ||
                docContent.contains("<html", ignoreCase = true) ||
                docContent.contains("<!doctype html", ignoreCase = true)
            return CanvasDocument(
                id = docId,
                title = docTitle,
                content = docContent,
                language = if (isHtml) "html" else "markdown"
            )
        }

        internal fun sanitizeModelText(raw: String): String {
            return raw
                .replace(Regex("""https?://googleusercontent\.com/\S+"""), "")
                .replace(Regex("""\s*\[\d+(?:\.\d+)+(?:,\s*\d+(?:\.\d+)+)*\]"""), "")
                .replace(Regex("""\n{3,}"""), "\n\n")
                .trim()
        }

        /**
         * Extracts user-uploaded attachments from hNvQHb turn[2].
         * Verified path: turn[2][0][4][0][3][i] -> [2]=filename, [3]=https://lh3.googleusercontent.com/gg/...
         */
        internal fun extractUserAttachments(turn2: JSONArray?): List<Attachment> {
            if (turn2 == null) return emptyList()
            val result = mutableListOf<Attachment>()
            val seenUrls = mutableSetOf<String>()
            val root = turn2.optJSONArray(0)?.optJSONArray(4)?.optJSONArray(0)
            if (root != null) {
                for (groupIdx in listOf(3, 4)) {
                    val items = root.optJSONArray(groupIdx) ?: continue
                    for (i in 0 until items.length()) {
                        val item = items.optJSONArray(i) ?: continue
                        val name = item.optString(2, "").takeIf { it.isNotBlank() && it != "null" } ?: "Вложение"
                        val directUrl = item.optString(3, "").takeIf { it.startsWith("https://") }
                        val thumbUrl = item.optJSONArray(7)?.optString(0, "")?.takeIf { it.startsWith("https://") }
                        val url = directUrl ?: thumbUrl
                        val dedupKey = url ?: "name:$name:$i"
                        if (url == null && name == "Вложение") continue
                        if (seenUrls.add(dedupKey)) {
                            val lower = name.lowercase()
                            val mime = when {
                                lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
                                lower.endsWith(".png") -> "image/png"
                                lower.endsWith(".webp") -> "image/webp"
                                lower.endsWith(".gif") -> "image/gif"
                                lower.endsWith(".heic") || lower.endsWith(".heif") || lower.endsWith(".bmp") -> "image/jpeg"
                                lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".webm") -> "video/mp4"
                                lower.endsWith(".pdf") -> "application/pdf"
                                else -> "application/octet-stream"
                            }
                            result.add(
                                Attachment(
                                    id = "u_att_${i}_${dedupKey.hashCode()}",
                                    name = name,
                                    mimeType = mime,
                                    url = url,
                                    previewUrl = thumbUrl ?: url,
                                    isGenerated = false,
                                    isVideo = mime.startsWith("video/")
                                )
                            )
                        }
                    }
                    if (result.isNotEmpty()) break
                }
            }
            return result
        }

        /**
         * Extracts generated videos (Veo: cand[12][0]["60"]) and generated images (Imagen: cand[12][7] + recursive gg/gg-dl fallback)
         * from a candidate JSONArray (works for both StreamGenerate and hNvQHb without JSONArray.toString() slash escaping issues).
         */
        internal fun extractCandidateMedia(
            cand: JSONArray?,
            allowRecursiveImageFallback: Boolean = false
        ): List<Attachment> {
            if (cand == null) return emptyList()
            val result = mutableListOf<Attachment>()
            val seenUrls = mutableSetOf<String>()

            // 1. Generated videos: cand[12][0]["60"][vIdx][0][0][0]
            val cand12 = cand.optJSONArray(12)
            val metaObj = cand12?.optJSONObject(0)
                ?: cand12?.optJSONArray(0)?.optJSONObject(0)
            val videoList = metaObj?.optJSONArray("60")
            if (videoList != null) {
                for (vIdx in 0 until videoList.length()) {
                    val vEntry = videoList.optJSONArray(vIdx)?.optJSONArray(0) ?: continue
                    val vMeta = vEntry.optJSONArray(0)?.optJSONArray(0)
                        ?: vEntry.optJSONArray(0)
                        ?: continue
                    val fileName = vMeta.optString(2, "video.mp4").takeIf { it.isNotBlank() && it != "null" } ?: "video.mp4"
                    val urlsArr = vMeta.optJSONArray(7)
                    val previewOrStream = urlsArr?.optString(0, "")?.takeIf { it.startsWith("https://") }
                    val downloadUrl = urlsArr?.optString(1, "")?.takeIf { it.startsWith("https://") }
                    val posterFallback = vEntry.optJSONArray(8)?.optJSONArray(7)?.optString(1, "")?.takeIf { it.startsWith("https://") }
                    val mime = vMeta.optString(11, "video/mp4").takeIf { it.isNotBlank() && it != "null" } ?: "video/mp4"
                    val primaryUrl = downloadUrl ?: previewOrStream ?: continue
                    if (seenUrls.add(primaryUrl)) {
                        if (previewOrStream != null) seenUrls.add(previewOrStream)
                        result.add(
                            Attachment(
                                id = "gen_vid_${vIdx}_${primaryUrl.hashCode()}",
                                name = fileName,
                                mimeType = mime,
                                url = primaryUrl,
                                downloadUrl = downloadUrl ?: primaryUrl,
                                previewUrl = previewOrStream ?: posterFallback,
                                isGenerated = true,
                                isVideo = true
                            )
                        )
                    }
                }
            }

            // 2. Structured generated images: cand[12][7][0]
            val imgGroups = cand12?.optJSONArray(7)?.optJSONArray(0)
            if (imgGroups != null) {
                for (i in 0 until imgGroups.length()) {
                    val imgEntry = imgGroups.optJSONArray(i) ?: continue
                    val imgInfo = imgEntry.optJSONArray(0)?.optJSONArray(3)
                    val imgName = imgInfo?.optString(2, "")?.takeIf { it.isNotBlank() && it != "null" } ?: "Сгенерированное изображение"
                    val imgUrl = imgInfo?.optString(3, "")?.takeIf { it.startsWith("https://") }
                    val dlUrl = imgEntry.optJSONArray(3)?.optJSONArray(22)?.optJSONArray(7)?.optString(1, "")?.takeIf { it.startsWith("https://") }
                    if (imgUrl != null && seenUrls.add(imgUrl)) {
                        result.add(
                            Attachment(
                                id = "gen_img_${i}_${imgUrl.hashCode()}",
                                name = imgName,
                                mimeType = "image/jpeg",
                                url = imgUrl,
                                downloadUrl = dlUrl ?: imgUrl,
                                previewUrl = imgUrl,
                                isGenerated = true,
                                isVideo = false
                            )
                        )
                    }
                }
            }

            // 3. Recursive fallback for Imagen URLs ONLY when the response explicitly references image_generation_content
            // (prevents capturing internal cloud-browser step screenshots from remy_actor tasks like Pikabu)
            if (result.isEmpty() && allowRecursiveImageFallback) {
                fun inspectForImages(obj: Any?) {
                    when (obj) {
                        is JSONArray -> {
                            for (idx in 0 until obj.length()) {
                                inspectForImages(obj.opt(idx))
                            }
                        }
                        is JSONObject -> {
                            val keys = obj.keys()
                            while (keys.hasNext()) {
                                inspectForImages(obj.opt(keys.next()))
                            }
                        }
                        is String -> {
                            if (obj.startsWith("https://lh3.googleusercontent.com/gg-dl/") ||
                                obj.startsWith("https://lh3.googleusercontent.com/gg/") ||
                                obj.contains("work.fife.usercontent.google.com")
                            ) {
                                if (seenUrls.add(obj)) {
                                    result.add(
                                        Attachment(
                                            id = "gen_img_${result.size}_${obj.hashCode()}",
                                            name = "Сгенерированное изображение",
                                            mimeType = "image/jpeg",
                                            url = obj,
                                            downloadUrl = obj,
                                            previewUrl = obj,
                                            isGenerated = true,
                                            isVideo = false
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
                inspectForImages(cand)
            }
            return result
        }

        /**
         * Extracts full model thoughts from candidate[37].
         * Combines both candidate[37][0][0] (summary) and all detailed step blocks in candidate[37][1]
         * (including multi-step reasoning and search actions), returning the richest complete version.
         */
        internal fun extractThoughts(cand: JSONArray?): String? {
            val c37 = cand?.optJSONArray(37) ?: return null
            val summary = c37.optJSONArray(0)?.optString(0, "")?.takeIf { it.isNotBlank() && it != "null" }
                ?: c37.optString(0, "").takeIf { it.isNotBlank() && it != "null" && !it.startsWith("[") }

            val stepsArr = c37.optJSONArray(1)
            val stepParts = mutableListOf<String>()
            if (stepsArr != null) {
                for (i in 0 until stepsArr.length()) {
                    val step = stepsArr.optJSONArray(i) ?: continue
                    val fullStepText = step.optJSONArray(0)?.optString(0, "")
                        ?.takeIf { it.isNotBlank() && it != "null" }
                    if (fullStepText != null) {
                        stepParts.add(fullStepText.trim())
                    } else {
                        val title = step.optString(5, "").takeIf { it.isNotBlank() && it != "null" }
                            ?: step.optString(1, "").takeIf { it.isNotBlank() && it != "null" }
                        val body = step.optString(6, "").takeIf { it.isNotBlank() && it != "null" }
                        val combined = listOfNotNull(
                            title?.let { "**$it**" },
                            body
                        ).joinToString("\n")
                        if (combined.isNotBlank()) {
                            stepParts.add(combined.trim())
                        }
                    }
                }
            }

            val joinedSteps = stepParts.distinct().joinToString("\n\n").trim()
            return when {
                joinedSteps.isNotBlank() && (summary == null || joinedSteps.length >= summary.length) -> joinedSteps
                !summary.isNullOrBlank() -> summary.trim()
                else -> null
            }
        }

        private val TOOL_CODE_BLOCK_REGEX = Regex(
            """```[^\n]*\?code_(?:reference|stdout)[^\n]*\n[\s\S]*?```"""
        )

        /**
         * Moves Gemini's internal code-execution blocks (python?code_reference, text?code_stdout)
         * out of the main response text into the collapsible thoughts section.
         */
        internal fun extractToolCodeBlocks(rawText: String, existingThoughts: String?): Pair<String, String?> {
            val matches = TOOL_CODE_BLOCK_REGEX.findAll(rawText).map { it.value.trim() }.toList()
            if (matches.isEmpty()) return rawText to existingThoughts
            val cleanedText = TOOL_CODE_BLOCK_REGEX.replace(rawText, "")
                .replace(Regex("""\n{3,}"""), "\n\n")
                .trim()
            val toolSection = matches.joinToString("\n\n")
            val combinedThoughts = if (existingThoughts.isNullOrBlank()) {
                toolSection
            } else {
                "${existingThoughts.trim()}\n\n$toolSection"
            }
            return cleanedText to combinedThoughts
        }

        private val PATTERN_SNLM0E = Pattern.compile("\"SNlM0e\":\"([^\"]+)\"")
        private val PATTERN_THYKHD = Pattern.compile("\"thykhd\":\"([^\"]+)\"")
        private val PATTERN_AFW_TOKEN = Pattern.compile("\"(AFWLbD[^\"]+)\"")
        private val PATTERN_FDRFJE = Pattern.compile("\"FdrFJe\":\"([^\"]+)\"")
        private val PATTERN_CFB2H = Pattern.compile("\"cfb2h\":\"([^\"]+)\"")
        private val PATTERN_BOQ_BL = Pattern.compile("\"(boq_gemini-web-uiserver_[0-9._p]+)\"")
        private val PATTERN_PUSH_ID = Pattern.compile("\"qKIAYe\":\"([^\"]+)\"")
        private val PATTERN_PCTX = Pattern.compile("\"Ylro7b\":\"([^\"]+)\"")
        private val PATTERN_SPEECH_API_KEY = Pattern.compile("\"VVlN6d\":\"(AIzaSy[^\"]+)\"")
        const val DEFAULT_SPEECH_API_KEY = "AIzaSyD6n9asBjvx1yBHfhFhfw_kpS9Faq0BZHM"
        private val PATTERN_WEBCHANNEL_API_KEY = Pattern.compile("\"d2zJAe\":\"(AIzaSy[^\"]+)\"")
        private val PATTERN_SERVER_TOKEN = Pattern.compile("\"PI9WOb\":\"([^\"]{20,})\"")

        fun resolveFileType(mimeType: String, fileName: String): Int {
            val m = mimeType.lowercase().trim()
            return when {
                m.startsWith("image/") -> 1
                m.startsWith("video/") -> 2
                m.startsWith("audio/") -> 4
                m == "application/json" -> 5
                m == "application/vnd.google-apps.spreadsheet" || m == "application/vnd.google-apps.ritz" -> 6
                m == "application/vnd.ms-excel" || m == "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> 7
                m == "application/vnd.google-apps.document" || m == "application/vnd.google-apps.kix" -> 8
                m == "application/gzip" || m == "application/zip" || m == "application/x-zip-compressed" -> 9
                m == "application/msword" || m == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> 10
                m == "application/pdf" -> 11
                m == "application/vnd.ms-powerpoint" || m == "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> 12
                m == "application/vnd.google-apps.presentation" || m == "application/vnd.google-apps.punch" -> 13
                m == "application/vnd.oasis.opendocument.text" -> 14
                m == "application/hwp" || m == "application/hwp+zip" -> 15
                m == "application/vnd.google-apps.folder" -> 17
                m.startsWith("text/") -> 3
                else -> {
                    val ext = fileName.substringAfterLast('.', "").lowercase()
                    when (ext) {
                        "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "bmp" -> 1
                        "mp4", "mov", "webm", "mkv", "avi" -> 2
                        "mp3", "wav", "m4a", "ogg", "aac", "flac" -> 4
                        "json" -> 5
                        "xls", "xlsx" -> 7
                        "zip", "gz" -> 9
                        "doc", "docx" -> 10
                        "pdf" -> 11
                        "ppt", "pptx" -> 12
                        "odt" -> 14
                        else -> 3
                    }
                }
            }
        }
    }
}

object OkClientProvider {
    private var instance: OkHttpClient? = null

    fun get(): OkHttpClient {
        return instance ?: synchronized(this) {
            instance ?: OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(90, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .addInterceptor { chain ->
                    val req = chain.request()
                    val t0 = System.currentTimeMillis()
                    val url = req.url
                    val rpc = url.queryParameter("rpcids")
                    val shortPath = url.encodedPath.substringAfterLast('/').ifBlank { url.host }
                    val target = buildString {
                        append(req.method).append(' ').append(shortPath)
                        if (!rpc.isNullOrBlank()) append("?rpcids=").append(rpc)
                        else if (url.host.contains("push.clients6")) {
                            val cmd = req.header("X-Goog-Upload-Command")
                            if (!cmd.isNullOrBlank()) append(" [").append(cmd).append(']')
                        }
                    }
                    try {
                        val resp = chain.proceed(req)
                        val ttfb = System.currentTimeMillis() - t0
                        val len = resp.header("Content-Length")?.toIntOrNull()
                        NetworkDebugLog.log(
                            event = "HTTP",
                            target = target,
                            ttfbMs = ttfb,
                            code = resp.code,
                            bytes = len,
                            isError = !resp.isSuccessful || ttfb > 8000L
                        )
                        resp
                    } catch (e: Exception) {
                        val dt = System.currentTimeMillis() - t0
                        NetworkDebugLog.log(
                            event = "ERR",
                            target = target,
                            durationMs = dt,
                            note = "${e.javaClass.simpleName}: ${e.message}",
                            isError = true
                        )
                        throw e
                    }
                }
                .build().also { instance = it }
        }
    }
}
