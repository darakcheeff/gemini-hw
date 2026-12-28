package com.gemini.hw.nativeapp.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.gemini.hw.core.audio.AudioRecorder
import com.gemini.hw.core.auth.AuthRepository
import com.gemini.hw.core.model.*
import com.gemini.hw.core.network.GeminiWebClient
import com.gemini.hw.core.repository.GemsAndSparkRepository
import com.gemini.hw.core.repository.SavedPrompt
import com.gemini.hw.core.repository.SavedPromptsRepository
import com.gemini.hw.nativeapp.GeminiApp
import com.gemini.hw.nativeapp.audio.GoogleS3StreamingSttClient
import com.gemini.hw.nativeapp.audio.TtsEngineMode
import com.gemini.hw.nativeapp.audio.VoicePreferences
import com.gemini.hw.nativeapp.audio.VoiceRecognitionMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as GeminiApp
    private val authRepository: AuthRepository = app.authRepository
    private val client: GeminiWebClient = app.geminiWebClient
    private val webViewBridge = com.gemini.hw.nativeapp.network.WebViewGeminiBridge(application, client)
    private val audioRecorder: AudioRecorder = AudioRecorder(application)
    val gemsAndSparkRepo: GemsAndSparkRepository = app.gemsAndSparkRepository
    val savedPromptsRepo: SavedPromptsRepository = app.savedPromptsRepository
    private val voicePrefs = VoicePreferences(application)
    private val uiPrefs = application.getSharedPreferences("gemini_ui_prefs", android.content.Context.MODE_PRIVATE)

    private val _voiceMode = MutableStateFlow(voicePrefs.getVoiceMode())
    val voiceMode: StateFlow<VoiceRecognitionMode> = _voiceMode.asStateFlow()

    private val _vadPauseMs = MutableStateFlow(voicePrefs.getVadPauseMs())
    val vadPauseMs: StateFlow<Int> = _vadPauseMs.asStateFlow()

    private val _voiceDebugEnabled = MutableStateFlow(voicePrefs.isVoiceDebugEnabled())
    val voiceDebugEnabled: StateFlow<Boolean> = _voiceDebugEnabled.asStateFlow()

    private val _ttsEngine = MutableStateFlow(voicePrefs.getTtsEngine())
    val ttsEngine: StateFlow<TtsEngineMode> = _ttsEngine.asStateFlow()

    private val _aiStudioApiKey = MutableStateFlow(voicePrefs.getAiStudioApiKey())
    val aiStudioApiKey: StateFlow<String> = _aiStudioApiKey.asStateFlow()

    private val _aiStudioSttModel = MutableStateFlow(voicePrefs.getAiStudioSttModel())
    val aiStudioSttModel: StateFlow<String> = _aiStudioSttModel.asStateFlow()

    private val _aiStudioLiveModel = MutableStateFlow(voicePrefs.getAiStudioLiveModel())
    val aiStudioLiveModel: StateFlow<String> = _aiStudioLiveModel.asStateFlow()

    private val _liveDirectAiStudio = MutableStateFlow(voicePrefs.isLiveDirectAiStudioEnabled())
    val liveDirectAiStudio: StateFlow<Boolean> = _liveDirectAiStudio.asStateFlow()

    fun setAiStudioApiKey(key: String) {
        voicePrefs.setAiStudioApiKey(key)
        _aiStudioApiKey.value = voicePrefs.getAiStudioApiKey()
    }

    fun setAiStudioSttModel(model: String) {
        voicePrefs.setAiStudioSttModel(model)
        _aiStudioSttModel.value = voicePrefs.getAiStudioSttModel()
    }

    fun setAiStudioLiveModel(model: String) {
        voicePrefs.setAiStudioLiveModel(model)
        _aiStudioLiveModel.value = voicePrefs.getAiStudioLiveModel()
    }

    fun setLiveDirectAiStudio(enabled: Boolean) {
        voicePrefs.setLiveDirectAiStudioEnabled(enabled)
        _liveDirectAiStudio.value = enabled
    }

    /**
     * Appends a completed Direct AI Studio Live voice turn directly into the active chat history
     * so the user never loses conversation context or transcripts.
     */
    fun appendDirectLiveTurn(userText: String, modelText: String) {
        val u = userText.trim()
        val m = modelText.trim()
        if (u.isBlank() && m.isBlank()) return
        val cid = _currentConversationId.value ?: "live_local"
        val now = System.currentTimeMillis()
        val added = buildList {
            if (u.isNotBlank()) {
                add(ChatMessage(id = "live_u_$now", conversationId = cid, role = MessageRole.USER, text = u))
            }
            if (m.isNotBlank()) {
                add(ChatMessage(id = "live_m_${now + 1}", conversationId = cid, role = MessageRole.MODEL, text = m))
            }
        }
        _messages.value = _messages.value + added
    }

    private val _useWebChannel = MutableStateFlow(uiPrefs.getBoolean("use_webchannel", true))
    val useWebChannel: StateFlow<Boolean> = _useWebChannel.asStateFlow()

    private val _liveAutoDetect = MutableStateFlow(uiPrefs.getBoolean("live_auto_detect", true))
    val liveAutoDetect: StateFlow<Boolean> = _liveAutoDetect.asStateFlow()

    private val _isTaskMode = MutableStateFlow(false)
    val isTaskMode: StateFlow<Boolean> = _isTaskMode.asStateFlow()

    fun setTaskMode(enabled: Boolean) {
        _isTaskMode.value = enabled
    }

    fun setLiveAutoDetect(enabled: Boolean) {
        uiPrefs.edit().putBoolean("live_auto_detect", enabled).apply()
        _liveAutoDetect.value = enabled
    }

    private val _loadingStage = MutableStateFlow<String?>(null)
    val loadingStage: StateFlow<String?> = _loadingStage.asStateFlow()

    private val preUploadedUrls = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val inFlightUploads = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<String?>>()

    fun setUseWebChannel(enabled: Boolean) {
        uiPrefs.edit().putBoolean("use_webchannel", enabled).apply()
        _useWebChannel.value = enabled
        if (enabled) webViewBridge.prewarm()
    }

    fun setVoiceMode(mode: VoiceRecognitionMode) {
        voicePrefs.setVoiceMode(mode)
        _voiceMode.value = mode
    }

    fun setVadPauseMs(ms: Int) {
        voicePrefs.setVadPauseMs(ms)
        _vadPauseMs.value = voicePrefs.getVadPauseMs()
    }

    fun setVoiceDebugEnabled(enabled: Boolean) {
        voicePrefs.setVoiceDebugEnabled(enabled)
        _voiceDebugEnabled.value = enabled
    }

    fun setTtsEngine(mode: TtsEngineMode) {
        voicePrefs.setTtsEngine(mode)
        _ttsEngine.value = mode
    }

    fun createS3StreamingClient(): GoogleS3StreamingSttClient = GoogleS3StreamingSttClient(client)

    val savedPrompts: StateFlow<List<SavedPrompt>> = savedPromptsRepo.prompts

    fun addSavedPrompt(text: String) = savedPromptsRepo.addPrompt(text)
    fun toggleSavedPrompt(text: String): Boolean = savedPromptsRepo.togglePromptByText(text)
    fun deleteSavedPrompt(id: String) = savedPromptsRepo.removePrompt(id)
    fun moveSavedPrompt(fromIndex: Int, toIndex: Int) = savedPromptsRepo.movePrompt(fromIndex, toIndex)

    val isLoggedIn: StateFlow<Boolean> = authRepository.isLoggedIn
    val activeAccountIndex: StateFlow<Int> = authRepository.activeAccountIndex

    private val _accounts = MutableStateFlow<List<com.gemini.hw.core.auth.GoogleAccount>>(emptyList())
    val accounts: StateFlow<List<com.gemini.hw.core.auth.GoogleAccount>> = _accounts.asStateFlow()

    private var liveTaskSyncJob: Job? = null

    val gems: StateFlow<List<Gem>> = gemsAndSparkRepo.gems
    val notebooks: StateFlow<List<Notebook>> = gemsAndSparkRepo.notebooks
    val sparkTasks: StateFlow<List<SparkTask>> = gemsAndSparkRepo.sparkTasks
    val scheduledItems: StateFlow<List<ScheduledItem>> = gemsAndSparkRepo.scheduledItems

    private val _currentNotebook = MutableStateFlow<Notebook?>(null)
    val currentNotebook: StateFlow<Notebook?> = _currentNotebook.asStateFlow()

    private val _conversationNotebookMap = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val _customConvoTitles = java.util.concurrent.ConcurrentHashMap<String, String>()

    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()

    private val _currentConversationId = MutableStateFlow<String?>(null)
    val currentConversationId: StateFlow<String?> = _currentConversationId.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _models = MutableStateFlow<List<GeminiModel>>(emptyList())
    val models: StateFlow<List<GeminiModel>> = _models.asStateFlow()

    private val _selectedModel = MutableStateFlow<GeminiModel?>(null)
    val selectedModel: StateFlow<GeminiModel?> = _selectedModel.asStateFlow()

    private val _thinkingLevel = MutableStateFlow("Авто")
    val thinkingLevel: StateFlow<String> = _thinkingLevel.asStateFlow()

    private val _isRecordingVoice = MutableStateFlow(false)
    val isRecordingVoice: StateFlow<Boolean> = _isRecordingVoice.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _activeCanvas = MutableStateFlow<CanvasDocument?>(null)
    val activeCanvas: StateFlow<CanvasDocument?> = _activeCanvas.asStateFlow()

    private val _isCanvasMode = MutableStateFlow(false)
    val isCanvasMode: StateFlow<Boolean> = _isCanvasMode.asStateFlow()

    private val _pendingAttachments = MutableStateFlow<List<Attachment>>(emptyList())
    val pendingAttachments: StateFlow<List<Attachment>> = _pendingAttachments.asStateFlow()

    fun toggleCanvasMode() {
        _isCanvasMode.value = !_isCanvasMode.value
    }

    fun setCanvasMode(enabled: Boolean) {
        _isCanvasMode.value = enabled
    }

    fun addAttachment(attachment: Attachment) {
        _pendingAttachments.value = _pendingAttachments.value + attachment
        // Only pre-upload via OkHttp Scotty when WebChannel is disabled (or Canvas/Notebook active),
        // because WebViewGeminiBridge uploads local files itself — avoids uploading every file twice!
        val willUseOkHttpUpload = !_useWebChannel.value || _isCanvasMode.value || _currentNotebook.value != null
        if (willUseOkHttpUpload &&
            attachment.driveId == null && attachment.photosMediaKey == null &&
            attachment.url.isNullOrBlank() && !attachment.localUri.isNullOrBlank()
        ) {
            val key = attachment.localUri!!
            if (!preUploadedUrls.containsKey(key) && !inFlightUploads.containsKey(key)) {
                val job = viewModelScope.async {
                    try {
                        val uri = android.net.Uri.parse(key)
                        val bytes = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                            java.io.File(uri.path!!).readBytes()
                        } else {
                            getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        }
                        if (bytes != null && bytes.isNotEmpty()) {
                            val res = client.uploadFile(bytes, attachment.name, attachment.mimeType)
                            val ref = res.getOrNull()
                            if (ref != null) {
                                preUploadedUrls[key] = ref
                                _pendingAttachments.value = _pendingAttachments.value.map {
                                    if (it.id == attachment.id && it.url.isNullOrBlank()) it.copy(url = ref) else it
                                }
                            }
                            ref
                        } else null
                    } catch (_: Exception) {
                        null
                    } finally {
                        inFlightUploads.remove(key)
                    }
                }
                inFlightUploads[key] = job
            }
        }
    }

    fun removeAttachment(attachmentId: String) {
        val removed = _pendingAttachments.value.firstOrNull { it.id == attachmentId }
        _pendingAttachments.value = _pendingAttachments.value.filter { it.id != attachmentId }
        removed?.localUri?.let { key ->
            inFlightUploads.remove(key)?.cancel()
            preUploadedUrls.remove(key)
        }
    }

    fun clearAttachments() {
        _pendingAttachments.value = emptyList()
        inFlightUploads.values.forEach { it.cancel() }
        inFlightUploads.clear()
        preUploadedUrls.clear()
    }

    /**
     * Attaches a picked Google Drive (driveId) or Google Photos (mediaKey) item instantly
     * without downloading file bytes — StreamGenerate resolves the cloud reference server-side,
     * identical to the official Gemini web client.
     */
    fun attachCloudReference(
        fileId: String,
        name: String,
        isPhotos: Boolean,
        pageUrl: String? = null,
        previewUrl: String? = null,
        mimeType: String = if (isPhotos) "image/jpeg" else "application/octet-stream",
        sizeBytes: Long = 0
    ): String {
        val resolvedMime = mimeType.ifBlank { if (isPhotos) "image/jpeg" else "application/octet-stream" }
        val finalName = name.trim().ifBlank { if (isPhotos) "photo.jpg" else "drive_file" }
        val att = Attachment(
            id = (if (isPhotos) "photos_" else "drive_") + System.currentTimeMillis(),
            name = finalName,
            mimeType = resolvedMime,
            url = if (!isPhotos) (pageUrl ?: "https://drive.google.com/file/d/$fileId/view") else null,
            previewUrl = previewUrl,
            sizeBytes = sizeBytes,
            driveId = if (!isPhotos) fileId else null,
            photosMediaKey = if (isPhotos) fileId else null
        )
        addAttachment(att)
        return finalName
    }

    /**
     * Legacy fallback: downloads a picked Google Drive / Google Photos file using session cookies.
     */
    fun attachCloudFile(
        fileId: String,
        name: String,
        pageUrl: String,
        directImageUrl: String? = null,
        mimeType: String = "application/octet-stream",
        onSuccess: (String) -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        viewModelScope.launch {
            val res = client.downloadCloudFileBytes(fileId, pageUrl, directImageUrl, mimeType)
            if (res.isSuccess) {
                val (bytes, resolvedMime) = res.getOrThrow()
                val ext = when {
                    resolvedMime.contains("jpeg") || resolvedMime.contains("jpg") -> ".jpg"
                    resolvedMime.contains("png") -> ".png"
                    resolvedMime.contains("webp") -> ".webp"
                    resolvedMime.contains("pdf") -> ".pdf"
                    resolvedMime.contains("csv") -> ".csv"
                    else -> ""
                }
                val cleanBase = name.replace(Regex("""[^\p{L}\p{N}._\- ]"""), "_").trim().ifBlank { "drive_file" }
                val finalName = if (ext.isNotEmpty() && !cleanBase.contains(".")) "$cleanBase$ext" else cleanBase
                val cacheFile = java.io.File(getApplication<Application>().cacheDir, "cloud_${System.currentTimeMillis()}_$finalName")
                cacheFile.writeBytes(bytes)
                val att = Attachment(
                    id = "cloud_${System.currentTimeMillis()}",
                    name = finalName,
                    mimeType = resolvedMime,
                    localUri = android.net.Uri.fromFile(cacheFile).toString(),
                    sizeBytes = bytes.size.toLong()
                )
                addAttachment(att)
                onSuccess(finalName)
            } else {
                onError(res.exceptionOrNull()?.message ?: "Не удалось загрузить файл")
            }
        }
    }

    private val _lastRefreshConversationsMs = java.util.concurrent.atomic.AtomicLong(0L)
    private val _lastSyncOnResumeMs = java.util.concurrent.atomic.AtomicLong(0L)

    init {
        loadInitialData()
        if (_useWebChannel.value && authRepository.hasValidSession()) {
            webViewBridge.prewarm()
        }
    }

    fun loadInitialData() {
        _lastSyncOnResumeMs.set(System.currentTimeMillis())
        viewModelScope.launch {
            if (!authRepository.hasValidSession()) {
                _models.value = emptyList()
                _selectedModel.value = null
                _isLoading.value = false
                return@launch
            }
            _isLoading.value = true

            // 1. Dynamic model list fetch from authenticated Google session
            val modelResult = client.refreshTokensAndFetchModels()
            if (modelResult.isSuccess) {
                val fetchedModels = modelResult.getOrThrow()
                if (fetchedModels.isNotEmpty()) {
                    _models.value = fetchedModels
                    val savedModelId = uiPrefs.getString("selected_model_id", null)
                    _selectedModel.value = fetchedModels.firstOrNull { it.id == savedModelId }
                        ?: fetchedModels.firstOrNull { it.isDefault }
                        ?: fetchedModels.first()
                }
            }

            // 2. Sync conversations
            refreshConversations()

            // 3. Sync Gems (bots)
            refreshGems()

            // 4. Sync Notebooks
            refreshNotebooks()

            // 5. Fetch signed-in Google accounts (multi-account support)
            refreshAccounts()

            // 6. Start lightweight background sync for unread tasks (blue dot live updates)
            startLiveTaskSyncLoop()

            _isLoading.value = false
        }
    }

    fun refreshAccounts() {
        viewModelScope.launch {
            val res = client.fetchAccounts()
            if (res.isSuccess) {
                val list = res.getOrThrow()
                if (list.isNotEmpty()) {
                    _accounts.value = list
                }
            }
        }
    }

    fun switchAccount(index: Int) {
        if (index == authRepository.getActiveAccountIndex()) return
        activeChatSessionToken.incrementAndGet()
        generationJob?.cancel()
        activeTranscribeJob?.cancel()
        authRepository.setActiveAccountIndex(index)
        client.resetSessionCacheForAccountSwitch()
        webViewBridge.resetForAccountSwitch()
        clearAttachments()
        _isLoading.value = false
        _loadingStage.value = null
        isTranscribing.value = false
        _isTaskMode.value = false
        _isCanvasMode.value = false
        _activeCanvas.value = null
        _currentConversationId.value = null
        _currentNotebook.value = null
        _messages.value = emptyList()
        _conversations.value = emptyList()
        _conversationNotebookMap.clear()
        _customConvoTitles.clear()
        _recentlyAttachedNotebookConvos.clear()
        deletedConversationIds.clear()
        loadInitialData()
    }

    private fun startLiveTaskSyncLoop() {
        liveTaskSyncJob?.cancel()
        liveTaskSyncJob = viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(90_000L)
                val hasActiveTask = _conversations.value.any { it.isTask && it.isUnread }
                if (authRepository.hasValidSession() && !_isLoading.value && (hasActiveTask || _isTaskMode.value)) {
                    try {
                        val convoResult = client.getConversations()
                        if (convoResult.isSuccess) {
                            _conversations.value = convoResult.getOrThrow()
                        }
                    } catch (_: Exception) {}
                }
            }
        }
    }

    fun refreshGems() {
        viewModelScope.launch {
            val res = client.getGems()
            if (res.isSuccess) {
                gemsAndSparkRepo.setGems(res.getOrThrow())
            }
        }
    }

    fun refreshNotebooks() {
        viewModelScope.launch {
            val res = client.getNotebooks()
            if (res.isSuccess) {
                gemsAndSparkRepo.setNotebooks(res.getOrThrow())
            }
        }
    }

    fun addNotebook(title: String, content: String = "") {
        if (title.isBlank()) return
        val trimmed = title.trim()
        viewModelScope.launch {
            _isLoading.value = true
            val res = client.createNotebook(trimmed)
            if (res.isSuccess) {
                val id = res.getOrThrow()
                gemsAndSparkRepo.addNotebook(trimmed, content, id)
                if (content.isNotBlank()) {
                    gemsAndSparkRepo.addSourceToNotebook(id, content)
                }
                refreshNotebooks()
            } else {
                android.widget.Toast.makeText(
                    getApplication(),
                    res.exceptionOrNull()?.message ?: "Не удалось создать блокнот",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            _isLoading.value = false
        }
    }

    fun addSourceToCurrentNotebook(sourceText: String) {
        val nb = _currentNotebook.value ?: return
        val trimmed = sourceText.trim()
        if (trimmed.isBlank()) return
        gemsAndSparkRepo.addSourceToNotebook(nb.id, trimmed)
        val updatedSources = (nb.sources + trimmed).distinct()
        _currentNotebook.value = nb.copy(
            sources = updatedSources,
            content = "Источников: ${updatedSources.size}"
        )
    }

    fun removeNotebook(id: String) {
        gemsAndSparkRepo.removeNotebook(id)
        if (_currentNotebook.value?.id == id) {
            _currentNotebook.value = null
        }
        viewModelScope.launch {
            client.deleteNotebook(id)
            refreshNotebooks()
        }
    }

    fun selectGem(gem: Gem) {
        startNewChat()
        sendMessage("Ты действуешь как бот '${gem.name}'. ${gem.description}. Начнем диалог.")
    }

    fun refreshConversations(force: Boolean = false) {
        val now = System.currentTimeMillis()
        val prev = _lastRefreshConversationsMs.get()
        if (!force && (now - prev) < 4_000L) return
        if (!_lastRefreshConversationsMs.compareAndSet(prev, now) && !force) return
        viewModelScope.launch {
            val convoResult = client.getConversations()
            if (convoResult.isSuccess) {
                _conversations.value = convoResult.getOrThrow()
            }
        }
    }

    fun openNotebook(notebook: Notebook) {
        _currentNotebook.value = notebook
        _currentConversationId.value = null
        _messages.value = emptyList()
        loadNotebookConversations(notebook.id)
    }

    fun closeNotebook() {
        _currentNotebook.value = null
        _currentConversationId.value = null
        _messages.value = emptyList()
    }

    fun openNotebookChat(notebook: Notebook, conversationId: String) {
        _currentNotebook.value = notebook
        _currentConversationId.value = conversationId
        _messages.value = emptyList()
        viewModelScope.launch {
            _isLoading.value = true
            val msgResult = client.getConversationMessages(conversationId)
            if (msgResult.isSuccess) {
                _messages.value = msgResult.getOrThrow()
            }
            _isLoading.value = false
        }
    }

    fun closeNotebookChat() {
        _currentConversationId.value = null
        _messages.value = emptyList()
        _currentNotebook.value?.let { loadNotebookConversations(it.id) }
    }

    private val _notebookConversations = MutableStateFlow<Map<String, List<Conversation>>>(emptyMap())
    val notebookConversations: StateFlow<Map<String, List<Conversation>>> = _notebookConversations.asStateFlow()

    private val _recentlyAttachedNotebookConvos = java.util.concurrent.ConcurrentHashMap<String, List<Conversation>>()

    private val _isRefreshingNotebook = MutableStateFlow(false)
    val isRefreshingNotebook: StateFlow<Boolean> = _isRefreshingNotebook.asStateFlow()

    fun loadNotebookConversations(notebookId: String) {
        val targetId = if (notebookId.startsWith("notebooks/")) notebookId else "notebooks/$notebookId"
        val rawId = targetId.removePrefix("notebooks/")
        viewModelScope.launch {
            _isRefreshingNotebook.value = true
            val localConvos = _conversations.value.filter {
                it.notebookId == targetId || it.notebookId == rawId ||
                _conversationNotebookMap[it.id] == targetId || _conversationNotebookMap[it.id] == rawId
            }
            val existing = _notebookConversations.value[targetId] ?: _notebookConversations.value[rawId] ?: emptyList()
            val combined = (localConvos + existing).distinctBy { it.id }
            _notebookConversations.value = _notebookConversations.value + (targetId to combined) + (rawId to combined)

            try {
                val res = client.getNotebookConversations(targetId)
                if (res.isSuccess) {
                    val serverList = res.getOrThrow()
                    val serverIds = serverList.map { it.id }.toSet()
                    val pending = (_recentlyAttachedNotebookConvos[targetId] ?: emptyList())
                        .filter { it.id !in serverIds }
                    if (pending.isEmpty()) {
                        _recentlyAttachedNotebookConvos.remove(targetId)
                    } else {
                        _recentlyAttachedNotebookConvos[targetId] = pending
                    }
                    val finalList = (pending + serverList).distinctBy { it.id }
                    _notebookConversations.value = _notebookConversations.value + (targetId to finalList) + (rawId to finalList)
                }
            } catch (_: Exception) {}
            _isRefreshingNotebook.value = false
        }
    }

    fun getNotebookConversations(notebookId: String): List<Conversation> {
        val targetId = if (notebookId.startsWith("notebooks/")) notebookId else "notebooks/$notebookId"
        val rawId = targetId.removePrefix("notebooks/")
        val loaded = _notebookConversations.value[targetId] ?: _notebookConversations.value[rawId]
        if (loaded != null && loaded.isNotEmpty()) return loaded
        val local = _conversations.value.filter {
            it.notebookId == targetId || it.notebookId == rawId ||
            _conversationNotebookMap[it.id] == targetId || _conversationNotebookMap[it.id] == rawId
        }
        if (local.isNotEmpty()) {
            _notebookConversations.value = _notebookConversations.value + (targetId to local) + (rawId to local)
            return local
        }
        loadNotebookConversations(targetId)
        return emptyList()
    }

    fun renameNotebook(notebookId: String, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isBlank()) return
        gemsAndSparkRepo.renameNotebook(notebookId, trimmed)
        if (_currentNotebook.value?.id == notebookId) {
            _currentNotebook.value = _currentNotebook.value?.copy(title = trimmed)
        }
        viewModelScope.launch {
            try { client.renameNotebook(notebookId, trimmed) } catch (_: Exception) {}
            refreshNotebooks()
        }
    }

    fun deleteNotebook(notebookId: String) {
        val targetNorm = if (notebookId.startsWith("notebooks/")) notebookId else "notebooks/$notebookId"
        val rawId = targetNorm.removePrefix("notebooks/")
        gemsAndSparkRepo.removeNotebook(notebookId)
        gemsAndSparkRepo.removeNotebook(targetNorm)
        gemsAndSparkRepo.removeNotebook(rawId)
        if (_currentNotebook.value?.id == notebookId || _currentNotebook.value?.id == targetNorm || _currentNotebook.value?.id == rawId) {
            _currentNotebook.value = null
        }
        _notebookConversations.value = _notebookConversations.value.filterKeys {
            it != notebookId && it != targetNorm && it != rawId
        }
        viewModelScope.launch {
            try { client.deleteNotebook(notebookId) } catch (_: Exception) {}
            refreshNotebooks()
        }
    }

    fun moveConversationToNotebook(conversationId: String, targetNotebookId: String) {
        val targetNorm = if (targetNotebookId.startsWith("notebooks/")) targetNotebookId else "notebooks/$targetNotebookId"
        val rawId = targetNorm.removePrefix("notebooks/")
        _conversationNotebookMap[conversationId] = targetNorm
        var movedConvo: Conversation? = null
        _conversations.value = _conversations.value.map {
            if (it.id == conversationId) {
                val updated = it.copy(notebookId = targetNorm)
                movedConvo = updated
                updated
            } else it
        }
        if (movedConvo != null) {
            val cur = _notebookConversations.value[targetNorm] ?: _notebookConversations.value[rawId] ?: emptyList()
            val updatedList = (listOf(movedConvo!!) + cur).distinctBy { it.id }
            _notebookConversations.value = _notebookConversations.value + (targetNorm to updatedList) + (rawId to updatedList)
        }
        viewModelScope.launch {
            try { client.addConversationToNotebook(conversationId, targetNorm) } catch (_: Exception) {}
            refreshConversations()
            loadNotebookConversations(targetNorm)
        }
    }

    fun removeConversationFromNotebook(conversationId: String, notebookId: String) {
        val targetNorm = if (notebookId.startsWith("notebooks/")) notebookId else "notebooks/$notebookId"
        val rawId = targetNorm.removePrefix("notebooks/")
        _conversationNotebookMap.remove(conversationId)
        _conversations.value = _conversations.value.map {
            if (it.id == conversationId) it.copy(notebookId = null) else it
        }
        _notebookConversations.value = _notebookConversations.value.mapValues { (k, list) ->
            if (k == targetNorm || k == rawId) list.filter { it.id != conversationId } else list
        }
        _recentlyAttachedNotebookConvos[targetNorm] = (_recentlyAttachedNotebookConvos[targetNorm] ?: emptyList())
            .filter { it.id != conversationId }
        viewModelScope.launch {
            try { client.removeConversationFromNotebook(conversationId, targetNorm) } catch (_: Exception) {}
            refreshConversations()
            loadNotebookConversations(targetNorm)
        }
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        if (newTitle.isBlank()) return
        val trimmed = newTitle.trim()
        _customConvoTitles[conversationId] = trimmed
        _conversations.value = _conversations.value.map {
            if (it.id == conversationId) it.copy(title = trimmed) else it
        }
        _notebookConversations.value = _notebookConversations.value.mapValues { (_, list) ->
            list.map { if (it.id == conversationId) it.copy(title = trimmed) else it }
        }
        viewModelScope.launch {
            try { client.renameConversation(conversationId, trimmed) } catch (_: Exception) {}
            refreshConversations()
        }
    }

    fun deleteConversation(conversationId: String) {
        deletedConversationIds.add(conversationId)
        _conversationNotebookMap.remove(conversationId)
        _customConvoTitles.remove(conversationId)
        _conversations.value = _conversations.value.filter { it.id != conversationId }
        _notebookConversations.value = _notebookConversations.value.mapValues { (_, list) ->
            list.filter { it.id != conversationId }
        }
        _recentlyAttachedNotebookConvos.keys.forEach { k ->
            _recentlyAttachedNotebookConvos[k] = (_recentlyAttachedNotebookConvos[k] ?: emptyList())
                .filter { it.id != conversationId }
        }
        if (_currentConversationId.value == conversationId) {
            activeChatSessionToken.incrementAndGet()
            generationJob?.cancel()
            activeTranscribeJob?.cancel()
            _isLoading.value = false
            isTranscribing.value = false
            _currentConversationId.value = null
            _messages.value = emptyList()
        }
        viewModelScope.launch {
            try { client.deleteConversation(conversationId) } catch (_: Exception) {}
            refreshConversations()
        }
    }

    fun startChatInNotebook(notebook: Notebook, prompt: String) {
        if (prompt.isBlank()) return
        _currentNotebook.value = notebook
        _currentConversationId.value = null
        _messages.value = emptyList()
        sendMessage(prompt, targetNotebookId = notebook.id)
    }

    fun selectConversation(conversationId: String?) {
        val token = activeChatSessionToken.incrementAndGet()
        generationJob?.cancel()
        activeTranscribeJob?.cancel()
        _isLoading.value = false
        _loadingStage.value = null
        isTranscribing.value = false
        clearAttachments()
        _currentNotebook.value = null
        _currentConversationId.value = conversationId
        _messages.value = emptyList()
        if (!conversationId.isNullOrBlank()) {
            val targetConvo = _conversations.value.firstOrNull { it.id == conversationId }
            if (targetConvo?.isUnread == true) {
                _conversations.value = _conversations.value.map {
                    if (it.id == conversationId) it.copy(isUnread = false) else it
                }
            }
            viewModelScope.launch {
                _isLoading.value = true
                val msgResult = client.getConversationMessages(conversationId)
                if (activeChatSessionToken.get() != token || _currentConversationId.value != conversationId) {
                    return@launch
                }
                if (msgResult.isSuccess) {
                    val loaded = msgResult.getOrThrow()
                    _messages.value = loaded
                    if (targetConvo?.isUnread == true) {
                        val lastRespId = loaded.lastOrNull { !it.responseId.isNullOrBlank() }?.responseId
                        client.markConversationRead(conversationId, lastRespId)
                    }
                }
                if (targetConvo?.isTask == true) {
                    val metaRes = client.getTaskMetadata(conversationId)
                    val summary = metaRes.getOrNull()
                    if (!summary.isNullOrBlank()) {
                        _conversations.value = _conversations.value.map {
                            if (it.id == conversationId) it.copy(taskSummary = summary) else it
                        }
                    }
                }
                if (activeChatSessionToken.get() == token) {
                    _isLoading.value = false
                }
            }
        }
    }

    fun startNewChat() {
        activeChatSessionToken.incrementAndGet()
        generationJob?.cancel()
        activeTranscribeJob?.cancel()
        _isLoading.value = false
        _loadingStage.value = null
        isTranscribing.value = false
        clearAttachments()
        _currentNotebook.value = null
        _currentConversationId.value = null
        _messages.value = emptyList()
    }

    fun selectModel(model: GeminiModel) {
        _selectedModel.value = model
        uiPrefs.edit().putString("selected_model_id", model.id).apply()
    }

    fun setThinkingLevel(level: String) {
        _thinkingLevel.value = level
    }

    fun sendMessage(
        text: String,
        attachments: List<Attachment> = emptyList(),
        targetNotebookId: String? = null
    ) {
        if (text.isBlank() && attachments.isEmpty()) return
        val userMsgId = "msg_u_" + System.currentTimeMillis()
        val userMsg = ChatMessage(
            id = userMsgId,
            conversationId = _currentConversationId.value ?: "new",
            role = MessageRole.USER,
            text = text.trim(),
            attachments = attachments
        )

        _messages.value = _messages.value + userMsg
        dispatchToGemini(text, attachments, targetNotebookId)
    }

    fun reviseCanvasDocument(
        document: CanvasDocument,
        displayInstruction: String,
        fullPromptForServer: String
    ) {
        if (fullPromptForServer.isBlank()) return
        val userMsg = ChatMessage(
            id = "msg_u_" + System.currentTimeMillis(),
            conversationId = _currentConversationId.value ?: "new",
            role = MessageRole.USER,
            text = displayInstruction.trim()
        )
        _messages.value = _messages.value + userMsg
        dispatchToGemini(fullPromptForServer, emptyList(), null)
    }

    private var generationJob: Job? = null
    private var activeTranscribeJob: Job? = null
    private val deletedConversationIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val activeChatSessionToken = java.util.concurrent.atomic.AtomicLong(0L)

    fun stopGeneration() {
        generationJob?.cancel()
        generationJob = null
        _isLoading.value = false
        _loadingStage.value = null
        _messages.value = _messages.value.map { msg ->
            if (msg.isStreaming) msg.copy(isStreaming = false) else msg
        }
    }

    private fun dispatchToGemini(
        prompt: String,
        attachments: List<Attachment> = emptyList(),
        targetNotebookId: String? = null,
        parentMessageId: String? = null
    ) {
        val requestSessionToken = activeChatSessionToken.incrementAndGet()
        generationJob?.cancel()
        generationJob = viewModelScope.launch {
            _isLoading.value = true
            _loadingStage.value = null
            val convoId = _currentConversationId.value
            val currentModel = _selectedModel.value
            val modelId = currentModel?.id ?: GeminiModel.MODEL_FLASH_3_8.id
            val currentNotebookId = targetNotebookId
                ?: _currentNotebook.value?.id
                ?: _conversations.value.firstOrNull { it.id == convoId }?.notebookId

            try {
                var lastResponseText = ""
                var effectiveConvoId = convoId
                val sentAsTask = _isTaskMode.value
                val allAttachmentsLocal = attachments.all {
                    it.driveId == null && it.photosMediaKey == null && !it.localUri.isNullOrBlank()
                }
                val canUseWebChannel = _useWebChannel.value &&
                    !_isCanvasMode.value &&
                    currentNotebookId == null &&
                    parentMessageId == null &&
                    (attachments.isEmpty() || allAttachmentsLocal)

                val readyAttachments = mutableListOf<Attachment>()
                if (!canUseWebChannel) {
                    // Upload attachments in parallel (NO compression) for StreamGenerate, reusing background pre-uploads if ready.
                    val needUploadCount = attachments.count {
                        !it.photosMediaKey.isNullOrBlank() || (it.driveId == null && it.url.isNullOrBlank() && !it.localUri.isNullOrBlank())
                    }
                    val uploadedDone = java.util.concurrent.atomic.AtomicInteger(0)
                    if (needUploadCount > 0) {
                        _loadingStage.value = "Загрузка файлов (0/$needUploadCount)..."
                    }
                    val uploaded = coroutineScope {
                        attachments.map { att ->
                            async {
                                val result = if (!att.photosMediaKey.isNullOrBlank()) {
                                    try {
                                        val accIdx = client.getActiveAccountIndex()
                                        val photoDirectUrl = att.previewUrl?.takeIf { it.startsWith("https://") }
                                            ?: "https://lh3.google.com/u/$accIdx/p/${att.photosMediaKey}=w2048"
                                        val dlRes = client.downloadCloudFileBytes(
                                            fileId = att.photosMediaKey!!,
                                            pageUrl = photoDirectUrl,
                                            directImageUrl = photoDirectUrl,
                                            fallbackMime = att.mimeType.ifBlank { "image/jpeg" }
                                        )
                                        if (dlRes.isSuccess) {
                                            val (bytes, resolvedMime) = dlRes.getOrThrow()
                                            val uploadRes = client.uploadFile(bytes, att.name, resolvedMime)
                                            if (uploadRes.isSuccess) {
                                                att.copy(
                                                    url = uploadRes.getOrThrow(),
                                                    mimeType = resolvedMime,
                                                    photosMediaKey = null
                                                )
                                            } else att
                                        } else att
                                    } catch (e: Exception) {
                                        android.util.Log.e("MainViewModel", "Photos fallback upload failed: ${e.message}")
                                        att
                                    }
                                } else if (att.driveId == null && att.url.isNullOrBlank() && !att.localUri.isNullOrBlank()) {
                                    val key = att.localUri!!
                                    val cachedRef = preUploadedUrls[key] ?: inFlightUploads[key]?.await()
                                    if (!cachedRef.isNullOrBlank()) {
                                        att.copy(url = cachedRef)
                                    } else {
                                        try {
                                            val uri = android.net.Uri.parse(key)
                                            val bytes = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                                                java.io.File(uri.path!!).readBytes()
                                            } else {
                                                getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
                                            }
                                            if (bytes != null && bytes.isNotEmpty()) {
                                                val uploadRes = client.uploadFile(bytes, att.name, att.mimeType)
                                                if (uploadRes.isSuccess) {
                                                    val ref = uploadRes.getOrThrow()
                                                    preUploadedUrls[key] = ref
                                                    att.copy(url = ref)
                                                } else att
                                            } else att
                                        } catch (e: Exception) {
                                            android.util.Log.e("MainViewModel", "Failed to upload attachment ${att.name}: ${e.message}")
                                            att
                                        }
                                    }
                                } else {
                                    att
                                }
                                if (needUploadCount > 0 &&
                                    (!att.photosMediaKey.isNullOrBlank() || (att.driveId == null && att.url.isNullOrBlank() && !att.localUri.isNullOrBlank()))
                                ) {
                                    val done = uploadedDone.incrementAndGet()
                                    _loadingStage.value = if (done < needUploadCount) "Загрузка файлов ($done/$needUploadCount)..." else null
                                }
                                result
                            }
                        }.awaitAll()
                    }
                    readyAttachments.addAll(uploaded)
                    _loadingStage.value = null
                }

                if (currentNotebookId != null) {
                    val nbSources = gemsAndSparkRepo.getSourcesForNotebook(currentNotebookId)
                    if (nbSources.isNotEmpty()) {
                        val notesBytes = nbSources.joinToString("\n\n---\n\n").toByteArray(Charsets.UTF_8)
                        val uploadNotes = client.uploadFile(notesBytes, "notebook_notes.txt", "text/plain")
                        if (uploadNotes.isSuccess) {
                            readyAttachments.add(
                                Attachment(
                                    id = "nb_notes_${System.currentTimeMillis()}",
                                    name = "notebook_notes.txt",
                                    mimeType = "text/plain",
                                    url = uploadNotes.getOrThrow(),
                                    sizeBytes = notesBytes.size.toLong()
                                )
                            )
                        }
                    }
                }

                val handleChunk: (ChatMessage) -> Unit = handleChunkLabel@{ responseMsg ->
                    val respCid = responseMsg.conversationId
                    if (activeChatSessionToken.get() != requestSessionToken) {
                        return@handleChunkLabel
                    }
                    if ((effectiveConvoId != null && deletedConversationIds.contains(effectiveConvoId)) ||
                        (respCid.startsWith("c_") && deletedConversationIds.contains(respCid))
                    ) {
                        return@handleChunkLabel
                    }
                    if (_currentConversationId.value != effectiveConvoId) {
                        return@handleChunkLabel
                    }
                    lastResponseText = responseMsg.text
                    val list = _messages.value.toMutableList()
                    val existingIndex = list.indexOfFirst { it.id == responseMsg.id }
                    if (existingIndex >= 0) {
                        list[existingIndex] = responseMsg
                    } else {
                        list.add(responseMsg)
                    }
                    _messages.value = list
                    if (_currentConversationId.value == null && respCid.startsWith("c_")) {
                        effectiveConvoId = respCid
                        _currentConversationId.value = respCid
                        if (currentNotebookId != null) {
                            val targetNorm = if (currentNotebookId.startsWith("notebooks/")) currentNotebookId else "notebooks/$currentNotebookId"
                            val rawId = targetNorm.removePrefix("notebooks/")
                            _conversationNotebookMap[respCid] = targetNorm
                            val newConvo = Conversation(
                                id = respCid,
                                title = prompt.take(30),
                                notebookId = targetNorm,
                                dateText = "Сегодня"
                            )
                            val existingList = _notebookConversations.value[targetNorm] ?: _notebookConversations.value[rawId] ?: emptyList()
                            val updatedList = (listOf(newConvo) + existingList).distinctBy { it.id }
                            _notebookConversations.value = _notebookConversations.value + (targetNorm to updatedList) + (rawId to updatedList)
                            val prevPending = _recentlyAttachedNotebookConvos[targetNorm] ?: emptyList()
                            _recentlyAttachedNotebookConvos[targetNorm] = (listOf(newConvo) + prevPending).distinctBy { it.id }
                        }
                    }
                }

                var usedWebChannel = false
                if (canUseWebChannel) {
                    try {
                        webViewBridge.sendMessageStream(
                            conversationId = convoId,
                            prompt = prompt,
                            modelId = modelId,
                            isTaskMode = sentAsTask,
                            attachments = attachments,
                            onStageUpdate = { stage -> _loadingStage.value = stage }
                        ).collect { responseMsg ->
                            usedWebChannel = true
                            handleChunk(responseMsg)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _loadingStage.value = null
                        com.gemini.hw.core.network.NetworkDebugLog.log(
                            event = "WC_ERR",
                            target = effectiveConvoId ?: "new",
                            note = "${e.javaClass.simpleName}: ${e.message}",
                            isError = true
                        )
                        android.util.Log.w("MainViewModel", "WebChannel bridge failed (${e.javaClass.simpleName}: ${e.message}), falling back to StreamGenerate", e)
                        if (!sentAsTask || effectiveConvoId.isNullOrBlank()) {
                            usedWebChannel = false
                        }
                    }
                }

                val skipFallbackForStartedTask = sentAsTask && !effectiveConvoId.isNullOrBlank() && effectiveConvoId!!.startsWith("c_")
                if (!skipFallbackForStartedTask && (!usedWebChannel || lastResponseText.isBlank())) {
                    // If we skipped Scotty upload earlier for WebChannel and now fell back to StreamGenerate, upload now
                    if (canUseWebChannel && attachments.isNotEmpty() && readyAttachments.isEmpty()) {
                        _loadingStage.value = "Загрузка файлов (0/${attachments.size})..."
                        val doneCnt = java.util.concurrent.atomic.AtomicInteger(0)
                        val fallbackUploaded = coroutineScope {
                            attachments.map { att ->
                                async {
                                    val key = att.localUri
                                    val res = if (!key.isNullOrBlank()) {
                                        val cachedRef = preUploadedUrls[key] ?: inFlightUploads[key]?.await()
                                        if (!cachedRef.isNullOrBlank()) att.copy(url = cachedRef)
                                        else try {
                                            val uri = android.net.Uri.parse(key)
                                            val bytes = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                                                java.io.File(uri.path!!).readBytes()
                                            } else {
                                                getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
                                            }
                                            if (bytes != null && bytes.isNotEmpty()) {
                                                val up = client.uploadFile(bytes, att.name, att.mimeType)
                                                if (up.isSuccess) att.copy(url = up.getOrThrow()) else att
                                            } else att
                                        } catch (_: Exception) { att }
                                    } else att
                                    val d = doneCnt.incrementAndGet()
                                    _loadingStage.value = if (d < attachments.size) "Загрузка файлов ($d/${attachments.size})..." else null
                                    res
                                }
                            }.awaitAll()
                        }
                        readyAttachments.addAll(fallbackUploaded)
                        _loadingStage.value = null
                    }
                    client.sendMessageStream(
                        conversationId = effectiveConvoId,
                        prompt = prompt,
                        modelId = modelId,
                        parentMessageId = parentMessageId,
                        attachments = readyAttachments,
                        notebookId = currentNotebookId,
                        thinkingLevel = _thinkingLevel.value,
                        isCanvasMode = _isCanvasMode.value
                    ).collect { responseMsg ->
                        handleChunk(responseMsg)
                    }
                }

                // After WebView WebChannel finishes streaming, sync canonical server message via hNvQHb
                // to restore exact <ElicitationsGroup> interactive buttons, citations, links, and responseId/choiceId.
                if (usedWebChannel &&
                    lastResponseText.isNotBlank() &&
                    activeChatSessionToken.get() == requestSessionToken &&
                    !effectiveConvoId.isNullOrBlank() &&
                    effectiveConvoId!!.startsWith("c_") &&
                    !deletedConversationIds.contains(effectiveConvoId!!)
                ) {
                    val canonical = client.getConversationMessages(effectiveConvoId!!).getOrNull()
                    if (!canonical.isNullOrEmpty() &&
                        activeChatSessionToken.get() == requestSessionToken &&
                        _currentConversationId.value == effectiveConvoId
                    ) {
                        val canonicalLast = canonical.lastOrNull { it.role == MessageRole.MODEL }
                        if (canonicalLast != null && canonicalLast.text.isNotBlank()) {
                            lastResponseText = canonicalLast.text
                            _messages.value = canonical
                        }
                    }
                }

                // If stream ended empty but we have an active conversation ID, pull finished reply via hNvQHb
                if (lastResponseText.isBlank() &&
                    activeChatSessionToken.get() == requestSessionToken &&
                    !effectiveConvoId.isNullOrBlank() &&
                    effectiveConvoId!!.startsWith("c_") &&
                    !deletedConversationIds.contains(effectiveConvoId!!)
                ) {
                    val recovery = client.getConversationMessages(effectiveConvoId!!).getOrNull()
                    if (!recovery.isNullOrEmpty() &&
                        activeChatSessionToken.get() == requestSessionToken &&
                        _currentConversationId.value == effectiveConvoId
                    ) {
                        _messages.value = recovery
                    }
                }

                // Pop up Canvas only when server returned an actual Canvas document or Canvas Mode returned a code block
                val lastMsg = _messages.value.lastOrNull { it.role == MessageRole.MODEL }
                if (lastMsg?.canvas != null) {
                    _activeCanvas.value = lastMsg.canvas
                } else if (_isCanvasMode.value) {
                    val activeCid = _currentConversationId.value
                    var resolvedCanvas: CanvasDocument? = null
                    if (!activeCid.isNullOrBlank() && activeCid.startsWith("c_")) {
                        val hRes = client.getConversationMessages(activeCid)
                        val hMsgs = hRes.getOrNull()
                        val hCanvas = hMsgs?.lastOrNull { it.role == MessageRole.MODEL }?.canvas
                        if (hCanvas != null) {
                            _messages.value = hMsgs
                            resolvedCanvas = hCanvas
                            _activeCanvas.value = hCanvas
                        }
                    }
                    if (resolvedCanvas == null && lastResponseText.isNotBlank()) {
                        val codeMatch = Regex("""```([a-zA-Z0-9_\-+]*)\n([\s\S]*?)```""").find(lastResponseText)
                        if (codeMatch != null) {
                            val lang = codeMatch.groupValues[1]
                            val code = codeMatch.groupValues[2]
                            _activeCanvas.value = CanvasDocument(
                                id = "canvas_${System.currentTimeMillis()}",
                                title = "Документ Canvas (${lang.ifBlank { "код" }})",
                                content = code,
                                language = lang,
                                version = 1
                            )
                        }
                    }
                }

                // Sync conversation list or attach to notebook if new conversation was started
                if (convoId == null && _currentConversationId.value != null) {
                    val finalConvoId = _currentConversationId.value!!
                    if (currentNotebookId != null) {
                        val targetNb = currentNotebookId
                        viewModelScope.launch {
                            kotlinx.coroutines.delay(600)
                            val addRes = client.addConversationToNotebook(finalConvoId, targetNb)
                            if (!addRes.isSuccess) {
                                kotlinx.coroutines.delay(1000)
                                client.addConversationToNotebook(finalConvoId, targetNb)
                            }
                            loadNotebookConversations(targetNb)
                            refreshConversations()
                        }
                    } else {
                        val convoResult = client.getConversations()
                        if (convoResult.isSuccess) {
                            _conversations.value = convoResult.getOrThrow()
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _messages.value = _messages.value + ChatMessage(
                    id = "err_" + System.currentTimeMillis(),
                    conversationId = _currentConversationId.value ?: "new",
                    role = MessageRole.MODEL,
                    text = "Ошибка: ${e.localizedMessage ?: "Сбой соединения"}"
                )
            } finally {
                _loadingStage.value = null
                _isLoading.value = false
                if (activeChatSessionToken.get() == requestSessionToken) {
                    refreshConversations()
                }
            }
        }
    }

    val isTranscribing = MutableStateFlow(false)
    private val liveUserTranscriptions = mutableListOf<String>()

    fun transcribeVoiceAudio(
        file: java.io.File,
        onResult: (String) -> Unit,
        onError: (String) -> Unit,
        mimeType: String = "audio/mp4"
    ) {
        activeTranscribeJob?.cancel()
        activeTranscribeJob = viewModelScope.launch {
            isTranscribing.value = true
            try {
                val bytes = file.readBytes()
                val result = client.transcribeAudio(bytes, mimeType)
                if (!kotlinx.coroutines.currentCoroutineContext().let { ctx -> ctx[kotlinx.coroutines.Job]?.isActive != false }) {
                    return@launch
                }
                isTranscribing.value = false
                if (result.isSuccess) {
                    onResult(result.getOrNull() ?: "")
                } else {
                    onError(result.exceptionOrNull()?.message ?: "Ошибка транскрибации")
                }
            } catch (e: CancellationException) {
                isTranscribing.value = false
            } catch (e: Exception) {
                isTranscribing.value = false
                onError(e.message ?: "Ошибка")
            } finally {
                file.delete()
            }
        }
    }

    private suspend fun uploadLiveCameraFrame(cameraFrameFile: java.io.File?): List<Attachment> {
        if (cameraFrameFile == null || !cameraFrameFile.exists()) return emptyList()
        return try {
            val bytes = cameraFrameFile.readBytes()
            val uploadRes = client.uploadFile(bytes, cameraFrameFile.name, "image/jpeg")
            val serverPath = uploadRes.getOrNull()
            if (!serverPath.isNullOrBlank()) {
                listOf(
                    Attachment(
                        id = "live_cam_${System.currentTimeMillis()}",
                        name = cameraFrameFile.name,
                        mimeType = "image/jpeg",
                        localUri = "file://${cameraFrameFile.absolutePath}",
                        url = serverPath,
                        sizeBytes = bytes.size.toLong()
                    )
                )
            } else {
                android.util.Log.w("MainViewModel", "Live camera upload failed: ${uploadRes.exceptionOrNull()?.message}")
                emptyList()
            }
        } catch (e: Exception) {
            android.util.Log.e("MainViewModel", "Live camera upload exception: ${e.message}", e)
            emptyList()
        }
    }

    fun sendLiveAudioMessage(
        audioFile: java.io.File,
        @Suppress("UNUSED_PARAMETER") prompt: String = "",
        mimeType: String = "audio/mp4",
        cameraFrameFile: java.io.File? = null,
        onStreamingChunk: (String) -> Unit,
        onDone: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        viewModelScope.launch {
            val userMsgId = "live_u_" + System.currentTimeMillis()
            val localAttachments = if (cameraFrameFile != null && cameraFrameFile.exists()) {
                listOf(
                    Attachment(
                        id = "live_cam_${System.currentTimeMillis()}",
                        name = cameraFrameFile.name,
                        mimeType = "image/jpeg",
                        localUri = "file://${cameraFrameFile.absolutePath}",
                        sizeBytes = cameraFrameFile.length()
                    )
                )
            } else emptyList()
            val userMsg = ChatMessage(
                id = userMsgId,
                conversationId = _currentConversationId.value ?: "new",
                role = MessageRole.USER,
                text = "🎤 Распознавание речи...",
                attachments = localAttachments
            )
            _messages.value = _messages.value + userMsg

            try {
                val bytes = audioFile.readBytes()
                if (bytes.size < 3000) {
                    cameraFrameFile?.delete()
                    _messages.value = _messages.value.filterNot { it.id == userMsgId }
                    onError("Запись слишком короткая")
                    return@launch
                }

                // 1. Transcribe audio in a temporary chat that is immediately deleted (GzXR5e),
                //    so the user's real chat stays clean (no live_voice.m4a file attachment or duplicate chat).
                val tRes = client.transcribeAudio(bytes, mimeType)
                val tText = tRes.getOrNull()?.trim().orEmpty()
                val lower = tText.lowercase()
                val looksLikeRefusal = tText.isBlank() ||
                    lower.contains("не прикреплена") ||
                    lower.contains("прикрепите файл") ||
                    lower.contains("пустая аудиозапись") ||
                    lower.contains("нет речи") ||
                    lower.contains("no audio") ||
                    lower.contains("audio file")
                if (looksLikeRefusal) {
                    cameraFrameFile?.delete()
                    _messages.value = _messages.value.filterNot { it.id == userMsgId }
                    onError("Не удалось распознать речь, попробуйте ещё раз")
                    return@launch
                }

                liveUserTranscriptions.add(tText)
                _messages.value = _messages.value.map { m ->
                    if (m.id == userMsgId) m.copy(text = tText) else m
                }

                val uploadedAttachments = uploadLiveCameraFrame(cameraFrameFile)

                // 2. Send clean recognized text (+ optional live camera frame) to the active conversation
                dispatchLiveTextInternal(tText, userMsgId, uploadedAttachments, onStreamingChunk, onDone, onError)
            } catch (e: Exception) {
                cameraFrameFile?.delete()
                _messages.value = _messages.value.filterNot { it.id == userMsgId }
                onError(e.message ?: "Ошибка")
            } finally {
                audioFile.delete()
            }
        }
    }

    /**
     * Sends already-recognized text (from Google S3 Streaming STT) directly into the active conversation,
     * with zero audio upload and zero temporary transcription chat.
     */
    fun sendLiveTextMessage(
        recognizedText: String,
        cameraFrameFile: java.io.File? = null,
        onStreamingChunk: (String) -> Unit,
        onDone: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val cleanText = recognizedText.trim()
        if (cleanText.isBlank()) {
            cameraFrameFile?.delete()
            onError("Пустой текст речи")
            return
        }
        viewModelScope.launch {
            val userMsgId = "live_u_" + System.currentTimeMillis()
            val localAttachments = if (cameraFrameFile != null && cameraFrameFile.exists()) {
                listOf(
                    Attachment(
                        id = "live_cam_${System.currentTimeMillis()}",
                        name = cameraFrameFile.name,
                        mimeType = "image/jpeg",
                        localUri = "file://${cameraFrameFile.absolutePath}",
                        sizeBytes = cameraFrameFile.length()
                    )
                )
            } else emptyList()

            val userMsg = ChatMessage(
                id = userMsgId,
                conversationId = _currentConversationId.value ?: "new",
                role = MessageRole.USER,
                text = cleanText,
                attachments = localAttachments
            )
            _messages.value = _messages.value + userMsg
            liveUserTranscriptions.add(cleanText)
            try {
                val uploadedAttachments = uploadLiveCameraFrame(cameraFrameFile)
                dispatchLiveTextInternal(cleanText, userMsgId, uploadedAttachments, onStreamingChunk, onDone, onError)
            } catch (e: Exception) {
                _messages.value = _messages.value.filterNot { it.id == userMsgId }
                onError(e.message ?: "Ошибка")
            }
        }
    }

    private suspend fun dispatchLiveTextInternal(
        cleanText: String,
        userMsgId: String,
        attachments: List<Attachment> = emptyList(),
        onStreamingChunk: (String) -> Unit,
        onDone: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        var fullResponse = ""
        var modelRespId: String? = null
        var modelChoiceId: String? = null
        // Always use fast Flash model for low-latency Live voice dialogue (avoid slow reasoning models like Neon)
        val liveModelId = GeminiModel.MODEL_FLASH_3_8.id
        var usedWebChannel = false
        if (_useWebChannel.value && attachments.isEmpty() && _currentNotebook.value == null) {
            try {
                webViewBridge.sendMessageStream(
                    conversationId = _currentConversationId.value,
                    prompt = cleanText,
                    modelId = liveModelId,
                    isTaskMode = false
                ).collect { chunk ->
                    usedWebChannel = true
                    if (chunk.conversationId.startsWith("c_") && _currentConversationId.value != chunk.conversationId) {
                        _currentConversationId.value = chunk.conversationId
                    }
                    if (chunk.text.isNotBlank()) {
                        fullResponse = chunk.text
                        onStreamingChunk(fullResponse)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                usedWebChannel = false
            }
        }
        if (!usedWebChannel || fullResponse.isBlank()) {
            client.sendMessageStream(
                conversationId = _currentConversationId.value,
                prompt = cleanText,
                modelId = liveModelId,
                attachments = attachments,
                notebookId = _currentNotebook.value?.id,
                thinkingLevel = "Быстро"
            ).collect { chunk ->
                if (chunk.conversationId.startsWith("c_") && _currentConversationId.value != chunk.conversationId) {
                    _currentConversationId.value = chunk.conversationId
                }
                if (!chunk.responseId.isNullOrBlank()) modelRespId = chunk.responseId
                if (!chunk.choiceId.isNullOrBlank()) modelChoiceId = chunk.choiceId
                if (chunk.text.isNotBlank()) {
                    fullResponse = chunk.text
                    onStreamingChunk(fullResponse)
                }
            }
        }

        if (fullResponse.isBlank()) {
            _messages.value = _messages.value.filterNot { it.id == userMsgId }
            onError("Пустой ответ от Gemini")
            return
        }

        val modelMsg = ChatMessage(
            id = "live_m_" + System.currentTimeMillis(),
            conversationId = _currentConversationId.value ?: "new",
            role = MessageRole.MODEL,
            text = fullResponse,
            responseId = modelRespId,
            choiceId = modelChoiceId
        )
        _messages.value = _messages.value + modelMsg
        refreshConversations()
        onDone(fullResponse)
    }

    /**
     * Edit a previously sent message (text and/or attachments) and regenerate response from parent server turn context.
     */
    fun editMessage(messageId: String, newText: String, newAttachments: List<Attachment>? = null) {
        val list = _messages.value.toMutableList()
        val index = list.indexOfFirst { it.id == messageId }
        if (index >= 0) {
            val prevModelMsg = list.take(index).lastOrNull { it.role == MessageRole.MODEL }
            val parentCtx = if (!prevModelMsg?.responseId.isNullOrBlank()) {
                "${prevModelMsg?.responseId}|${prevModelMsg?.choiceId.orEmpty()}"
            } else null
            val finalAttachments = newAttachments ?: list[index].attachments
            val edited = list[index].copy(text = newText, attachments = finalAttachments)
            val subList = list.subList(0, index + 1).toMutableList()
            subList[index] = edited
            _messages.value = subList
            dispatchToGemini(newText, finalAttachments, parentMessageId = parentCtx)
        }
    }

    /**
     * Regenerates a model reply by re-sending its preceding user message from the parent turn context.
     */
    fun regenerateMessage(modelMessageId: String) {
        val list = _messages.value
        val modelIndex = list.indexOfFirst { it.id == modelMessageId }
        if (modelIndex < 0) return
        val userIndex = list.take(modelIndex).indexOfLast { it.role == MessageRole.USER }
        if (userIndex < 0) return
        val userMsg = list[userIndex]
        val prevModelMsg = list.take(userIndex).lastOrNull { it.role == MessageRole.MODEL }
        val parentCtx = if (!prevModelMsg?.responseId.isNullOrBlank()) {
            "${prevModelMsg?.responseId}|${prevModelMsg?.choiceId.orEmpty()}"
        } else null
        _isLoading.value = true
        _loadingStage.value = null
        _messages.value = list.subList(0, userIndex + 1).toList()
        dispatchToGemini(userMsg.text, userMsg.attachments, parentMessageId = parentCtx)
    }

    /**
     * Multi-device sync: refreshes the conversation list and pulls latest turns for the open chat
     * when returning to the app or after finishing a reply.
     */
    fun syncOnResume() {
        if (!authRepository.hasValidSession()) return
        val now = System.currentTimeMillis()
        val prev = _lastSyncOnResumeMs.get()
        if ((now - prev) < 5_000L) return
        _lastSyncOnResumeMs.set(now)
        refreshConversations()
        val cid = _currentConversationId.value
        if (!_isLoading.value && !cid.isNullOrBlank() && cid.startsWith("c_") && !deletedConversationIds.contains(cid)) {
            val token = activeChatSessionToken.get()
            viewModelScope.launch {
                val res = client.getConversationMessages(cid)
                val synced = res.getOrNull()
                if (!synced.isNullOrEmpty() &&
                    activeChatSessionToken.get() == token &&
                    _currentConversationId.value == cid &&
                    !_isLoading.value
                ) {
                    _messages.value = synced
                }
            }
        }
    }

    /**
     * Branch dialogue into a new chat starting from this message, preserving preceding history.
     */
    fun createBranchInNewChat(message: ChatMessage) {
        val currentList = _messages.value
        val targetIndex = currentList.indexOfFirst { it.id == message.id }
        val historyToCopy = if (targetIndex >= 0) {
            currentList.subList(0, targetIndex + 1)
        } else {
            listOf(message)
        }

        viewModelScope.launch {
            val convoId = _currentConversationId.value ?: return@launch
            val originalTitle = _conversations.value.firstOrNull { it.id == convoId }?.title ?: "Диалог"
            // Local messages carry client-generated ids; KDNZr needs the server turn id (r_...).
            var serverTurnId: String? = message.responseId?.takeIf { it.startsWith("r_") }
            if (serverTurnId == null && message.id.removePrefix("u_").removePrefix("m_").startsWith("r_")) {
                serverTurnId = message.id
            }
            if (serverTurnId == null) {
                val hist = client.getConversationMessages(convoId).getOrNull().orEmpty()
                val pos = if (targetIndex >= 0) targetIndex else hist.lastIndex
                serverTurnId = hist.getOrNull(pos.coerceAtMost(hist.lastIndex))?.id
            }
            val res = client.createBranchInNewChat(convoId, serverTurnId ?: message.id)
            if (res.isSuccess) {
                val returnedConvo = res.getOrThrow()
                val branchTitle = if (returnedConvo.title.isNotBlank() && returnedConvo.title != "Ветвь чата") {
                    returnedConvo.title
                } else {
                    "$originalTitle (ветвь)"
                }
                val branchedConvo = returnedConvo.copy(title = branchTitle)
                _conversations.value = listOf(branchedConvo) + _conversations.value
                _currentConversationId.value = branchedConvo.id
                _messages.value = historyToCopy.map { it.copy(conversationId = branchedConvo.id) }
                refreshConversations()
            } else {
                android.widget.Toast.makeText(
                    getApplication(),
                    res.exceptionOrNull()?.message ?: "Не удалось создать ветвь чата",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun openCanvas(document: CanvasDocument) {
        _activeCanvas.value = document
    }

    fun closeCanvas() {
        _activeCanvas.value = null
    }

    fun logout() {
        activeChatSessionToken.incrementAndGet()
        generationJob?.cancel()
        activeTranscribeJob?.cancel()
        webViewBridge.resetForAccountSwitch()
        clearAttachments()
        authRepository.logout()
        _isLoading.value = false
        _loadingStage.value = null
        isTranscribing.value = false
        _isTaskMode.value = false
        _isCanvasMode.value = false
        _activeCanvas.value = null
        _messages.value = emptyList()
        _conversations.value = emptyList()
        _currentConversationId.value = null
        _currentNotebook.value = null
        _conversationNotebookMap.clear()
        _customConvoTitles.clear()
        _recentlyAttachedNotebookConvos.clear()
        deletedConversationIds.clear()
    }

    override fun onCleared() {
        webViewBridge.resetForAccountSwitch()
        super.onCleared()
    }
}
