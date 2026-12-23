package com.gemini.hw.nativeapp.audio

import android.util.Base64
import android.util.Log
import com.gemini.hw.core.network.GeminiWebClient
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Native Kotlin implementation of Google's S3 Speech WebChannel streaming recognizer
 * (`speechs3proto2-pa.clients6.google.com/s3web/prod/streaming/channel`), identical to
 * `gemini.google.com` in Brave/Chrome — streaming raw 16 kHz LINEAR16 PCM directly without GMS.
 */
class GoogleS3StreamingSttClient(
    private val geminiClient: GeminiWebClient
) {
    companion object {
        private const val TAG = "GoogleS3StreamingStt"
        private const val BASE_URL = "https://speechs3proto2-pa.clients6.google.com/s3web/prod/streaming/channel"
        private val S3_FRAME_REGEX = Regex("""\[(\d+),\["([A-Za-z0-9+/=]{8,})"\]\]""")
    }

    private val streamClient: OkHttpClient = geminiClient.getHttpClient().newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    private val isRunning = AtomicBoolean(false)
    private val isEndSent = AtomicBoolean(false)
    private val ridCounter = AtomicInteger(Random.nextInt(10000, 80000))
    private val ofsCounter = AtomicInteger(0)
    private val lastAid = AtomicInteger(0)

    private var sessionJob: Job? = null
    private var readerCall: okhttp3.Call? = null
    private var audioQueue: Channel<ByteArray>? = null
    private var lastRecognizedText: String = ""

    private class S3SessionExpiredException : Exception("S3 SID expired (HTTP 400)")

    fun startSession(
        language: String = "ru",
        onPartialResult: (String) -> Unit,
        onFinalResult: (String) -> Unit,
        onEndOfSpeech: () -> Unit = {},
        onError: (String) -> Unit
    ): Boolean {
        stopSession(sendEnd = false)
        val auth = geminiClient.getS3SpeechAuth()
        if (auth == null) {
            onError("Нет активной сессии Google для потокового S3")
            return false
        }
        val (cookie, authHeader, apiKey) = auth
        isRunning.set(true)
        isEndSent.set(false)
        ofsCounter.set(0)
        lastRecognizedText = ""

        val queue = Channel<ByteArray>(capacity = 64)
        audioQueue = queue

        sessionJob = CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            var finalDelivered = false

            // Loop allows seamless auto-reconnect if Google closes an idle S3 SID (HTTP 400) before user speaks
            while (isRunning.get() && !finalDelivered) {
                var gsessionid = ""
                var sid = ""
                isEndSent.set(false)
                ofsCounter.set(0)
                lastAid.set(0)

                try {
                    // 1. Handshake POST count=0
                    val hsUrl = "$BASE_URL?VER=8&RID=${ridCounter.incrementAndGet()}&CVER=22&X-HTTP-Session-Id=gsessionid&zx=${randomZx()}&t=1"
                    val hsReq = buildBaseRequest(hsUrl, cookie, authHeader, apiKey)
                        .post("count=0".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                        .build()

                    streamClient.newCall(hsReq).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            throw Exception("S3 handshake HTTP ${resp.code}")
                        }
                        gsessionid = resp.header("X-HTTP-Session-Id").orEmpty()
                        val body = resp.body?.string().orEmpty()
                        sid = extractSid(body) ?: throw Exception("S3 SID not found")
                        Log.d(TAG, "S3 handshake OK, sid=${sid.take(8)}...")
                    }

                    // 2. Start GET RPC reader coroutine
                    val readerJob = launch(Dispatchers.IO) {
                        val rpcUrl = "$BASE_URL?gsessionid=${enc(gsessionid)}&VER=8&RID=rpc&SID=${enc(sid)}&AID=0&CI=0&TYPE=xmlhttp&zx=${randomZx()}&t=1"
                        val rpcReq = buildBaseRequest(rpcUrl, cookie, authHeader, apiKey).get().build()
                        val call = streamClient.newCall(rpcReq)
                        readerCall = call
                        try {
                            call.execute().use { resp ->
                                if (!resp.isSuccessful) {
                                    if (isRunning.get()) onError("S3 stream HTTP ${resp.code}")
                                    return@use
                                }
                                val source = resp.body?.source() ?: return@use
                                while (isActive && !source.exhausted()) {
                                    val line = source.readUtf8Line() ?: break
                                    if (line.contains("ACCESS_DENIED") || line.contains("PERMISSION_DENIED")) {
                                        if (isRunning.get()) onError("S3 доступ запрещён (403)")
                                        break
                                    }
                                    for (match in S3_FRAME_REGEX.findAll(line)) {
                                        match.groupValues[1].toIntOrNull()?.let { lastAid.set(it) }
                                        val b64 = match.groupValues[2]
                                        val raw = try { Base64.decode(b64, Base64.DEFAULT) } catch (_: Exception) { continue }
                                        val parsed = parseS3Response(raw)
                                        if (parsed.transcript.isNotBlank()) {
                                            lastRecognizedText = parsed.transcript
                                            if (parsed.isFinal && !finalDelivered) {
                                                Log.d(TAG, "S3 FINAL: ${parsed.transcript}")
                                                finalDelivered = true
                                                withContext(Dispatchers.Main) { onFinalResult(parsed.transcript) }
                                            } else if (!finalDelivered) {
                                                Log.d(TAG, "S3 PARTIAL: ${parsed.transcript}")
                                                withContext(Dispatchers.Main) { onPartialResult(parsed.transcript) }
                                            }
                                        }
                                        if (parsed.isEndOfSpeech) {
                                            Log.d(TAG, "S3 END_OF_SPEECH received")
                                            withContext(Dispatchers.Main) { onEndOfSpeech() }
                                            sendEndMarker(gsessionid, sid, cookie, authHeader, apiKey)
                                        }
                                        if (parsed.isDone) {
                                            if (!finalDelivered && lastRecognizedText.isNotBlank()) {
                                                finalDelivered = true
                                                withContext(Dispatchers.Main) { onFinalResult(lastRecognizedText) }
                                            }
                                            return@use
                                        }
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            if (isRunning.get() && !finalDelivered && e !is CancellationException) {
                                Log.w(TAG, "S3 reader ended: ${e.message}")
                            }
                        }
                    }

                    // 3. Send Init protobuf (LINEAR16 16 kHz mono)
                    val initPb = buildInitRequest(language)
                    sendPostBatch(gsessionid, sid, cookie, authHeader, apiKey, listOf(initPb))

                    // 4. Stream queued PCM chunks (batch ~200ms for low overhead)
                    val batchBuf = ByteArrayOutputStream(9600)
                    for (chunk in queue) {
                        if (!isRunning.get() || finalDelivered) break
                        batchBuf.write(chunk)
                        if (batchBuf.size() >= 6400) {
                            val audioPb = buildAudioChunkRequest(batchBuf.toByteArray())
                            batchBuf.reset()
                            sendPostBatch(gsessionid, sid, cookie, authHeader, apiKey, listOf(audioPb))
                        }
                    }
                    if (!finalDelivered && batchBuf.size() > 0) {
                        val audioPb = buildAudioChunkRequest(batchBuf.toByteArray())
                        sendPostBatch(gsessionid, sid, cookie, authHeader, apiKey, listOf(audioPb))
                    }

                    // 5. Send end-of-data marker & wait briefly for final response
                    if (!finalDelivered) {
                        sendEndMarker(gsessionid, sid, cookie, authHeader, apiKey)
                        withTimeoutOrNull(4000L) { readerJob.join() }
                    }
                    readerJob.cancel()

                    if (!finalDelivered) {
                        if (lastRecognizedText.isNotBlank()) {
                            finalDelivered = true
                            withContext(Dispatchers.Main) { onFinalResult(lastRecognizedText) }
                        } else if (isRunning.get()) {
                            withContext(Dispatchers.Main) { onError("Речь не распознана") }
                        }
                    }
                    break
                } catch (e: S3SessionExpiredException) {
                    readerCall?.cancel()
                    readerCall = null
                    if (lastRecognizedText.isNotBlank() && !finalDelivered) {
                        finalDelivered = true
                        withContext(Dispatchers.Main) { onFinalResult(lastRecognizedText) }
                        break
                    } else if (isRunning.get()) {
                        Log.i(TAG, "S3 idle SID expired before speech; reconnecting cleanly...")
                        delay(150)
                        continue
                    } else {
                        break
                    }
                } catch (e: Exception) {
                    if (e !is CancellationException && isRunning.get()) {
                        Log.e(TAG, "S3 session error: ${e.message}", e)
                        withContext(Dispatchers.Main) { onError("S3: ${e.message ?: "ошибка соединения"}") }
                    }
                    break
                } finally {
                    readerCall?.cancel()
                    readerCall = null
                }
            }
            isRunning.set(false)
        }
        return true
    }

    fun sendPcmChunk(pcm16kMono: ByteArray) {
        if (!isRunning.get() || isEndSent.get()) return
        audioQueue?.trySend(pcm16kMono)
    }

    fun finishAudioInput() {
        audioQueue?.close()
    }

    fun stopSession(sendEnd: Boolean = false) {
        if (sendEnd) {
            audioQueue?.close()
            return
        }
        isRunning.set(false)
        audioQueue?.close()
        audioQueue = null
        readerCall?.cancel()
        readerCall = null
        sessionJob?.cancel()
        sessionJob = null
    }

    private fun sendEndMarker(
        gsessionid: String,
        sid: String,
        cookie: String,
        authHeader: String,
        apiKey: String
    ) {
        if (!isEndSent.compareAndSet(false, true)) return
        try {
            val endPb = pbFieldVarint(3, 1L)
            sendPostBatch(gsessionid, sid, cookie, authHeader, apiKey, listOf(endPb))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to send S3 end marker: ${e.message}")
        }
    }

    private fun sendPostBatch(
        gsessionid: String,
        sid: String,
        cookie: String,
        authHeader: String,
        apiKey: String,
        payloads: List<ByteArray>
    ) {
        val ofs = ofsCounter.getAndAdd(payloads.size)
        val url = "$BASE_URL?VER=8&gsessionid=${enc(gsessionid)}&SID=${enc(sid)}&RID=${ridCounter.incrementAndGet()}&AID=${lastAid.get()}&zx=${randomZx()}&t=1"
        val sb = StringBuilder("count=${payloads.size}&ofs=$ofs")
        payloads.forEachIndexed { idx, bytes ->
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            sb.append("&req").append(idx).append("___data__=").append(enc(b64))
        }
        val req = buildBaseRequest(url, cookie, authHeader, apiKey)
            .post(sb.toString().toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()
        streamClient.newCall(req).execute().use { resp ->
            if (resp.code == 400) {
                throw S3SessionExpiredException()
            }
            if (!resp.isSuccessful) {
                throw Exception("S3 POST HTTP ${resp.code}")
            }
            resp.body?.string()
        }
    }

    private fun buildBaseRequest(
        url: String,
        cookie: String,
        authHeader: String,
        apiKey: String
    ): Request.Builder {
        return Request.Builder()
            .url(url)
            .addHeader("Origin", "https://gemini.google.com")
            .addHeader("Referer", "https://gemini.google.com/")
            .addHeader("User-Agent", GeminiWebClient.USER_AGENT)
            .addHeader("Cookie", cookie)
            .addHeader("Authorization", authHeader)
            .addHeader("X-Goog-Api-Key", apiKey)
            .addHeader("X-Goog-AuthUser", geminiClient.getActiveAccountIndex().toString())
            .addHeader("X-Goog-Encode-Response-If-Executable", "base64")
            .addHeader("X-WebChannel-Content-Type", "application/x-protobuf")
    }

    private fun extractSid(body: String): String? {
        val jsonLine = body.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("[") } ?: return null
        return try {
            val arr = JSONArray(jsonLine)
            arr.optJSONArray(0)?.optJSONArray(1)?.optString(1)?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildInitRequest(lang: String): ByteArray {
        val langBytes = lang.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(pbFieldBytes(1, "beyond-a2a-recognizer".toByteArray(Charsets.UTF_8)))
        out.write(pbFieldVarint(2, 0L))
        // S3UserInfo (293000): { f2: { f1: lang } }
        out.write(pbFieldBytes(293000, pbFieldBytes(2, pbFieldBytes(1, langBytes))))
        // S3AudioInfo (293100): sampleRate=16000f, encoding=0 (LINEAR16), channels=1
        val audioInfo = ByteArrayOutputStream().apply {
            write(pbFieldFloat(2, 16000f))
            write(pbFieldVarint(3, 0L))
            write(pbFieldVarint(4, 1L))
        }.toByteArray()
        out.write(pbFieldBytes(293100, audioInfo))
        // S3ClientInfo (294000)
        val clientInfo = ByteArrayOutputStream().apply {
            write(pbFieldBytes(2, "bard-mobile-web-frontend".toByteArray(Charsets.UTF_8)))
            write(pbFieldBytes(8, "Web".toByteArray(Charsets.UTF_8)))
        }.toByteArray()
        out.write(pbFieldBytes(294000, clientInfo))
        // S3RecognizerInfo (294500)
        val recogInfo = ByteArrayOutputStream().apply {
            write(pbFieldBytes(1, pbFieldBytes(10, langBytes)))
            write(pbFieldVarint(5, 1L))
            write(pbFieldVarint(40, 1L))
            write(pbFieldVarint(41, 1L))
            write(pbFieldVarint(52, 1L))
        }.toByteArray()
        out.write(pbFieldBytes(294500, recogInfo))
        return out.toByteArray()
    }

    private fun buildAudioChunkRequest(pcm: ByteArray): ByteArray {
        return pbFieldBytes(293101, pbFieldBytes(1, pcm))
    }

    private data class ParsedS3Event(
        val transcript: String = "",
        val isFinal: Boolean = false,
        val isEndOfSpeech: Boolean = false,
        val isDone: Boolean = false
    )

    private fun parseS3Response(data: ByteArray): ParsedS3Event {
        var transcript = ""
        var isFinal = false
        var isEndOfSpeech = false
        var isDone = false

        var i = 0
        while (i < data.size) {
            val (tag, nextI) = readVarint(data, i) ?: break
            i = nextI
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 7L).toInt()
            when (wt) {
                0 -> {
                    val (v, ni) = readVarint(data, i) ?: break
                    i = ni
                    if (fn == 1 && v == 1L) isDone = true
                }
                2 -> {
                    val (ln, ni) = readVarint(data, i) ?: break
                    i = ni
                    val len = ln.toInt()
                    if (len < 0 || i + len > data.size) break
                    val sub = data.copyOfRange(i, i + len)
                    i += len
                    if (fn == 1253625) { // RecognizerEvent
                        val ev = parseRecognizerEvent(sub)
                        if (ev.transcript.isNotBlank()) transcript = ev.transcript
                        if (ev.isFinal) isFinal = true
                        if (ev.isEndOfSpeech) isEndOfSpeech = true
                    }
                }
                5 -> i += 4
                1 -> i += 8
                else -> break
            }
        }
        return ParsedS3Event(transcript, isFinal, isEndOfSpeech, isDone)
    }

    private fun parseRecognizerEvent(data: ByteArray): ParsedS3Event {
        var transcript = ""
        var isFinal = false
        var isEndOfSpeech = false

        var i = 0
        while (i < data.size) {
            val (tag, nextI) = readVarint(data, i) ?: break
            i = nextI
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 7L).toInt()
            when (wt) {
                0 -> {
                    val (_, ni) = readVarint(data, i) ?: break
                    i = ni
                }
                2 -> {
                    val (ln, ni) = readVarint(data, i) ?: break
                    i = ni
                    val len = ln.toInt()
                    if (len < 0 || i + len > data.size) break
                    val sub = data.copyOfRange(i, i + len)
                    i += len
                    if (fn == 1) { // RecognitionEvent
                        val rec = parseRecognitionEvent(sub)
                        if (rec.first.isNotBlank()) transcript = rec.first
                        if (rec.second) isFinal = true
                    } else if (fn == 2) { // EndpointerEvent
                        val epType = readFirstVarintField(sub, targetField = 1)
                        // 1 = END_OF_SPEECH, 3 = END_OF_AUDIO / FINAL_END_OF_SPEECH
                        if (epType == 1L || epType == 3L) {
                            isEndOfSpeech = true
                        }
                    }
                }
                5 -> i += 4
                1 -> i += 8
                else -> break
            }
        }
        return ParsedS3Event(transcript, isFinal, isEndOfSpeech, false)
    }

    private fun parseRecognitionEvent(data: ByteArray): Pair<String, Boolean> {
        var isFinal = false
        val partialParts = mutableListOf<String>()
        var combinedTranscript = ""

        var i = 0
        while (i < data.size) {
            val (tag, nextI) = readVarint(data, i) ?: break
            i = nextI
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 7L).toInt()
            when (wt) {
                0 -> {
                    val (v, ni) = readVarint(data, i) ?: break
                    i = ni
                    if (fn == 1 && v == 1L) isFinal = true
                }
                2 -> {
                    val (ln, ni) = readVarint(data, i) ?: break
                    i = ni
                    val len = ln.toInt()
                    if (len < 0 || i + len > data.size) break
                    val sub = data.copyOfRange(i, i + len)
                    i += len
                    if (fn == 3 || fn == 5) { // CombinedResult: f3 (Hypothesis) -> f1 (transcript string)
                        val t = extractHypothesisText(sub)
                        if (t.isNotBlank()) combinedTranscript = t
                    } else if (fn == 2) { // PartialResult: repeated f2 (PartialPart) -> f1 (text)
                        val p = extractPartialResultText(sub)
                        if (p.isNotBlank()) partialParts.add(p)
                    }
                }
                5 -> i += 4
                1 -> i += 8
                else -> break
            }
        }
        val text = combinedTranscript.ifBlank { partialParts.joinToString("") }.trim()
        return text to isFinal
    }

    private fun extractHypothesisText(combinedResult: ByteArray): String {
        var i = 0
        while (i < combinedResult.size) {
            val (tag, nextI) = readVarint(combinedResult, i) ?: break
            i = nextI
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 7L).toInt()
            when (wt) {
                0 -> { val (_, ni) = readVarint(combinedResult, i) ?: break; i = ni }
                2 -> {
                    val (ln, ni) = readVarint(combinedResult, i) ?: break
                    i = ni
                    val len = ln.toInt()
                    if (len < 0 || i + len > combinedResult.size) break
                    val sub = combinedResult.copyOfRange(i, i + len)
                    i += len
                    if (fn == 3) {
                        val s = readFirstStringField(sub, targetField = 1)
                        if (!s.isNullOrBlank()) return s
                    }
                }
                5 -> i += 4
                1 -> i += 8
                else -> break
            }
        }
        return ""
    }

    private fun extractPartialResultText(partialResult: ByteArray): String {
        val sb = StringBuilder()
        var i = 0
        while (i < partialResult.size) {
            val (tag, nextI) = readVarint(partialResult, i) ?: break
            i = nextI
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 7L).toInt()
            when (wt) {
                0 -> { val (_, ni) = readVarint(partialResult, i) ?: break; i = ni }
                2 -> {
                    val (ln, ni) = readVarint(partialResult, i) ?: break
                    i = ni
                    val len = ln.toInt()
                    if (len < 0 || i + len > partialResult.size) break
                    val sub = partialResult.copyOfRange(i, i + len)
                    i += len
                    if (fn == 2) {
                        val partText = readFirstStringField(sub, targetField = 1)
                        if (!partText.isNullOrEmpty()) sb.append(partText)
                    }
                }
                5 -> i += 4
                1 -> i += 8
                else -> break
            }
        }
        return sb.toString()
    }

    private fun readFirstVarintField(data: ByteArray, targetField: Int): Long? {
        var i = 0
        while (i < data.size) {
            val (tag, nextI) = readVarint(data, i) ?: break
            i = nextI
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 7L).toInt()
            when (wt) {
                0 -> {
                    val (v, ni) = readVarint(data, i) ?: break
                    i = ni
                    if (fn == targetField) return v
                }
                2 -> {
                    val (ln, ni) = readVarint(data, i) ?: break
                    i = ni + ln.toInt()
                }
                5 -> i += 4
                1 -> i += 8
                else -> break
            }
        }
        return null
    }

    private fun readFirstStringField(data: ByteArray, targetField: Int): String? {
        var i = 0
        while (i < data.size) {
            val (tag, nextI) = readVarint(data, i) ?: break
            i = nextI
            val fn = (tag ushr 3).toInt()
            val wt = (tag and 7L).toInt()
            when (wt) {
                0 -> { val (_, ni) = readVarint(data, i) ?: break; i = ni }
                2 -> {
                    val (ln, ni) = readVarint(data, i) ?: break
                    i = ni
                    val len = ln.toInt()
                    if (len < 0 || i + len > data.size) break
                    if (fn == targetField) return String(data, i, len, Charsets.UTF_8)
                    i += len
                }
                5 -> i += 4
                1 -> i += 8
                else -> break
            }
        }
        return null
    }

    private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int>? {
        var result = 0L
        var shift = 0
        var i = start
        while (i < data.size && shift < 64) {
            val b = data[i++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result to i
            shift += 7
        }
        return null
    }

    private fun pbVarint(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var v = value
        while (true) {
            val b = (v and 0x7FL).toInt()
            v = v ushr 7
            if (v != 0L) out.write(b or 0x80)
            else {
                out.write(b)
                break
            }
        }
        return out.toByteArray()
    }

    private fun pbFieldVarint(fieldNum: Int, value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(pbVarint((fieldNum.toLong() shl 3) or 0L))
        out.write(pbVarint(value))
        return out.toByteArray()
    }

    private fun pbFieldBytes(fieldNum: Int, bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(pbVarint((fieldNum.toLong() shl 3) or 2L))
        out.write(pbVarint(bytes.size.toLong()))
        out.write(bytes)
        return out.toByteArray()
    }

    private fun pbFieldFloat(fieldNum: Int, value: Float): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(pbVarint((fieldNum.toLong() shl 3) or 5L))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(value).array())
        return out.toByteArray()
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun randomZx(): String {
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        return buildString(12) { repeat(12) { append(chars[Random.nextInt(chars.length)]) } }
    }
}
