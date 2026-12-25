package com.gemini.hw.nativeapp.audio

import android.content.Context

enum class VoiceRecognitionMode(val prefValue: String, val title: String, val subtitle: String) {
    LOCAL_VAD_GEMINI(
        prefValue = "local_vad",
        title = "Локальный VAD (GoogleEndpointer)",
        subtitle = "Оффлайн нейросеть Google + адаптивный шумодав, распознавание через Gemini"
    ),
    GOOGLE_S3_STREAMING(
        prefValue = "s3_streaming",
        title = "Потоковый S3 (как в браузере)",
        subtitle = "Речь в текст в реальном времени без временного чата (авто-откат на VAD при сбое)"
    );

    companion object {
        fun fromPref(value: String?): VoiceRecognitionMode =
            entries.firstOrNull { it.prefValue == value } ?: LOCAL_VAD_GEMINI
    }
}

enum class TtsEngineMode(val prefValue: String, val title: String, val subtitle: String) {
    GEMINI_NEURAL(
        prefValue = "gemini_neural",
        title = "Gemini Neural (основной)",
        subtitle = "Живой нейросетевой голос Google с авто-откатом на системный при отсутствии сети"
    ),
    SYSTEM_OFFLINE(
        prefValue = "system_offline",
        title = "Системный TTS (резерв / офлайн)",
        subtitle = "Локальный синтезатор речи Android без обращения к серверу"
    );

    companion object {
        fun fromPref(value: String?): TtsEngineMode =
            entries.firstOrNull { it.prefValue == value } ?: GEMINI_NEURAL
    }
}

class VoicePreferences(context: Context) {
    private val prefs = context.getSharedPreferences("gemini_voice_prefs", Context.MODE_PRIVATE)

    fun getVoiceMode(): VoiceRecognitionMode =
        VoiceRecognitionMode.fromPref(prefs.getString(KEY_VOICE_MODE, VoiceRecognitionMode.LOCAL_VAD_GEMINI.prefValue))

    fun setVoiceMode(mode: VoiceRecognitionMode) {
        prefs.edit().putString(KEY_VOICE_MODE, mode.prefValue).apply()
    }

    fun getVadPauseMs(): Int = prefs.getInt(KEY_VAD_PAUSE_MS, 600).coerceIn(400, 1500)

    fun setVadPauseMs(ms: Int) {
        prefs.edit().putInt(KEY_VAD_PAUSE_MS, ms.coerceIn(400, 1500)).apply()
    }

    fun isVoiceDebugEnabled(): Boolean = prefs.getBoolean(KEY_VOICE_DEBUG, false)

    fun setVoiceDebugEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE_DEBUG, enabled).apply()
    }

    fun getTtsEngine(): TtsEngineMode =
        TtsEngineMode.fromPref(prefs.getString(KEY_TTS_ENGINE, TtsEngineMode.GEMINI_NEURAL.prefValue))

    fun setTtsEngine(mode: TtsEngineMode) {
        prefs.edit().putString(KEY_TTS_ENGINE, mode.prefValue).apply()
    }

    companion object {
        private const val KEY_VOICE_MODE = "voice_mode"
        private const val KEY_VAD_PAUSE_MS = "vad_pause_ms"
        private const val KEY_VOICE_DEBUG = "voice_debug_enabled"
        private const val KEY_TTS_ENGINE = "tts_engine"
    }
}
