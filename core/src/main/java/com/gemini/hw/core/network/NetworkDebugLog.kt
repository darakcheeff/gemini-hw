package com.gemini.hw.core.network

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedDeque

/**
 * Lightweight ring-buffer logger for network timings, TTFB, HTTP codes, retries, and timeouts.
 * Keeps the last [MAX_ENTRIES] entries in memory and mirrors them to logcat under `GeminiPerf`.
 */
object NetworkDebugLog {
    private const val TAG = "GeminiPerf"
    private const val MAX_ENTRIES = 200
    private val entries = ConcurrentLinkedDeque<String>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun log(
        event: String,
        target: String,
        durationMs: Long? = null,
        ttfbMs: Long? = null,
        code: Int? = null,
        bytes: Int? = null,
        note: String? = null,
        isError: Boolean = false
    ) {
        val ts = synchronized(timeFmt) { timeFmt.format(Date()) }
        val parts = buildList {
            add("[$ts]")
            add(event)
            add(target)
            if (code != null) add("HTTP=$code")
            if (ttfbMs != null) add("ttfb=${ttfbMs}ms")
            if (durationMs != null) add("total=${durationMs}ms")
            if (bytes != null) add("bytes=$bytes")
            if (!note.isNullOrBlank()) add(note)
        }
        val line = parts.joinToString(" | ")
        entries.addLast(line)
        while (entries.size > MAX_ENTRIES) {
            entries.pollFirst()
        }
        if (isError) Log.w(TAG, line) else Log.d(TAG, line)
    }

    fun getAll(): List<String> = entries.toList().reversed()

    fun getFormattedText(): String = getAll().joinToString("\n")

    fun clear() {
        entries.clear()
    }
}
