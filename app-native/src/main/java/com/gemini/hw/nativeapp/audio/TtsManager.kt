package com.gemini.hw.nativeapp.audio

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class TtsManager(context: Context) : TextToSpeech.OnInitListener {
    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = TextToSpeech(appContext, this)
    private var isInitialized = false

    private val _speakingMessageId = MutableStateFlow<String?>(null)
    val speakingMessageId: StateFlow<String?> = _speakingMessageId.asStateFlow()

    private val _spokenText = MutableStateFlow("")
    val spokenText: StateFlow<String> = _spokenText.asStateFlow()

    private val _spokenRange = MutableStateFlow<IntRange?>(null)
    val spokenRange: StateFlow<IntRange?> = _spokenRange.asStateFlow()

    private var onDoneCallback: (() -> Unit)? = null

    // Streaming sentence-by-sentence TTS state
    private var streamSessionId: String? = null
    private var streamSpokenOffset: Int = 0
    private var streamChunkCounter: Int = 0
    private val streamPendingChunks = AtomicInteger(0)
    private val streamFinished = AtomicBoolean(false)
    private val chunkBaseOffsets = ConcurrentHashMap<String, Int>()
    private val streamTextBuffer = StringBuilder()

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isInitialized = true
            tts?.language = Locale("ru", "RU")
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                    if (start >= 0 && end > start) {
                        val base = utteranceId?.let { chunkBaseOffsets[it] } ?: 0
                        _spokenRange.value = (base + start) until (base + end)
                    }
                }
                override fun onDone(utteranceId: String?) {
                    handleUtteranceCompleted(utteranceId)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    handleUtteranceCompleted(utteranceId)
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    handleUtteranceCompleted(utteranceId)
                }
            })
        }
    }

    private fun handleUtteranceCompleted(utteranceId: String?) {
        if (utteranceId != null) {
            chunkBaseOffsets.remove(utteranceId)
        }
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
        if (!isInitialized || tts == null) {
            onDone?.invoke()
            return
        }
        if (_speakingMessageId.value == messageId) {
            stop()
            onDone?.invoke()
            return
        }
        stop()
        _speakingMessageId.value = messageId
        onDoneCallback = onDone

        val cleanText = cleanForSpeech(text)
        if (cleanText.isNotBlank()) {
            _spokenText.value = cleanText
            _spokenRange.value = null
            tts?.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, messageId)
        } else {
            _speakingMessageId.value = null
            _spokenText.value = ""
            _spokenRange.value = null
            onDone?.invoke()
            onDoneCallback = null
        }
    }

    /**
     * Starts a low-latency streaming TTS session for Gemini Live:
     * call [feedStreamingText] with cumulative response text as it streams in,
     * and [finishStreamingSession] once streaming completes.
     */
    fun startStreamingSession(sessionId: String, onAllDone: () -> Unit) {
        stop()
        if (!isInitialized || tts == null) {
            onAllDone()
            return
        }
        streamSessionId = sessionId
        streamSpokenOffset = 0
        streamChunkCounter = 0
        streamPendingChunks.set(0)
        streamFinished.set(false)
        chunkBaseOffsets.clear()
        streamTextBuffer.setLength(0)
        _speakingMessageId.value = sessionId
        _spokenText.value = ""
        _spokenRange.value = null
        onDoneCallback = onAllDone
    }

    fun feedStreamingText(fullRawText: String) {
        val sid = streamSessionId ?: return
        if (!isInitialized || tts == null) return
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
                enqueueStreamChunk(sid, sentence)
            }
        }
    }

    fun finishStreamingSession(finalRawText: String? = null) {
        val sid = streamSessionId ?: return
        if (!isInitialized || tts == null) {
            val cb = onDoneCallback
            stop()
            cb?.invoke()
            return
        }
        if (finalRawText != null) {
            val clean = cleanForSpeech(finalRawText)
            if (clean.length > streamSpokenOffset) {
                val tail = clean.substring(streamSpokenOffset).trim()
                streamSpokenOffset = clean.length
                if (tail.isNotBlank()) {
                    enqueueStreamChunk(sid, tail)
                }
            }
        }
        streamFinished.set(true)
        if (streamPendingChunks.get() <= 0) {
            val cb = onDoneCallback
            streamSessionId = null
            _speakingMessageId.value = null
            _spokenRange.value = null
            onDoneCallback = null
            cb?.invoke()
        }
    }

    private fun enqueueStreamChunk(sid: String, chunk: String) {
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

    fun stop() {
        streamSessionId = null
        streamFinished.set(false)
        streamPendingChunks.set(0)
        chunkBaseOffsets.clear()
        streamTextBuffer.setLength(0)
        tts?.stop()
        _speakingMessageId.value = null
        _spokenRange.value = null
        onDoneCallback = null
    }

    fun destroy() {
        stop()
        tts?.shutdown()
        tts = null
    }
}
