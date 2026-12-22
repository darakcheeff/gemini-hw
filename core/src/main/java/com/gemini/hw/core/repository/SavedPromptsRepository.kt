package com.gemini.hw.core.repository

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class SavedPrompt(
    val id: String,
    val text: String,
    val createdAt: Long = System.currentTimeMillis()
)

class SavedPromptsRepository(context: Context?) {
    private val prefs: SharedPreferences? =
        context?.getSharedPreferences("gemini_saved_prompts", Context.MODE_PRIVATE)

    private val _prompts = MutableStateFlow<List<SavedPrompt>>(loadFromPrefs())
    val prompts: StateFlow<List<SavedPrompt>> = _prompts.asStateFlow()

    private fun loadFromPrefs(): List<SavedPrompt> {
        val raw = prefs?.getString(KEY_PROMPTS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<SavedPrompt>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val text = obj.optString("text", "")
                val createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                if (id.isNotBlank() && text.isNotBlank()) {
                    list.add(SavedPrompt(id = id, text = text, createdAt = createdAt))
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun persist(list: List<SavedPrompt>) {
        _prompts.value = list
        val arr = JSONArray()
        for (p in list) {
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("text", p.text)
                    put("createdAt", p.createdAt)
                }
            )
        }
        prefs?.edit()?.putString(KEY_PROMPTS, arr.toString())?.apply()
    }

    fun isSaved(text: String): Boolean {
        val norm = text.trim()
        if (norm.isEmpty()) return false
        return _prompts.value.any { it.text.trim() == norm }
    }

    fun addPrompt(text: String) {
        val norm = text.trim()
        if (norm.isEmpty()) return
        if (_prompts.value.any { it.text.trim() == norm }) return
        val item = SavedPrompt(
            id = "pr_${System.currentTimeMillis()}_${norm.hashCode()}",
            text = norm
        )
        persist(listOf(item) + _prompts.value)
    }

    /**
     * Toggles a prompt by text. Returns true if added, false if removed.
     */
    fun togglePromptByText(text: String): Boolean {
        val norm = text.trim()
        if (norm.isEmpty()) return false
        val existing = _prompts.value.firstOrNull { it.text.trim() == norm }
        return if (existing != null) {
            persist(_prompts.value.filterNot { it.id == existing.id })
            false
        } else {
            addPrompt(norm)
            true
        }
    }

    fun removePrompt(id: String) {
        persist(_prompts.value.filterNot { it.id == id })
    }

    fun movePrompt(fromIndex: Int, toIndex: Int) {
        val current = _prompts.value.toMutableList()
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return
        val item = current.removeAt(fromIndex)
        current.add(toIndex, item)
        persist(current)
    }

    companion object {
        private const val KEY_PROMPTS = "saved_prompts_json"
    }
}
