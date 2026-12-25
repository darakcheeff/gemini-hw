package com.gemini.hw.core.network

import android.util.Base64
import android.util.Log
import com.gemini.hw.core.model.Attachment
import com.gemini.hw.core.model.ChatMessage
import com.gemini.hw.core.model.MessageRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Native Kotlin WebChannel (`VER=8`) client for `geminiweb-pa.clients6.google.com/v1/processSession`.
 * Mirrors Brave/Chrome's real-time bidirectional protobuf chat stream (immediate HTTP 200,
 * live thoughts & token-by-token streaming).
 */
class GeminiWebChannelClient(
    private val geminiClient: GeminiWebClient
) {
    companion object {
        private const val TAG = "GeminiWebChannel"
        private const val BASE_URL = "https://geminiweb-pa.clients6.google.com/v1/processSession"
        // Public gemini.google.com frontend API key for geminiweb-pa.googleapis.com
        private const val WEBCHANNEL_API_KEY = "AIzaSyAPW83vB9zFQqfpMup_cMJdELqDQkWvTho"
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        private val B64_FRAME_REGEX = Regex("""\[(\d+),\["([A-Za-z0-9+/=]{12,})"\]\]""")
        private val CONVO_ID_REGEX = Regex("""c_[0-9a-f]{12,24}""")
        private val RESP_ID_REGEX = Regex("""r_[0-9a-f]{12,24}""")
        private val CHOICE_ID_REGEX = Regex("""rc_[0-9a-f]{12,24}""")
    }

    private val streamClient: OkHttpClient = geminiClient.getHttpClient().newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val ridCounter = AtomicInteger(Random.nextInt(10000, 70000))

    /**
     * Streams a chat turn over `processSession` WebChannel.
     * Emits progressive [ChatMessage] updates as soon as Google sends frames.
     * Throws an exception if the WebChannel session cannot deliver a valid response,
     * allowing the caller to seamlessly fall back to `StreamGenerate`.
     */
    fun sendMessageStream(
        conversationId: String?,
        prompt: String,
        modelId: String,
        attachments: List<Attachment> = emptyList(),
        thinkingLevel: String = "Авто"
    ): Flow<ChatMessage> = channelFlow {
        val auth = geminiClient.getS3SpeechAuth()
            ?: throw IllegalStateException("No SAPISIDHASH auth available for WebChannel")
        val (cookie, authHeader, _) = auth
        val accountIndex = geminiClient.getActiveAccountIndex()
        val messageId = "m_" + System.currentTimeMillis()
        val sessionUuid = UUID.randomUUID().toString().uppercase()

        val resolvedModelHex = modelId.trim().takeIf {
            it.length == 16 && it.all { c -> c.isDigit() || c in 'a'..'f' || c in 'A'..'F' }
        } ?: "56fdd199312815e2"

        // 1. Handshake: POST count=0
        val hsUrl = "$BASE_URL?VER=8&authuser=$accountIndex&RID=${ridCounter.incrementAndGet()}&CVER=22&X-HTTP-Session-Id=gsessionid&zx=${randomZx()}&t=1"
        val hsReq = baseRequest(hsUrl, cookie, authHeader)
            .post("count=0".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()

        var gsessionid = ""
        var sid = ""
        streamClient.newCall(hsReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("WebChannel handshake HTTP ${resp.code}")
            }
            gsessionid = resp.header("X-HTTP-Session-Id").orEmpty()
            val body = resp.body?.string().orEmpty()
            sid = extractSid(body) ?: throw IllegalStateException("WebChannel SID missing: ${body.take(120)}")
            Log.d(TAG, "processSession handshake OK sid=${sid.take(8)}... authuser=$accountIndex")
        }

        val currentConvoId = java.util.concurrent.atomic.AtomicReference(conversationId.orEmpty())
        val receivedAnyText = java.util.concurrent.atomic.AtomicBoolean(false)
        val bestText = java.util.concurrent.atomic.AtomicReference("")
        val bestThoughts = java.util.concurrent.atomic.AtomicReference("")
        val readerDone = Channel<Throwable?>(1)

        // 2. Open GET RPC reader stream
        val readerJob = launch(Dispatchers.IO) {
            val rpcUrl = "$BASE_URL?VER=8&authuser=$accountIndex&gsessionid=${enc(gsessionid)}&SID=${enc(sid)}&RID=rpc&AID=0&CI=0&TYPE=xmlhttp&zx=${randomZx()}&t=1"
            val rpcReq = baseRequest(rpcUrl, cookie, authHeader).get().build()
            val call = streamClient.newCall(rpcReq)
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.w(TAG, "processSession GET RPC HTTP ${resp.code}")
                        readerDone.trySend(IllegalStateException("WebChannel GET HTTP ${resp.code}"))
                        return@use
                    }
                    Log.d(TAG, "processSession GET RPC connected HTTP ${resp.code}")
                    val source = resp.body?.source() ?: run {
                        readerDone.trySend(null)
                        return@use
                    }
                    var frameIdx = 0
                    while (isActive && !source.exhausted()) {
                        val headerLine = source.readUtf8Line()?.trim() ?: break
                        if (headerLine.isEmpty()) continue
                        val frameLen = headerLine.toIntOrNull()
                        val payloadLine = if (frameLen != null && frameLen in 1..10_000_000) {
                            source.readUtf8(frameLen.toLong())
                        } else {
                            headerLine
                        }
                        if (frameIdx < 10) {
                            Log.d(TAG, "RPC frame[$frameIdx] (len=${payloadLine.length}): ${payloadLine.take(260)}")
                        }
                        frameIdx++
                        if (payloadLine.contains("PERMISSION_DENIED") || payloadLine.contains("UNAUTHENTICATED")) {
                            Log.w(TAG, "processSession auth/botguard rejected: ${payloadLine.take(200)}")
                            readerDone.trySend(IllegalStateException("WebChannel auth error: ${payloadLine.take(120)}"))
                            return@use
                        }
                        val matches = B64_FRAME_REGEX.findAll(payloadLine)
                        for (m in matches) {
                            val b64 = m.groupValues[2]
                            val raw = try {
                                Base64.decode(b64, Base64.DEFAULT)
                            } catch (_: Exception) {
                                continue
                            }
                            if (raw.size < 4) continue
                            val parsed = parseServerFrame(raw, prompt)
                            if (parsed.convoId != null && currentConvoId.get().isBlank()) {
                                currentConvoId.set(parsed.convoId)
                            }
                            if (parsed.responseId != null && currentConvoId.get().startsWith("c_")) {
                                geminiClient.conversationContextMap[currentConvoId.get()] =
                                    Pair(parsed.responseId, parsed.choiceId)
                            }
                            if (!parsed.thoughts.isNullOrBlank() && parsed.thoughts.length >= bestThoughts.get().length) {
                                bestThoughts.set(parsed.thoughts)
                            }
                            if (!parsed.text.isNullOrBlank() && parsed.text.length >= bestText.get().length) {
                                bestText.set(parsed.text)
                                receivedAnyText.set(true)
                                Log.d(TAG, "processSession stream text len=${parsed.text.length} thoughts=${bestThoughts.get().length}")
                                trySend(
                                    ChatMessage(
                                        id = messageId,
                                        conversationId = currentConvoId.get(),
                                        role = MessageRole.MODEL,
                                        text = parsed.text,
                                        thoughts = bestThoughts.get().ifBlank { null },
                                        responseId = parsed.responseId,
                                        choiceId = parsed.choiceId
                                    )
                                )
                            } else if (!parsed.thoughts.isNullOrBlank() && !receivedAnyText.get()) {
                                Log.d(TAG, "processSession live thoughts len=${bestThoughts.get().length}")
                                trySend(
                                    ChatMessage(
                                        id = messageId,
                                        conversationId = currentConvoId.get(),
                                        role = MessageRole.MODEL,
                                        text = "",
                                        thoughts = bestThoughts.get()
                                    )
                                )
                            }
                        }
                    }
                    readerDone.trySend(null)
                }
            } catch (e: CancellationException) {
                call.cancel()
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "processSession reader error: ${e.message}")
                readerDone.trySend(e)
            }
        }

        // 3. Send REQ 0 (session init)
        try {
            // 3. Send REQ 0 (session init)
            val initBytes = buildInitRequest(
                modelHex = resolvedModelHex,
                lang = "ru",
                uuid = sessionUuid,
                conversationId = conversationId,
                attachments = attachments,
                accountIndex = accountIndex
            )
            val initB64 = Base64.encodeToString(initBytes, Base64.NO_WRAP)
            val req0Url = "$BASE_URL?VER=8&authuser=$accountIndex&gsessionid=${enc(gsessionid)}&SID=${enc(sid)}&RID=${ridCounter.incrementAndGet()}&AID=0&zx=${randomZx()}&t=1"
            val req0Body = "count=1&ofs=0&req0___data__=${enc(initB64)}"
            val resp0 = streamClient.newCall(
                baseRequest(req0Url, cookie, authHeader)
                    .post(req0Body.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    .build()
            ).execute()
            val resp0Code = resp0.code
            val resp0Ok = resp0.isSuccessful
            val resp0Body = try { resp0.body?.string().orEmpty() } finally { resp0.close() }
            Log.d(TAG, "processSession REQ 0 HTTP $resp0Code: ${resp0Body.take(160)}")
            if (!resp0Ok) {
                readerJob.cancel()
                throw IllegalStateException("WebChannel REQ 0 HTTP $resp0Code")
            }

            // 4. Send REQ 1 (user prompt + attachments)
            val turnBytes = buildTurnRequest(
                prompt = prompt,
                attachments = attachments,
                accountIndex = accountIndex
            )
            val turnB64 = Base64.encodeToString(turnBytes, Base64.NO_WRAP)
            val req1Url = "$BASE_URL?VER=8&authuser=$accountIndex&gsessionid=${enc(gsessionid)}&SID=${enc(sid)}&RID=${ridCounter.incrementAndGet()}&AID=2&zx=${randomZx()}&t=1"
            val req1Body = "count=1&ofs=1&req0___data__=${enc(turnB64)}"
            Log.d(TAG, "processSession sending REQ 1 bytes=${turnBytes.size} b64len=${turnB64.length}")
            val resp1 = streamClient.newCall(
                baseRequest(req1Url, cookie, authHeader)
                    .post(req1Body.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    .build()
            ).execute()
            val resp1Code = resp1.code
            val resp1Ok = resp1.isSuccessful
            val resp1Body = try { resp1.body?.string().orEmpty() } finally { resp1.close() }
            Log.d(TAG, "processSession REQ 1 HTTP $resp1Code: ${resp1Body.take(160)}")
            if (!resp1Ok) {
                readerJob.cancel()
                throw IllegalStateException("WebChannel REQ 1 HTTP $resp1Code")
            }

            // Wait for reader to finish streaming
            val err = readerDone.receive()
            readerJob.cancel()
            if (!receivedAnyText.get()) {
                throw err ?: IllegalStateException("WebChannel returned no text frames")
            }
            } catch (e: CancellationException) {
                readerJob.cancel()
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "processSession send error: ${e.javaClass.name}: ${e.message}", e)
                readerJob.cancel()
                throw e
            }
    }.flowOn(Dispatchers.IO)

    private fun buildInitRequest(
        modelHex: String,
        lang: String,
        uuid: String,
        conversationId: String?,
        attachments: List<Attachment>,
        accountIndex: Int
    ): ByteArray {
        val header = ProtoWriter().apply {
            writeVarint(1, 1)
            writeString(2, modelHex)
            writeString(3, lang)
            writeString(4, uuid)
            writeMessage(5) {
                writeVarint(1, 1)
                writeVarint(5, 1)
            }
        }.toByteArray()

        val innerPayload = ProtoWriter().apply {
            // Optional attachment preview metadata
            val firstAtt = attachments.firstOrNull()
            if (firstAtt != null) {
                writeMessage(1) {
                    writeBytes(1, ByteArray(0))
                    writeVarint(2, 0)
                    writeMessage(4) { writeAttachmentProto(this, firstAtt, accountIndex) }
                    writeVarint(7, 0)
                }
            }
            writeMessage(2) { writeString(1, lang) }
            writeMessage(7) { writeVarint(1, 1) }
            writeVarint(8, 1)
            writeVarint(11, 1)
            writeVarint(12, 0)
            writeMessage(18) { writeMessage(1) { writeVarint(1, 4) } }
            writeVarint(19, 0)
            writeMessage(23) {
                writeMessage(8) {
                    writeVarint(1, 1)
                    writeVarint(5, 1)
                }
            }
            writeVarint(28, 1)
            writeMessage(42) { writeVarint(1, 1) }
            writeVarint(50, 0)
            writeVarint(54, 0)
            writeString(60, uuid)
            writeBytes(62, ByteArray(0))
            writeVarint(68, 0)
            writeVarint(69, 2)
            if (!conversationId.isNullOrBlank() && conversationId.startsWith("c_")) {
                writeMessage(72) {
                    writeString(1, conversationId)
                }
            }
            writeVarint(80, 1)
            writeVarint(81, 1)
            writeVarint(92, 1)
            writeVarint(97, 0)
            writeVarint(99, 1)
        }.toByteArray()

        return ProtoWriter().apply {
            writeMessage(1) {
                writeBytes(1, header)
                writeVarint(2, 0)
                writeMessage(8) {
                    writeMessage(5) {
                        writeBytes(1, innerPayload)
                        writeVarint(4, 1)
                    }
                }
            }
        }.toByteArray()
    }

    private fun buildTurnRequest(
        prompt: String,
        attachments: List<Attachment>,
        accountIndex: Int
    ): ByteArray {
        return ProtoWriter().apply {
            writeMessage(2) {
                writeVarint(1, 1)
                writeMessage(9) {
                    writeString(1, prompt)
                    if (attachments.isNotEmpty()) {
                        writeMessage(3) {
                            attachments.forEach { att ->
                                writeMessage(3) {
                                    writeAttachmentProto(this, att, accountIndex)
                                }
                            }
                        }
                    }
                }
            }
        }.toByteArray()
    }

    private fun writeAttachmentProto(w: ProtoWriter, att: Attachment, accountIndex: Int) {
        w.writeString(2, att.name)
        when {
            !att.driveId.isNullOrBlank() -> {
                val ft = GeminiWebClient.resolveFileType(att.mimeType, att.name)
                val imgUrl = if (ft == 1) {
                    "https://lh3.google.com/u/$accountIndex/d/${att.driveId}=s2048?auditContext=thumbnail"
                } else att.url.orEmpty()
                w.writeMessage(5) {
                    w.writeMessage(1) { w.writeString(1, att.driveId!!) }
                    w.writeVarint(2, ft.toLong())
                    if (imgUrl.isNotBlank()) w.writeString(3, imgUrl)
                    w.writeString(4, att.mimeType)
                }
            }
            !att.photosMediaKey.isNullOrBlank() -> {
                w.writeMessage(8) {
                    w.writeString(1, att.photosMediaKey!!)
                }
            }
            !att.url.isNullOrBlank() -> {
                val ft = GeminiWebClient.resolveFileType(att.mimeType, att.name)
                w.writeMessage(1) {
                    w.writeString(1, att.url!!)
                    w.writeVarint(2, ft.toLong())
                    w.writeString(4, att.mimeType)
                }
            }
        }
        w.writeMessage(9) { w.writeVarint(1, 0) }
    }

    private data class ParsedServerFrame(
        val text: String? = null,
        val thoughts: String? = null,
        val convoId: String? = null,
        val responseId: String? = null,
        val choiceId: String? = null
    )

    private fun parseServerFrame(raw: ByteArray, userPrompt: String): ParsedServerFrame {
        val strings = mutableListOf<String>()
        extractUtf8Strings(raw, strings, 0)

        var convoId: String? = null
        var responseId: String? = null
        var choiceId: String? = null
        var bestText: String? = null
        var bestThoughts: String? = null

        val cleanPrompt = userPrompt.trim()
        for (s in strings) {
            val trimmed = s.trim()
            if (trimmed.isEmpty()) continue
            if (convoId == null) CONVO_ID_REGEX.find(trimmed)?.let { convoId = it.value }
            if (responseId == null) RESP_ID_REGEX.find(trimmed)?.let { responseId = it.value }
            if (choiceId == null) CHOICE_ID_REGEX.find(trimmed)?.let { choiceId = it.value }

            // Filter out IDs, URLs, hex hashes, and echoed user prompt
            if (trimmed == cleanPrompt) continue
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) continue
            if (trimmed.startsWith("c_") || trimmed.startsWith("r_") || trimmed.startsWith("rc_")) continue
            if (trimmed.matches(Regex("""^[0-9a-fA-F\-]{16,}$"""))) continue
            if (trimmed.length < 4) continue

            // Heuristic: strings starting with typical thought markers or inside proto thought slots
            if (trimmed.startsWith("**Thinking") || trimmed.startsWith("**Рассужд")) {
                if (bestThoughts == null || trimmed.length > bestThoughts.length) bestThoughts = trimmed
            } else if (trimmed.contains(' ') || trimmed.any { it in '\u0400'..'\u04FF' || it in '\u4E00'..'\u9FFF' }) {
                if (bestText == null || trimmed.length > bestText.length) bestText = trimmed
            }
        }
        return ParsedServerFrame(bestText, bestThoughts, convoId, responseId, choiceId)
    }

    private fun extractUtf8Strings(data: ByteArray, out: MutableList<String>, depth: Int) {
        if (depth > 8) return
        var pos = 0
        while (pos < data.size) {
            val tagPair = readVarint(data, pos) ?: break
            val tag = tagPair.first
            pos = tagPair.second
            val wt = (tag and 7L).toInt()
            when (wt) {
                0 -> {
                    val v = readVarint(data, pos) ?: break
                    pos = v.second
                }
                1 -> pos += 8
                5 -> pos += 4
                2 -> {
                    val lenPair = readVarint(data, pos) ?: break
                    val len = lenPair.first.toInt()
                    pos = lenPair.second
                    if (len < 0 || pos + len > data.size) break
                    val chunk = data.copyOfRange(pos, pos + len)
                    pos += len
                    if (len > 2 && looksLikeUtf8Text(chunk)) {
                        out.add(String(chunk, Charsets.UTF_8))
                    } else if (len >= 2) {
                        extractUtf8Strings(chunk, out, depth + 1)
                    }
                }
                else -> break
            }
        }
    }

    private fun looksLikeUtf8Text(bytes: ByteArray): Boolean {
        val str = try { String(bytes, Charsets.UTF_8) } catch (_: Exception) { return false }
        if (str.contains('\uFFFD')) return false
        var controlCount = 0
        for (c in str) {
            if (c < ' ' && c != '\n' && c != '\r' && c != '\t') controlCount++
        }
        return controlCount == 0
    }

    private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int>? {
        var result = 0L
        var shift = 0
        var pos = start
        while (pos < data.size && shift < 64) {
            val b = data[pos++].toLong() and 0xFFL
            result = result or ((b and 0x7FL) shl shift)
            if ((b and 0x80L) == 0L) return Pair(result, pos)
            shift += 7
        }
        return null
    }

    private fun baseRequest(url: String, cookie: String, authHeader: String): Request.Builder {
        return Request.Builder()
            .url(url)
            .addHeader("User-Agent", USER_AGENT)
            .addHeader("Origin", "https://gemini.google.com")
            .addHeader("Referer", "https://gemini.google.com/")
            .addHeader("Cookie", cookie)
            .addHeader("Authorization", authHeader)
            .addHeader("X-Goog-Api-Key", WEBCHANNEL_API_KEY)
            .addHeader("X-Goog-AuthUser", geminiClient.getActiveAccountIndex().toString())
            .addHeader("X-Goog-Encode-Response-If-Executable", "base64")
            .addHeader("X-WebChannel-Content-Type", "application/x-protobuf")
            .addHeader("X-Same-Domain", "1")
    }

    private fun extractSid(body: String): String? {
        return try {
            for (line in body.split("\n")) {
                val idx = line.indexOf("[")
                if (idx >= 0) {
                    val arr = JSONArray(line.substring(idx))
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONArray(i) ?: continue
                        val inner = item.optJSONArray(1) ?: continue
                        if (inner.optString(0) == "c") {
                            return inner.optString(1).takeIf { it.isNotBlank() }
                        }
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun randomZx(): String {
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        return (1..12).map { chars.random() }.joinToString("")
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    private class ProtoWriter {
        private val out = ByteArrayOutputStream()

        fun writeVarint(fieldNumber: Int, value: Long) {
            writeRawVarint(((fieldNumber shl 3) or 0).toLong())
            writeRawVarint(value)
        }

        fun writeString(fieldNumber: Int, value: String) {
            writeBytes(fieldNumber, value.toByteArray(Charsets.UTF_8))
        }

        fun writeBytes(fieldNumber: Int, bytes: ByteArray) {
            writeRawVarint(((fieldNumber shl 3) or 2).toLong())
            writeRawVarint(bytes.size.toLong())
            out.write(bytes)
        }

        fun writeMessage(fieldNumber: Int, block: ProtoWriter.() -> Unit) {
            val child = ProtoWriter()
            child.block()
            writeBytes(fieldNumber, child.toByteArray())
        }

        private fun writeRawVarint(v: Long) {
            var value = v
            while ((value and -0x80L) != 0L) {
                out.write(((value and 0x7FL) or 0x80L).toInt())
                value = value ushr 7
            }
            out.write((value and 0x7FL).toInt())
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }
}
