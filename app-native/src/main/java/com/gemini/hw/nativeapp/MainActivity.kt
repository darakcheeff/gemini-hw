package com.gemini.hw.nativeapp

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Velocity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.gemini.hw.core.model.*
import com.gemini.hw.nativeapp.assistant.AssistantActivity
import com.gemini.hw.nativeapp.audio.TtsManager
import com.gemini.hw.nativeapp.audio.VoiceInputManager
import com.gemini.hw.nativeapp.auth.LoginActivity
import java.io.File
import com.gemini.hw.nativeapp.ui.components.*
import com.gemini.hw.nativeapp.ui.theme.GeminiTheme
import com.gemini.hw.nativeapp.viewmodel.MainViewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private val incomingIntent = mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        incomingIntent.value = intent
        setContent {
            val currentIntent by incomingIntent
            GeminiTheme {
                MainScreen(viewModel, currentIntent) { incomingIntent.value = null }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingIntent.value = intent
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    viewModel: MainViewModel,
    incomingIntent: Intent? = null,
    onIntentConsumed: () -> Unit = {}
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

    val isLoggedIn by viewModel.isLoggedIn.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val activeAccountIndex by viewModel.activeAccountIndex.collectAsState()
    var showAccountSwitcher by remember { mutableStateOf(false) }
    val conversations by viewModel.conversations.collectAsState()
    val currentConvoId by viewModel.currentConversationId.collectAsState()
    val messages by viewModel.messages.collectAsState()
    val models by viewModel.models.collectAsState()
    val selectedModel by viewModel.selectedModel.collectAsState()
    val thinkingLevel by viewModel.thinkingLevel.collectAsState()
    val isRecordingVoice by viewModel.isRecordingVoice.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val activeCanvas by viewModel.activeCanvas.collectAsState()

    val gems by viewModel.gems.collectAsState()
    val notebooks by viewModel.notebooks.collectAsState()
    val sparkTasks by viewModel.sparkTasks.collectAsState()
    val scheduledItems by viewModel.scheduledItems.collectAsState()
    val currentNotebook by viewModel.currentNotebook.collectAsState()
    val savedPrompts by viewModel.savedPrompts.collectAsState()

    var showGemsDialog by remember { mutableStateOf(false) }
    var showNotebooksDialog by remember { mutableStateOf(false) }
    var showCreateNotebookDialog by remember { mutableStateOf(false) }
    var showSparkDialog by remember { mutableStateOf(false) }
    var showScheduledDialog by remember { mutableStateOf(false) }
    var showAddSourceDialog by remember { mutableStateOf(false) }
    var showSavedPromptsDialog by remember { mutableStateOf(false) }
    var notebooksExpanded by remember { mutableStateOf(false) }
    var drawerFilter by remember { mutableStateOf("all") }
    var taskBrowserTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    var expandedThoughtsIds by remember(currentConvoId) { mutableStateOf(emptySet<String>()) }

    taskBrowserTarget?.let { (url, title) ->
        TaskBrowserDialog(
            url = url,
            title = title,
            onDismiss = {
                taskBrowserTarget = null
                viewModel.refreshConversations()
            }
        )
    }

    var selectedConvoForMenu by remember { mutableStateOf<Conversation?>(null) }
    var selectedNotebookChatForMenu by remember { mutableStateOf<Conversation?>(null) }
    var convoToRename by remember { mutableStateOf<Conversation?>(null) }
    var convoToMoveToNotebook by remember { mutableStateOf<Conversation?>(null) }
    var notebookToRename by remember { mutableStateOf<Notebook?>(null) }
    var notebookToDelete by remember { mutableStateOf<Notebook?>(null) }

    androidx.activity.compose.BackHandler(enabled = currentNotebook != null) {
        if (currentConvoId != null || messages.isNotEmpty()) {
            viewModel.closeNotebookChat()
        } else {
            viewModel.closeNotebook()
        }
    }

    var inputText by remember { mutableStateOf("") }
    var isInputFocused by remember { mutableStateOf(false) }
    var clearFocusSignal by remember { mutableIntStateOf(0) }
    var editAttachmentCallback by remember { mutableStateOf<((Attachment) -> Unit)?>(null) }
    val editFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val cb = editAttachmentCallback
        editAttachmentCallback = null
        if (uri != null && cb != null) {
            val att = com.gemini.hw.nativeapp.ui.components.copyUriToCacheAttachment(context, uri)
            if (att != null) cb(att)
        }
    }
    val focusManager = LocalFocusManager.current
    val loadingStage by viewModel.loadingStage.collectAsState()
    val liveAutoDetect by viewModel.liveAutoDetect.collectAsState()
    val isTaskMode by viewModel.isTaskMode.collectAsState()
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current

    // Multi-device sync whenever the app returns to foreground
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.syncOnResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen && isLoggedIn) {
            viewModel.refreshConversations()
            viewModel.refreshGems()
            viewModel.refreshNotebooks()
        }
    }

    val voiceInputManager = remember { com.gemini.hw.nativeapp.audio.VoiceInputManager(context) }
    val voiceMode by viewModel.voiceMode.collectAsState()
    val vadPauseMs by viewModel.vadPauseMs.collectAsState()
    val voiceDebugEnabled by viewModel.voiceDebugEnabled.collectAsState()
    val ttsEngine by viewModel.ttsEngine.collectAsState()
    val useWebChannel by viewModel.useWebChannel.collectAsState()
    val aiStudioApiKey by viewModel.aiStudioApiKey.collectAsState()
    val aiStudioSttModel by viewModel.aiStudioSttModel.collectAsState()
    val aiStudioLiveModel by viewModel.aiStudioLiveModel.collectAsState()
    val liveDirectAiStudio by viewModel.liveDirectAiStudio.collectAsState()
    val dictationAiStudio = remember { com.gemini.hw.nativeapp.audio.AiStudioLiveClient() }
    var showSettingsDialog by remember { mutableStateOf(false) }
    // Inline voice dictation records continuously until the user taps Send (no auto-cut on pause)
    val dictationCapture = remember(voiceDebugEnabled) {
        com.gemini.hw.nativeapp.audio.HybridVoiceCaptureManager(
            context = context,
            pauseSilenceChunks = Int.MAX_VALUE,
            debugEnabled = voiceDebugEnabled
        )
    }
    val dictationS3 = remember { viewModel.createS3StreamingClient() }
    var dictationJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var dictationBaseText by remember { mutableStateOf("") }
    var isVoiceListening by remember { mutableStateOf(false) }
    var voiceAmplitude by remember { mutableFloatStateOf(0f) }
    var voicePartialPreview by remember { mutableStateOf("") }
    var showLiveDialog by remember { mutableStateOf(false) }
    val isTranscribing by viewModel.isTranscribing.collectAsState()
    var isFinalizingVoice by remember { mutableStateOf(false) }

    val sendRecognizedVoicePrompt: (String) -> Unit = { recognized ->
        isFinalizingVoice = false
        val clean = recognized.trim()
        val combined = if (dictationBaseText.isBlank()) clean else "$dictationBaseText $clean".trim()
        val currentAtts = viewModel.pendingAttachments.value.toList()
        dictationBaseText = ""
        voicePartialPreview = ""
        inputText = ""
        if (combined.isNotBlank() || currentAtts.isNotEmpty()) {
            viewModel.sendMessage(combined, attachments = currentAtts)
            viewModel.clearAttachments()
        }
    }

    val cancelVoiceCapture: () -> Unit = {
        isVoiceListening = false
        isFinalizingVoice = false
        voicePartialPreview = ""
        voiceAmplitude = 0f
        dictationS3.stopSession(sendEnd = false)
        dictationAiStudio.stopSession()
        dictationJob?.cancel()
        dictationCapture.stopCapture()
        voiceInputManager.cancelRecording()
    }

    val finishAndSendVoiceCapture: () -> Unit = {
        isVoiceListening = false
        isFinalizingVoice = true
        voiceAmplitude = 0f
        if (voiceMode == com.gemini.hw.nativeapp.audio.VoiceRecognitionMode.AI_STUDIO_LIVE_TRANSLATE && aiStudioApiKey.isNotBlank() && dictationCapture.isActiveCapture) {
            dictationAiStudio.sendActivityEnd()
            dictationJob?.cancel()
            dictationCapture.stopCapture()
            val pending = voicePartialPreview.trim()
            if (pending.isNotBlank()) {
                coroutineScope.launch {
                    kotlinx.coroutines.delay(1500)
                    if (isFinalizingVoice && voicePartialPreview.trim() == pending && pending.isNotBlank()) {
                        dictationAiStudio.stopSession()
                        sendRecognizedVoicePrompt(pending)
                    } else {
                        dictationAiStudio.stopSession()
                        isFinalizingVoice = false
                    }
                }
            } else {
                coroutineScope.launch {
                    kotlinx.coroutines.delay(2000)
                    dictationAiStudio.stopSession()
                    isFinalizingVoice = false
                }
            }
        } else if (voiceMode == com.gemini.hw.nativeapp.audio.VoiceRecognitionMode.GOOGLE_S3_STREAMING && dictationCapture.isActiveCapture) {
            dictationS3.finishAudioInput()
            dictationJob?.cancel()
            dictationCapture.stopCapture()
            val pending = voicePartialPreview.trim()
            if (pending.isNotBlank()) {
                // Safety net: if S3 final doesn't arrive within 1.5s, send the last partial cleanly
                coroutineScope.launch {
                    kotlinx.coroutines.delay(1500)
                    if (isFinalizingVoice && voicePartialPreview.trim() == pending && pending.isNotBlank()) {
                        sendRecognizedVoicePrompt(pending)
                    } else {
                        isFinalizingVoice = false
                    }
                }
            } else {
                coroutineScope.launch {
                    kotlinx.coroutines.delay(2000)
                    isFinalizingVoice = false
                }
            }
        } else if (dictationCapture.isActiveCapture) {
            dictationJob?.cancel()
            val wavFile = dictationCapture.stopAndFlushWav()
            if (wavFile != null) {
                viewModel.transcribeVoiceAudio(
                    file = wavFile,
                    mimeType = "audio/wav",
                    onResult = { recognized -> sendRecognizedVoicePrompt(recognized) },
                    onError = { err ->
                        isFinalizingVoice = false
                        Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                    }
                )
            } else {
                isFinalizingVoice = false
            }
        } else {
            val audioFile = voiceInputManager.stopRecording()
            if (audioFile != null) {
                viewModel.transcribeVoiceAudio(
                    file = audioFile,
                    onResult = { recognized -> sendRecognizedVoicePrompt(recognized) },
                    onError = { err ->
                        isFinalizingVoice = false
                        Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                    }
                )
            } else {
                isFinalizingVoice = false
            }
        }
    }

    val ttsManager = remember {
        val app = context.applicationContext as GeminiApp
        TtsManager(context, app.geminiWebClient)
    }
    val speakingMsgId by ttsManager.speakingMessageId.collectAsState()

    DisposableEffect(Unit) {
        onDispose {
            dictationJob?.cancel()
            dictationS3.stopSession(sendEnd = false)
            dictationAiStudio.stopSession()
            dictationCapture.stopCapture()
            voiceInputManager.cancelRecording()
            ttsManager.destroy()
        }
    }

    val isCanvasMode by viewModel.isCanvasMode.collectAsState()
    var selectedTool by remember { mutableStateOf<String?>(null) }
    val pendingAttachments by viewModel.pendingAttachments.collectAsState()
    var showAttachmentMenu by remember { mutableStateOf(false) }
    var googlePickerMode by remember { mutableStateOf<GooglePickerMode?>(null) }

    // Camera launcher + runtime permission check (required on Android 10 when CAMERA permission is in manifest)
    var tempCameraUri by remember { mutableStateOf<Uri?>(null) }
    var showMultiCameraDialog by remember { mutableStateOf(false) }
    var showLogoutConfirmDialog by remember { mutableStateOf(false) }
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        if (success && tempCameraUri != null) {
            viewModel.addAttachment(
                Attachment(
                    id = "att_${System.currentTimeMillis()}",
                    name = "Камера_${System.currentTimeMillis()}.jpg",
                    mimeType = "image/jpeg",
                    localUri = tempCameraUri.toString()
                )
            )
            Toast.makeText(context, "Фото прикреплено", Toast.LENGTH_SHORT).show()
        }
    }
    val launchSystemCamera: () -> Unit = {
        try {
            val photoFile = File(context.cacheDir, "camera/photo_${System.currentTimeMillis()}.jpg").apply {
                parentFile?.mkdirs()
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                photoFile
            )
            tempCameraUri = uri
            cameraLauncher.launch(uri)
        } catch (e: Exception) {
            Toast.makeText(context, "Ошибка запуска камеры: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
    val launchAttachCamera: () -> Unit = {
        showMultiCameraDialog = true
    }
    if (showMultiCameraDialog) {
        com.gemini.hw.nativeapp.ui.components.MultiPhotoCameraDialog(
            onDismiss = { showMultiCameraDialog = false },
            onPhotosConfirmed = { photos ->
                showMultiCameraDialog = false
                photos.forEach { viewModel.addAttachment(it) }
                Toast.makeText(context, "Прикреплено фото: ${photos.size}", Toast.LENGTH_SHORT).show()
            },
            onOpenSystemCamera = { launchSystemCamera() }
        )
    }

    // Strict per-chat isolation: destroy & reset ALL transient UI/voice/attachment state when switching chats
    LaunchedEffect(currentConvoId) {
        cancelVoiceCapture()
        inputText = ""
        selectedTool = null
        dictationBaseText = ""
        voicePartialPreview = ""
        isFinalizingVoice = false
        tempCameraUri = null
        editAttachmentCallback = null
        isInputFocused = false
        clearFocusSignal++
    }
    val attachCameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchAttachCamera()
        } else {
            Toast.makeText(context, "Нет разрешения на доступ к камере", Toast.LENGTH_SHORT).show()
        }
    }

    // Gallery / Photos launcher
    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        uris.forEach { uri ->
            val name = "Фото_${System.currentTimeMillis()}.jpg"
            val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
            viewModel.addAttachment(
                Attachment(
                    id = "att_${System.currentTimeMillis()}_${uri.hashCode()}",
                    name = name,
                    mimeType = mime,
                    localUri = uri.toString()
                )
            )
        }
    }

    // Documents / Google Drive launcher
    val documentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        uris.forEach { uri ->
            var fileName = "Документ"
            try {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && cursor.moveToFirst()) {
                        fileName = cursor.getString(nameIndex)
                    }
                }
            } catch (_: Exception) {}
            val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
            viewModel.addAttachment(
                Attachment(
                    id = "att_${System.currentTimeMillis()}_${uri.hashCode()}",
                    name = fileName,
                    mimeType = mime,
                    localUri = uri.toString()
                )
            )
        }
    }

    fun pickLatestScreenshot() {
        try {
            val projection = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.DATE_ADDED
            )
            val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol)
                    val uri = android.content.ContentUris.withAppendedId(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
                    val mime = context.contentResolver.getType(uri) ?: "image/jpeg"
                    viewModel.addAttachment(
                        Attachment(
                            id = "att_${System.currentTimeMillis()}",
                            name = name,
                            mimeType = mime,
                            localUri = uri.toString()
                        )
                    )
                    Toast.makeText(context, "Скриншот прикреплен: $name", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "Скриншоты не найдены", Toast.LENGTH_SHORT).show()
                }
            }
        } catch (e: Exception) {
            Toast.makeText(context, "Ошибка доступа к скриншотам: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    val screenshotPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pickLatestScreenshot()
        } else {
            Toast.makeText(context, "Нужно разрешение на доступ к фото для скриншотов", Toast.LENGTH_SHORT).show()
        }
    }

    fun requestScreenshotWithPermission() {
        val perm = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            android.Manifest.permission.READ_MEDIA_IMAGES
        } else {
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        }
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(context, perm) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            pickLatestScreenshot()
        } else {
            screenshotPermissionLauncher.launch(perm)
        }
    }

    LaunchedEffect(incomingIntent) {
        val actIntent = incomingIntent ?: return@LaunchedEffect
        val assistQuery = actIntent.getStringExtra(AssistantActivity.EXTRA_ASSISTANT_QUERY)
        val assistImageUri = actIntent.getStringExtra(AssistantActivity.EXTRA_ASSISTANT_IMAGE_URI)
        val targetNbId = actIntent.getStringExtra("extra_notebook_id")
        if (!assistQuery.isNullOrBlank()) {
            val atts = if (!assistImageUri.isNullOrBlank()) {
                listOf(
                    Attachment(
                        id = "att_assist_${System.currentTimeMillis()}",
                        name = "Скриншот экрана.jpg",
                        mimeType = "image/jpeg",
                        localUri = assistImageUri
                    )
                )
            } else emptyList()
            if (!targetNbId.isNullOrBlank()) {
                val nb = notebooks.firstOrNull { it.id == targetNbId || it.id.endsWith(targetNbId) }
                    ?: Notebook(id = targetNbId, title = "Блокнот")
                viewModel.startChatInNotebook(nb, assistQuery)
            } else {
                viewModel.sendMessage(assistQuery, atts)
            }
            onIntentConsumed()
        } else if (actIntent.action == Intent.ACTION_SEND) {
            val text = actIntent.getStringExtra(Intent.EXTRA_TEXT)
            val uri = actIntent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            val atts = if (uri != null) {
                listOf(
                    Attachment(
                        id = "att_share_${System.currentTimeMillis()}",
                        name = "Вложение",
                        mimeType = actIntent.type ?: "application/octet-stream",
                        localUri = uri.toString()
                    )
                )
            } else emptyList()
            if (!text.isNullOrBlank() || atts.isNotEmpty()) {
                viewModel.sendMessage(text ?: "Посмотри прикрепленный файл", atts)
            }
            onIntentConsumed()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            Toast.makeText(context, "Разрешение на запись звука получено", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "Требуется разрешение на запись звука", Toast.LENGTH_SHORT).show()
        }
    }

    val loginLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.loadInitialData()
        }
    }

    LaunchedEffect(isLoggedIn) {
        if (!isLoggedIn) {
            loginLauncher.launch(Intent(context, LoginActivity::class.java))
        }
    }

    if (!isLoggedIn) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp)
            ) {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(64.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(24.dp))
                Text(
                    "Google Gemini",
                    style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    "Для синхронизации ваших чатов, блокнотов и загрузки актуальных моделей (Pro, Argon, Flash) требуется вход в аккаунт Google.",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(32.dp))
                Button(
                    onClick = { loginLauncher.launch(Intent(context, LoginActivity::class.java)) },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Text("Войти через Google", fontSize = 16.sp)
                }
            }
        }
        return
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.width(308.dp)) {
                Spacer(modifier = Modifier.height(12.dp))

                // Single-line Header: Account switcher on the left, "New chat" button on the right
                val activeAccount = accounts.firstOrNull { it.index == activeAccountIndex }
                    ?: accounts.firstOrNull()
                val displayName = activeAccount?.name?.ifBlank { "Аккаунт #${activeAccountIndex + 1}" }
                    ?: "Google Аккаунт"
                val displayEmail = activeAccount?.email ?: "Переключить аккаунт"

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                viewModel.refreshAccounts()
                                showAccountSwitcher = true
                            }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!activeAccount?.photoUrl.isNullOrBlank()) {
                            coil.compose.AsyncImage(
                                model = activeAccount?.photoUrl,
                                contentDescription = displayName,
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                            )
                        } else {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer)
                            ) {
                                Text(
                                    text = displayName.take(1).uppercase(),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Icon(
                                    Icons.Default.ArrowDropDown,
                                    contentDescription = "Сменить аккаунт",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Text(
                                text = displayEmail,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(6.dp))

                    FilledTonalButton(
                        onClick = {
                            viewModel.startNewChat()
                            coroutineScope.launch { drawerState.close() }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "Новый чат",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Новый", fontSize = 12.sp, maxLines = 1)
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(4.dp))

                // --- Недавние (Чаты и Задачи) Section ---
                LazyColumn(modifier = Modifier.weight(1f)) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                if (isLoggedIn) "Недавние" else "История чатов (требуется вход)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (isLoggedIn && conversations.any { it.isTask }) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    listOf("all" to "Все", "chats" to "Чаты", "tasks" to "Задачи").forEach { (key, label) ->
                                        val selected = drawerFilter == key
                                        Surface(
                                            onClick = { drawerFilter = key },
                                            shape = RoundedCornerShape(12.dp),
                                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
                                        ) {
                                            Text(
                                                text = label,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val filteredConvos = when (drawerFilter) {
                        "chats" -> conversations.filter { !it.isTask }
                        "tasks" -> conversations.filter { it.isTask }
                        else -> conversations
                    }

                    if (filteredConvos.isEmpty()) {
                        item {
                            Text(
                                if (isLoggedIn) "Чатов пока нет" else "Войдите в аккаунт для загрузки истории",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                            )
                        }
                    } else {
                        items(filteredConvos) { convo ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 2.dp)
                                    .clip(RoundedCornerShape(24.dp))
                                    .background(
                                        if (convo.id == currentConvoId && currentNotebook == null) MaterialTheme.colorScheme.secondaryContainer
                                        else Color.Transparent
                                    )
                                    .combinedClickable(
                                        onClick = {
                                            viewModel.selectConversation(convo.id)
                                            coroutineScope.launch { drawerState.close() }
                                        },
                                        onLongClick = {
                                            selectedConvoForMenu = convo
                                        }
                                    )
                                    .padding(horizontal = 16.dp, vertical = 12.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    if (convo.isTask) {
                                        Icon(
                                            Icons.Default.Bolt,
                                            contentDescription = "Задача",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                    }
                                    Text(
                                        convo.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (convo.id == currentConvoId && currentNotebook == null) MaterialTheme.colorScheme.onSecondaryContainer
                                        else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (convo.isUnread) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // --- Блокноты Section (placed BELOW chat list, right ABOVE "Мои промпты", collapsed by default) ---
                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { notebooksExpanded = !notebooksExpanded }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.AutoMirrored.Filled.MenuBook,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            if (notebooks.isNotEmpty()) "Блокноты (${notebooks.size})" else "Блокноты",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            if (notebooksExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (notebooksExpanded) "Свернуть блокноты" else "Развернуть блокноты",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = {
                            coroutineScope.launch { drawerState.close() }
                            showCreateNotebookDialog = true
                        },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "Новый блокнот",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                AnimatedVisibility(visible = notebooksExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 4.dp)
                    ) {
                        notebooks.forEach { nb ->
                            var showItemMenu by remember { mutableStateOf(false) }
                            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 1.dp)) {
                                NavigationDrawerItem(
                                    label = { Text(nb.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    icon = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                    badge = {
                                        IconButton(
                                            onClick = { showItemMenu = true },
                                            modifier = Modifier.size(24.dp)
                                        ) {
                                            Icon(Icons.Default.MoreVert, contentDescription = "Меню", modifier = Modifier.size(16.dp))
                                        }
                                    },
                                    selected = currentNotebook?.id == nb.id,
                                    onClick = {
                                        coroutineScope.launch { drawerState.close() }
                                        viewModel.openNotebook(nb)
                                    }
                                )
                                DropdownMenu(
                                    expanded = showItemMenu,
                                    onDismissRequest = { showItemMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Переименовать") },
                                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                        onClick = {
                                            showItemMenu = false
                                            notebookToRename = nb
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                        onClick = {
                                            showItemMenu = false
                                            notebookToDelete = nb
                                        }
                                    )
                                }
                            }
                        }
                        NavigationDrawerItem(
                            label = { Text("Все блокноты") },
                            icon = { Icon(Icons.Default.MoreVert, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            selected = false,
                            onClick = {
                                coroutineScope.launch { drawerState.close() }
                                showNotebooksDialog = true
                            },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 1.dp)
                        )
                    }
                }

                HorizontalDivider()
                NavigationDrawerItem(
                    label = { Text(if (savedPrompts.isNotEmpty()) "Мои промпты (${savedPrompts.size})" else "Мои промпты") },
                    icon = { Icon(Icons.Default.Star, contentDescription = null) },
                    selected = false,
                    onClick = {
                        coroutineScope.launch { drawerState.close() }
                        showSavedPromptsDialog = true
                    }
                )
                NavigationDrawerItem(
                    label = { Text("Настройки") },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    selected = false,
                    onClick = {
                        coroutineScope.launch { drawerState.close() }
                        showSettingsDialog = true
                    }
                )
                if (isLoggedIn) {
                    NavigationDrawerItem(
                        label = { Text("Выйти из аккаунта") },
                        icon = { Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null) },
                        selected = false,
                        onClick = {
                            coroutineScope.launch { drawerState.close() }
                            showLogoutConfirmDialog = true
                        }
                    )
                } else {
                    NavigationDrawerItem(
                        label = { Text("Войти через Google") },
                        icon = { Icon(Icons.Default.Login, contentDescription = null) },
                        selected = false,
                        onClick = {
                            coroutineScope.launch { drawerState.close() }
                            loginLauncher.launch(Intent(context, LoginActivity::class.java))
                        }
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        if (currentNotebook != null) {
                            val activeChatTitle = conversations.firstOrNull { it.id == currentConvoId }?.title
                            Text(
                                if (currentConvoId != null && !activeChatTitle.isNullOrBlank()) activeChatTitle else currentNotebook!!.title,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            ModelSelectorDropdown(
                                models = models,
                                selectedModel = selectedModel,
                                onModelSelected = { viewModel.selectModel(it) },
                                thinkingLevel = thinkingLevel,
                                onThinkingLevelSelected = { viewModel.setThinkingLevel(it) }
                            )
                        }
                    },
                    navigationIcon = {
                        if (currentNotebook != null) {
                            IconButton(onClick = {
                                if (currentConvoId != null || messages.isNotEmpty()) {
                                    viewModel.closeNotebookChat()
                                } else {
                                    viewModel.closeNotebook()
                                }
                            }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                            }
                        } else {
                            val hasUnread = conversations.any { it.isUnread }
                            IconButton(onClick = { coroutineScope.launch { drawerState.open() } }) {
                                Box {
                                    Icon(Icons.Default.Menu, contentDescription = "Меню")
                                    if (hasUnread) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary)
                                        )
                                    }
                                }
                            }
                        }
                    },
                    actions = {
                        val activeConvo = conversations.firstOrNull { it.id == currentConvoId }
                            ?: (if (messages.isNotEmpty() || currentConvoId != null) Conversation(
                                id = currentConvoId ?: "",
                                title = messages.firstOrNull { it.role == MessageRole.USER }?.text?.take(30) ?: "Диалог"
                            ) else null)

                        if (activeConvo != null && (currentConvoId != null || messages.isNotEmpty())) {
                            var showTopBarConvoMenu by remember { mutableStateOf(false) }
                            Box {
                                IconButton(onClick = { showTopBarConvoMenu = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Действия с чатом")
                                }
                                DropdownMenu(
                                    expanded = showTopBarConvoMenu,
                                    onDismissRequest = { showTopBarConvoMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Поделиться") },
                                        leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                        onClick = {
                                            showTopBarConvoMenu = false
                                            val title = activeConvo.title
                                            val convoId = currentConvoId ?: activeConvo.id
                                            val url = if (convoId.isNotBlank() && !convoId.startsWith("new")) "\nhttps://gemini.google.com/app/$convoId" else ""
                                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                                putExtra(Intent.EXTRA_TEXT, "Диалог: $title$url")
                                                type = "text/plain"
                                            }
                                            context.startActivity(Intent.createChooser(sendIntent, "Поделиться диалогом"))
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Переименовать") },
                                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                        onClick = {
                                            showTopBarConvoMenu = false
                                            convoToRename = activeConvo
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                        onClick = {
                                            showTopBarConvoMenu = false
                                            val convoId = currentConvoId ?: activeConvo.id
                                            if (convoId.isNotBlank() && !convoId.startsWith("new")) {
                                                viewModel.deleteConversation(convoId)
                                            } else if (currentNotebook != null) {
                                                viewModel.closeNotebookChat()
                                            } else {
                                                viewModel.startNewChat()
                                            }
                                        }
                                    )
                                }
                            }
                        }

                        IconButton(onClick = { viewModel.toggleCanvasMode() }) {
                            Icon(
                                Icons.Default.SpaceDashboard,
                                contentDescription = "Режим Canvas",
                                tint = if (isCanvasMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (currentNotebook == null) {
                            IconButton(onClick = { viewModel.startNewChat() }) {
                                Icon(Icons.Default.Add, contentDescription = "Новый чат")
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            }
        ) { paddingValues ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .background(MaterialTheme.colorScheme.background)
            ) {
                if (currentNotebook != null && currentConvoId == null && messages.isEmpty()) {
                    val notebookConvosMap by viewModel.notebookConversations.collectAsState()
                    val isRefreshingNb by viewModel.isRefreshingNotebook.collectAsState()
                    val notebookConvos = notebookConvosMap[currentNotebook!!.id]
                        ?: viewModel.getNotebookConversations(currentNotebook!!.id)

                    NotebookView(
                        notebook = currentNotebook!!,
                        conversations = notebookConvos,
                        models = models,
                        selectedModel = selectedModel,
                        thinkingLevel = thinkingLevel,
                        isLoading = isLoading,
                        isTranscribing = isTranscribing,
                        isRefreshing = isRefreshingNb,
                        onRefresh = { viewModel.loadNotebookConversations(currentNotebook!!.id) },
                        onRenameNotebook = { newTitle -> viewModel.renameNotebook(currentNotebook!!.id, newTitle) },
                        onDeleteNotebook = { viewModel.deleteNotebook(currentNotebook!!.id) },
                        onModelSelected = { viewModel.selectModel(it) },
                        onThinkingLevelSelected = { viewModel.setThinkingLevel(it) },
                        onSelectConversation = { convoId ->
                            viewModel.openNotebookChat(currentNotebook!!, convoId)
                        },
                        onConversationLongClick = { convo ->
                            selectedNotebookChatForMenu = convo
                        },
                        onSendMessage = { prompt ->
                            viewModel.startChatInNotebook(currentNotebook!!, prompt)
                        },
                        onTranscribeVoice = { file, onResult, onError ->
                            viewModel.transcribeVoiceAudio(file, onResult, onError)
                        },
                        onAddSourcesClick = {
                            showAddSourceDialog = true
                        }
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize()
                    ) {


                // Messages list (ALWAYS accessible) with floating collapse-thoughts button overlay
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .pointerInput(Unit) {
                            detectTapGestures(onTap = {
                                focusManager.clearFocus()
                                clearFocusSignal++
                            })
                        }
                ) {
                key(currentConvoId ?: "__new__") {
                val listState = rememberLazyListState()
                LaunchedEffect(messages.size) {
                    if (messages.isNotEmpty()) {
                        val total = listState.layoutInfo.totalItemsCount
                        if (total > 0) {
                            listState.animateScrollToItem(total - 1, scrollOffset = Int.MAX_VALUE)
                        }
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (messages.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 80.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        Icons.Default.AutoAwesome,
                                        contentDescription = null,
                                        modifier = Modifier.size(48.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Text(
                                        "С чего начнем?",
                                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(modifier = Modifier.height(24.dp))
                                    Surface(
                                        shape = RoundedCornerShape(24.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Surface(
                                                onClick = { viewModel.setTaskMode(false) },
                                                shape = RoundedCornerShape(20.dp),
                                                color = if (!isTaskMode) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                                modifier = Modifier.height(40.dp)
                                            ) {
                                                Box(
                                                    contentAlignment = Alignment.Center,
                                                    modifier = Modifier.padding(horizontal = 20.dp)
                                                ) {
                                                    Text(
                                                        text = "Чат",
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = if (!isTaskMode) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Surface(
                                                onClick = { viewModel.setTaskMode(true) },
                                                shape = RoundedCornerShape(20.dp),
                                                color = if (isTaskMode) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                                                modifier = Modifier.height(40.dp)
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.Center,
                                                    modifier = Modifier.padding(horizontal = 18.dp)
                                                ) {
                                                    Icon(
                                                        Icons.Default.Bolt,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text(
                                                        text = "Задача",
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        val activeTaskConvo = conversations.firstOrNull { it.id == currentConvoId && it.isTask }
                        if (activeTaskConvo != null) {
                            item(key = "task_banner_${activeTaskConvo.id}") {
                                Surface(
                                    onClick = {
                                        val cleanId = activeTaskConvo.id.removePrefix("c_")
                                        taskBrowserTarget = "https://gemini.google.com/app/$cleanId" to activeTaskConvo.title
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.Bolt,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = activeTaskConvo.taskSummary ?: "Задача в режиме браузера",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Icon(
                                            Icons.Default.OpenInNew,
                                            contentDescription = "Открыть браузер задачи",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                        items(messages, key = { it.id }) { msg ->
                            val isPromptSaved = msg.role == MessageRole.USER && savedPrompts.any { it.text.trim() == msg.text.trim() }
                            MessageBubble(
                                message = msg,
                                onEdit = { newText -> viewModel.editMessage(msg.id, newText) },
                                onEditWithAttachments = { newText, newAtts ->
                                    viewModel.editMessage(msg.id, newText, newAtts)
                                },
                                onPickAttachmentForEdit = { cb ->
                                    editAttachmentCallback = cb
                                    editFilePickerLauncher.launch(arrayOf("*/*"))
                                },
                                onRegenerate = if (msg.role == MessageRole.MODEL) {
                                    { if (!isLoading) viewModel.regenerateMessage(msg.id) }
                                } else null,
                                onAskGeminiQuote = { quote ->
                                    val quotedBlock = quote.lines().joinToString("\n") { "> $it" }
                                    inputText = if (inputText.isBlank()) "$quotedBlock\n\n" else "$inputText\n\n$quotedBlock\n\n"
                                    Toast.makeText(context, "Цитата добавлена в поле ввода", Toast.LENGTH_SHORT).show()
                                },
                                onBranch = { viewModel.createBranchInNewChat(msg) },
                                onOpenCanvas = { doc -> viewModel.openCanvas(doc) },
                                speakingMessageId = speakingMsgId,
                                onToggleTts = { m -> ttsManager.speak(m.id, m.text) },
                                thoughtsExpanded = msg.id in expandedThoughtsIds,
                                onToggleThoughts = {
                                    expandedThoughtsIds = if (msg.id in expandedThoughtsIds) {
                                        expandedThoughtsIds - msg.id
                                    } else {
                                        expandedThoughtsIds + msg.id
                                    }
                                },
                                isPromptSaved = isPromptSaved,
                                onToggleSavePrompt = if (msg.role == MessageRole.USER) {
                                    {
                                        val added = viewModel.toggleSavedPrompt(msg.text)
                                        Toast.makeText(
                                            context,
                                            if (added) "Сохранено в «Мои промпты»" else "Удалено из «Мои промпты»",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                } else null,
                                onSendOption = { query ->
                                    if (!isLoading && query.isNotBlank()) {
                                        viewModel.sendMessage(query, emptyList())
                                    }
                                }
                            )
                        }
                        val showLiveStatusRow = isFinalizingVoice || isTranscribing ||
                            (isLoading && messages.lastOrNull()?.role != MessageRole.MODEL)
                        if (showLiveStatusRow) {
                            item(key = "__live_thinking_timer__") {
                                var elapsedSec by remember { mutableIntStateOf(0) }
                                LaunchedEffect(isLoading, isTranscribing, isFinalizingVoice) {
                                    elapsedSec = 0
                                    while (isLoading || isTranscribing || isFinalizingVoice) {
                                        kotlinx.coroutines.delay(1000)
                                        elapsedSec++
                                    }
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = when {
                                            isFinalizingVoice || isTranscribing -> "Распознавание речи..."
                                            !loadingStage.isNullOrBlank() -> loadingStage!!
                                            elapsedSec > 0 -> "${selectedModel?.shortName ?: "Gemini"} думает... ${elapsedSec} с"
                                            else -> "${selectedModel?.shortName ?: "Gemini"} думает..."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
                }

                    // Floating round button on top of the screen to collapse expanded thoughts from anywhere
                    if (expandedThoughtsIds.isNotEmpty()) {
                        Surface(
                            onClick = { expandedThoughtsIds = emptySet() },
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.94f),
                            shadowElevation = 6.dp,
                            tonalElevation = 4.dp,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 16.dp, bottom = 14.dp)
                                .size(52.dp)
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                                modifier = Modifier.fillMaxSize()
                            ) {
                                Icon(
                                    Icons.Default.KeyboardArrowUp,
                                    contentDescription = "Свернуть рассуждения",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(22.dp)
                                )
                                Text(
                                    text = "Свернуть",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // Bottom Input Bar (ALWAYS active)
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 2.dp
                ) {
                    Column {
                        // Active tool & pending attachments preview bar
                        if (pendingAttachments.isNotEmpty() || selectedTool != null || isCanvasMode) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp)
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val activeToolLabel = selectedTool ?: if (isCanvasMode) "Canvas" else null
                                if (activeToolLabel != null) {
                                    InputChip(
                                        selected = true,
                                        onClick = {
                                            selectedTool = null
                                            viewModel.setCanvasMode(false)
                                        },
                                        label = { Text(activeToolLabel, fontSize = 12.sp) },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = when (activeToolLabel) {
                                                    "Создание изображений" -> Icons.Default.Image
                                                    "Создание видео" -> Icons.Default.Movie
                                                    "Создание музыки" -> Icons.Default.MusicNote
                                                    "Canvas" -> Icons.Default.DashboardCustomize
                                                    "Deep Research" -> Icons.Default.Science
                                                    "Обучение" -> Icons.Default.School
                                                    else -> Icons.Default.AutoAwesome
                                                },
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        },
                                        trailingIcon = {
                                            Icon(
                                                Icons.Default.Close,
                                                contentDescription = "Отключить режим",
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    )
                                }
                                pendingAttachments.forEach { att ->
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier.height(36.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                if (att.mimeType.startsWith("image/")) Icons.Default.Image else Icons.Default.InsertDriveFile,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = att.name.take(18),
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1
                                            )
                                            IconButton(
                                                onClick = { viewModel.removeAttachment(att.id) },
                                                modifier = Modifier.size(20.dp)
                                            ) {
                                                Icon(
                                                    Icons.Default.Close,
                                                    contentDescription = "Удалить",
                                                    modifier = Modifier.size(14.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        val showVoiceButtons = (!isInputFocused && inputText.isBlank()) || isVoiceListening
                        if (isVoiceListening) {
                            // Official Gemini-style inline voice recording pill: [ + ] · ||||||| · [ ⏹ ] [ ↑ ]
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                if (voicePartialPreview.isNotBlank()) {
                                    Text(
                                        text = voicePartialPreview,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 4.dp)
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(28.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(38.dp)
                                                .clip(CircleShape)
                                                .clickable { showAttachmentMenu = true }
                                        ) {
                                            Icon(
                                                Icons.Default.Add,
                                                contentDescription = "Прикрепить файл",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }

                                        // 9 reactive animated voice equalizer bars
                                        val barMultipliers = listOf(0.28f, 0.45f, 0.70f, 0.90f, 1.0f, 0.85f, 0.65f, 0.42f, 0.25f)
                                        val smoothAmp by animateFloatAsState(
                                            targetValue = voiceAmplitude.coerceIn(0.08f, 1f),
                                            animationSpec = tween(durationMillis = 90),
                                            label = "voiceBarAmp"
                                        )
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(32.dp)
                                                .padding(horizontal = 12.dp),
                                            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            barMultipliers.forEach { mult ->
                                                val barH = (5f + 23f * smoothAmp * mult).dp
                                                Box(
                                                    modifier = Modifier
                                                        .width(3.dp)
                                                        .height(barH)
                                                        .clip(RoundedCornerShape(2.dp))
                                                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f))
                                                )
                                            }
                                        }

                                        // Stop / Cancel button [ ⏹ ]
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(38.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
                                                .clickable { cancelVoiceCapture() }
                                        ) {
                                            Icon(
                                                Icons.Default.Stop,
                                                contentDescription = "Отменить запись",
                                                tint = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }

                                        Spacer(modifier = Modifier.width(8.dp))

                                        // Blue Send immediately button [ ↑ ]
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(38.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary)
                                                .clickable { finishAndSendVoiceCapture() }
                                        ) {
                                            Icon(
                                                Icons.Default.ArrowUpward,
                                                contentDescription = "Отправить голосовое",
                                                tint = Color.White,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        } else Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                                    .clickable { showAttachmentMenu = true }
                            ) {
                                Icon(
                                    Icons.Default.Add,
                                    contentDescription = "Прикрепить файл",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            key(currentConvoId ?: "__new__") {
                            com.gemini.hw.nativeapp.ui.components.RichContentTextField(
                                value = inputText,
                                onValueChange = { inputText = it },
                                placeholder = when {
                                    isTranscribing -> "Распознавание речи..."
                                    isTaskMode -> "Опишите задачу"
                                    else -> "Спросить Gemini"
                                },
                                onAttachmentReceived = { attachment ->
                                    viewModel.addAttachment(attachment)
                                    val label = if (attachment.mimeType.startsWith("image/")) "Изображение вставлено" else "Файл вставлен: ${attachment.name}"
                                    Toast.makeText(context, label, Toast.LENGTH_SHORT).show()
                                },
                                onFocusChange = { isInputFocused = it },
                                maxLines = 4,
                                clearFocusSignal = clearFocusSignal,
                                modifier = Modifier.weight(1f)
                            )
                            }

                            AnimatedVisibility(visible = showVoiceButtons) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Spacer(modifier = Modifier.width(6.dp))

                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
                                            .clickable {
                                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                                    if (!isTranscribing) {
                                                        focusManager.clearFocus()
                                                        clearFocusSignal++
                                                        dictationBaseText = inputText.trim()
                                                        voicePartialPreview = ""
                                                        if (voiceMode == com.gemini.hw.nativeapp.audio.VoiceRecognitionMode.AI_STUDIO_LIVE_TRANSLATE && aiStudioApiKey.isNotBlank()) {
                                                            val ok = dictationAiStudio.startSttSession(
                                                                apiKey = aiStudioApiKey,
                                                                modelName = aiStudioSttModel,
                                                                languageCode = "ru",
                                                                onPartial = { partial ->
                                                                    voicePartialPreview = partial
                                                                    inputText = if (dictationBaseText.isBlank()) partial else "$dictationBaseText $partial".trim()
                                                                },
                                                                onFinal = { finalText ->
                                                                    isVoiceListening = false
                                                                    voiceAmplitude = 0f
                                                                    dictationJob?.cancel()
                                                                    dictationCapture.stopCapture()
                                                                    dictationAiStudio.stopSession()
                                                                    sendRecognizedVoicePrompt(finalText)
                                                                },
                                                                onError = { err ->
                                                                    dictationAiStudio.stopSession()
                                                                    Toast.makeText(context, "AI Studio STT: $err", Toast.LENGTH_SHORT).show()
                                                                }
                                                            )
                                                            if (ok && dictationCapture.startCapture { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }) {
                                                                isVoiceListening = true
                                                                dictationJob?.cancel()
                                                                dictationJob = coroutineScope.launch {
                                                                    launch {
                                                                        dictationCapture.waveformRmsFlow.collect { amp -> voiceAmplitude = amp }
                                                                    }
                                                                    launch {
                                                                        dictationCapture.audioChunkFlow.collect { pcm ->
                                                                            if (isVoiceListening) dictationAiStudio.sendPcmChunk(pcm)
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        } else if (voiceMode == com.gemini.hw.nativeapp.audio.VoiceRecognitionMode.GOOGLE_S3_STREAMING) {
                                                            val s3Ok = dictationS3.startSession(
                                                                language = "ru",
                                                                onPartialResult = { partial ->
                                                                    voicePartialPreview = partial
                                                                },
                                                                onFinalResult = { finalText ->
                                                                    isVoiceListening = false
                                                                    voiceAmplitude = 0f
                                                                    dictationJob?.cancel()
                                                                    dictationCapture.stopCapture()
                                                                    sendRecognizedVoicePrompt(finalText)
                                                                },
                                                                onEndOfSpeech = {
                                                                    dictationS3.finishAudioInput()
                                                                },
                                                                onError = { err ->
                                                                    cancelVoiceCapture()
                                                                    Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                                                }
                                                            )
                                                            if (s3Ok && dictationCapture.startCapture { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }) {
                                                                isVoiceListening = true
                                                                dictationJob = coroutineScope.launch {
                                                                    val rmsJob = launch {
                                                                        dictationCapture.waveformRmsFlow.collect { amp ->
                                                                            voiceAmplitude = amp
                                                                        }
                                                                    }
                                                                    try {
                                                                        dictationCapture.audioChunkFlow.collect { pcm ->
                                                                            dictationS3.sendPcmChunk(pcm)
                                                                        }
                                                                    } finally {
                                                                        rmsJob.cancel()
                                                                    }
                                                                }
                                                            } else {
                                                                dictationS3.stopSession(sendEnd = false)
                                                                val started = voiceInputManager.startRecording { err ->
                                                                    Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                                                }
                                                                if (started) isVoiceListening = true
                                                            }
                                                        } else {
                                                            // Manual stop & send for inline dictation: keep recording until user taps Send button
                                                            if (dictationCapture.startCapture { err -> Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }) {
                                                                isVoiceListening = true
                                                                dictationJob = coroutineScope.launch {
                                                                    dictationCapture.waveformRmsFlow.collect { amp ->
                                                                        voiceAmplitude = amp
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                } else {
                                                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                                }
                                            }
                                    ) {
                                        Icon(
                                            Icons.Default.Mic,
                                            contentDescription = "Голосовой ввод",
                                            tint = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(6.dp))

                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surfaceVariant)
                                            .clickable {
                                                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                                    showLiveDialog = true
                                                } else {
                                                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                                }
                                            }
                                    ) {
                                        Icon(
                                            Icons.Default.GraphicEq,
                                            contentDescription = "Gemini Live",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            val canSend = inputText.isNotBlank() || pendingAttachments.isNotEmpty()
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isLoading || canSend) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.surfaceVariant
                                    )
                                    .clickable(enabled = isLoading || canSend) {
                                        if (isLoading) {
                                            viewModel.stopGeneration()
                                        } else if (canSend) {
                                            val rawText = inputText.trim()
                                            val toolPrefix = when (selectedTool) {
                                                "Создание изображений" -> "Сгенерируй изображение: "
                                                "Создание видео" -> "Сгенерируй видео: "
                                                "Создание музыки" -> "Создай музыку: "
                                                "Deep Research" -> "Проведи глубокое исследование (Deep Research): "
                                                "Обучение" -> "Объясни пошагово в режиме обучения: "
                                                else -> ""
                                            }
                                            val textToSend = if (toolPrefix.isNotEmpty() && rawText.isNotBlank()) {
                                                "$toolPrefix$rawText"
                                            } else rawText
                                            val attsToSend = pendingAttachments
                                            inputText = ""
                                            selectedTool = null
                                            focusManager.clearFocus()
                                            clearFocusSignal++
                                            viewModel.clearAttachments()
                                            viewModel.sendMessage(textToSend, attsToSend)
                                        }
                                    }
                            ) {
                                Icon(
                                    imageVector = if (isLoading) Icons.Default.Stop else Icons.AutoMirrored.Filled.Send,
                                    contentDescription = if (isLoading) "Остановить генерацию" else "Отправить",
                                    tint = if (isLoading || canSend) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
        }
    }

    if (showAttachmentMenu) {
        ModalBottomSheet(
            onDismissRequest = { showAttachmentMenu = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp)
            ) {
                // Top horizontal scrollable row of round dark buttons (Brave Gemini style)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    @Composable
                    fun QuickActionCircle(
                        icon: androidx.compose.ui.graphics.vector.ImageVector,
                        label: String,
                        onClick: () -> Unit
                    ) {
                        Surface(
                            onClick = onClick,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                            modifier = Modifier.size(84.dp)
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                                modifier = Modifier.fillMaxSize().padding(6.dp)
                            ) {
                                Icon(
                                    icon,
                                    contentDescription = label,
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    QuickActionCircle(Icons.Default.PhotoCamera, "Камера") {
                        showAttachmentMenu = false
                        val granted = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.CAMERA
                        ) == PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            launchAttachCamera()
                        } else {
                            attachCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                        }
                    }

                    QuickActionCircle(Icons.Default.PhotoLibrary, "Галерея") {
                        showAttachmentMenu = false
                        galleryLauncher.launch("image/*")
                    }

                    // Official multicolor Google Photos icon tile
                    Surface(
                        onClick = {
                            showAttachmentMenu = false
                            googlePickerMode = GooglePickerMode.PHOTOS
                        },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier.size(84.dp)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxSize().padding(6.dp)
                        ) {
                            GooglePhotosIcon(Modifier.size(26.dp))
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "G.Фото",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    QuickActionCircle(Icons.Default.AttachFile, "Файлы") {
                        showAttachmentMenu = false
                        documentLauncher.launch(arrayOf("*/*"))
                    }

                    // Official multicolor Google Drive icon tile
                    Surface(
                        onClick = {
                            showAttachmentMenu = false
                            googlePickerMode = GooglePickerMode.DRIVE
                        },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier.size(84.dp)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxSize().padding(6.dp)
                        ) {
                            GoogleDriveIcon(Modifier.size(26.dp))
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Диск",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    QuickActionCircle(Icons.Default.Star, "Промпты") {
                        showAttachmentMenu = false
                        showSavedPromptsDialog = true
                    }

                    QuickActionCircle(Icons.Default.Screenshot, "Скрин") {
                        showAttachmentMenu = false
                        requestScreenshotWithPermission()
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Tools list matching gemini.google.com
                val tools = listOf(
                    Triple("Создание изображений", Icons.Default.Image, false),
                    Triple("Создание видео", Icons.Default.Movie, false),
                    Triple("Создание музыки", Icons.Default.MusicNote, false),
                    Triple("Canvas", Icons.Default.DashboardCustomize, true),
                    Triple("Deep Research", Icons.Default.Science, false),
                    Triple("Обучение", Icons.Default.School, false)
                )

                tools.forEach { (title, icon, isCanvasTool) ->
                    val isSelected = if (isCanvasTool) isCanvasMode else selectedTool == title
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (isCanvasTool) {
                                    val next = !isCanvasMode
                                    viewModel.setCanvasMode(next)
                                    selectedTool = if (next) "Canvas" else null
                                } else {
                                    viewModel.setCanvasMode(false)
                                    selectedTool = if (selectedTool == title) null else title
                                }
                                showAttachmentMenu = false
                            }
                            .padding(horizontal = 24.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            icon,
                            contentDescription = null,
                            tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(16.dp))
                        Text(
                            text = title,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSelected) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = "Выбрано",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    googlePickerMode?.let { mode ->
        GoogleDrivePickerDialog(
            mode = mode,
            accountIndex = activeAccountIndex,
            onFilePicked = { picked ->
                val finalName = viewModel.attachCloudReference(
                    fileId = picked.id,
                    name = picked.name,
                    isPhotos = picked.source == GooglePickerMode.PHOTOS,
                    pageUrl = picked.url,
                    previewUrl = picked.directImageUrl,
                    mimeType = picked.mimeType,
                    sizeBytes = picked.sizeBytes
                )
                Toast.makeText(context, "Прикреплено: $finalName", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { googlePickerMode = null }
        )
    }

    if (showAccountSwitcher) {
        AlertDialog(
            onDismissRequest = { showAccountSwitcher = false },
            title = { Text("Аккаунты Google") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (accounts.isEmpty()) {
                        Text(
                            "Активен аккаунт /u/$activeAccountIndex",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        accounts.forEach { acc ->
                            val isSelected = acc.index == activeAccountIndex
                            Surface(
                                onClick = {
                                    showAccountSwitcher = false
                                    coroutineScope.launch { drawerState.close() }
                                    viewModel.switchAccount(acc.index)
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                        else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (!acc.photoUrl.isNullOrBlank()) {
                                        coil.compose.AsyncImage(
                                            model = acc.photoUrl,
                                            contentDescription = acc.name,
                                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                            modifier = Modifier.size(36.dp).clip(CircleShape)
                                        )
                                    } else {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary)
                                        ) {
                                            Text(
                                                acc.name.take(1).uppercase(),
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            acc.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            acc.email,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (isSelected) {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = "Активен",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    TextButton(
                        onClick = {
                            showAccountSwitcher = false
                            val intent = Intent(context, LoginActivity::class.java).apply {
                                putExtra(LoginActivity.EXTRA_ADD_ACCOUNT, true)
                            }
                            loginLauncher.launch(intent)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Добавить аккаунт Google")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAccountSwitcher = false }) {
                    Text("Закрыть")
                }
            }
        )
    }

    if (showSavedPromptsDialog) {
        SavedPromptsDialog(
            prompts = savedPrompts,
            onSelectPrompt = { selectedText ->
                inputText = if (inputText.isBlank()) selectedText else "$inputText\n$selectedText"
            },
            onAddPrompt = { text -> viewModel.addSavedPrompt(text) },
            onDeletePrompt = { id -> viewModel.deleteSavedPrompt(id) },
            onMovePrompt = { from, to -> viewModel.moveSavedPrompt(from, to) },
            onDismiss = { showSavedPromptsDialog = false }
        )
    }

    activeCanvas?.let { doc ->
        CanvasDialog(
            document = doc,
            onDismiss = { viewModel.closeCanvas() },
            onSave = { updated ->
                viewModel.reviseCanvasDocument(
                    doc,
                    "💾 Сохранены правки в «${doc.title.ifBlank { "документ" }}»",
                    "Обнови документ «${doc.title}»:\n\n$updated"
                )
            },
            onRevisionPrompt = { displayPrompt, fullServerPrompt ->
                viewModel.reviseCanvasDocument(doc, displayPrompt, fullServerPrompt)
            }
        )
    }

    if (showLogoutConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutConfirmDialog = false },
            title = { Text("Выйти из аккаунта?") },
            text = { Text("Текущая сессия Google будет завершена. Потребуется войти заново.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLogoutConfirmDialog = false
                        viewModel.logout()
                    }
                ) {
                    Text("Выйти", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutConfirmDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    if (showLiveDialog) {
        com.gemini.hw.nativeapp.ui.components.GeminiLiveDialog(
            onDismiss = { showLiveDialog = false },
            viewModel = viewModel,
            ttsManager = ttsManager,
            voiceInputManager = voiceInputManager
        )
    }

    if (showSettingsDialog) {
        com.gemini.hw.nativeapp.ui.components.SettingsDialog(
            ttsEngine = ttsEngine,
            onTtsEngineSelected = { viewModel.setTtsEngine(it) },
            isTestingVoice = speakingMsgId == "__settings_voice_test__",
            onTestVoiceClick = {
                ttsManager.speak(
                    "__settings_voice_test__",
                    "Привет! Это проверка голоса Gemini. Так я буду отвечать тебе в режиме Live."
                )
            },
            voiceMode = voiceMode,
            onVoiceModeSelected = { viewModel.setVoiceMode(it) },
            vadPauseMs = vadPauseMs,
            onVadPauseSelected = { viewModel.setVadPauseMs(it) },
            voiceDebugEnabled = voiceDebugEnabled,
            onVoiceDebugChanged = { viewModel.setVoiceDebugEnabled(it) },
            useWebChannel = useWebChannel,
            onUseWebChannelChanged = { viewModel.setUseWebChannel(it) },
            aiStudioApiKey = aiStudioApiKey,
            onAiStudioApiKeyChanged = { viewModel.setAiStudioApiKey(it) },
            aiStudioSttModel = aiStudioSttModel,
            onAiStudioSttModelChanged = { viewModel.setAiStudioSttModel(it) },
            aiStudioLiveModel = aiStudioLiveModel,
            onAiStudioLiveModelChanged = { viewModel.setAiStudioLiveModel(it) },
            liveDirectAiStudio = liveDirectAiStudio,
            onLiveDirectAiStudioChanged = { viewModel.setLiveDirectAiStudio(it) },
            savedPromptsCount = savedPrompts.size,
            onOpenSavedPrompts = {
                showSettingsDialog = false
                showSavedPromptsDialog = true
            },
            onDismiss = {
                if (speakingMsgId == "__settings_voice_test__") {
                    ttsManager.stop()
                }
                showSettingsDialog = false
            }
        )
    }

    if (showGemsDialog) {
        GemsDialog(
            gems = gems,
            onSelectGem = { gem ->
                viewModel.selectGem(gem)
            },
            onDismiss = { showGemsDialog = false }
        )
    }

    if (showNotebooksDialog) {
        NotebooksDialog(
            notebooks = notebooks,
            onAddNotebook = { title, content -> viewModel.addNotebook(title, content) },
            onRemoveNotebook = { id -> viewModel.deleteNotebook(id) },
            onRenameNotebook = { id, newTitle -> viewModel.renameNotebook(id, newTitle) },
            onSelectNotebook = { nb ->
                viewModel.openNotebook(nb)
                showNotebooksDialog = false
            },
            onDismiss = { showNotebooksDialog = false }
        )
    }

    if (showCreateNotebookDialog) {
        var createTitle by remember { mutableStateOf("") }
        var createContent by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateNotebookDialog = false },
            title = { Text("Новый блокнот") },
            text = {
                Column {
                    OutlinedTextField(
                        value = createTitle,
                        onValueChange = { createTitle = it },
                        label = { Text("Название блокнота") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = createContent,
                        onValueChange = { createContent = it },
                        label = { Text("Заметки (необязательно)") },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp),
                        maxLines = 4
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (createTitle.isNotBlank()) {
                            viewModel.addNotebook(createTitle.trim(), createContent.trim())
                            showCreateNotebookDialog = false
                        }
                    }
                ) {
                    Text("Создать")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateNotebookDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    if (showSparkDialog) {
        SparkDialog(
            tasks = sparkTasks,
            onDismiss = { showSparkDialog = false }
        )
    }

    if (showScheduledDialog) {
        ScheduledDialog(
            items = scheduledItems,
            onDismiss = { showScheduledDialog = false }
        )
    }

    selectedConvoForMenu?.let { convo ->
        ChatActionMenuDialog(
            conversation = convo,
            onDismiss = { selectedConvoForMenu = null },
            onShare = {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    putExtra(Intent.EXTRA_TEXT, "Диалог: ${convo.title}\nhttps://gemini.google.com/app/${convo.id}")
                    type = "text/plain"
                }
                val shareIntent = Intent.createChooser(sendIntent, "Поделиться диалогом")
                context.startActivity(shareIntent)
            },
            onRename = {
                convoToRename = convo
            },
            onMoveToNotebook = {
                convoToMoveToNotebook = convo
            },
            onDelete = {
                viewModel.deleteConversation(convo.id)
            }
        )
    }

    selectedNotebookChatForMenu?.let { convo ->
        val nbId = currentNotebook?.id ?: convo.notebookId ?: ""
        NotebookChatActionMenuDialog(
            conversation = convo,
            onDismiss = { selectedNotebookChatForMenu = null },
            onMoveToOtherNotebook = {
                convoToMoveToNotebook = convo
            },
            onRemoveFromNotebook = {
                viewModel.removeConversationFromNotebook(convo.id, nbId)
            },
            onRename = {
                convoToRename = convo
            },
            onDelete = {
                viewModel.deleteConversation(convo.id)
            }
        )
    }

    convoToRename?.let { convo ->
        RenameDialog(
            initialTitle = convo.title,
            onDismiss = { convoToRename = null },
            onConfirm = { newTitle ->
                viewModel.renameConversation(convo.id, newTitle)
            }
        )
    }

    convoToMoveToNotebook?.let { convo ->
        SelectNotebookDialog(
            notebooks = notebooks,
            currentNotebookId = convo.notebookId,
            onDismiss = { convoToMoveToNotebook = null },
            onNotebookSelected = { targetNb ->
                viewModel.moveConversationToNotebook(convo.id, targetNb.id)
            }
        )
    }

    if (showAddSourceDialog && currentNotebook != null) {
        AddSourceDialog(
            notebookTitle = currentNotebook!!.title,
            onDismiss = { showAddSourceDialog = false },
            onAddSource = { text ->
                viewModel.addSourceToCurrentNotebook(text)
                Toast.makeText(context, "Источник добавлен в блокнот", Toast.LENGTH_SHORT).show()
            }
        )
    }

    notebookToRename?.let { nb ->
        RenameDialog(
            initialTitle = nb.title,
            onDismiss = { notebookToRename = null },
            onConfirm = { newTitle ->
                viewModel.renameNotebook(nb.id, newTitle)
                notebookToRename = null
            }
        )
    }

    notebookToDelete?.let { nb ->
        AlertDialog(
            onDismissRequest = { notebookToDelete = null },
            title = { Text("Удалить блокнот?") },
            text = { Text("Вы действительно хотите удалить блокнот «${nb.title}»?") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteNotebook(nb.id)
                        notebookToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { notebookToDelete = null }) {
                    Text("Отмена")
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NotebookView(
    notebook: Notebook,
    conversations: List<Conversation>,
    models: List<GeminiModel>,
    selectedModel: GeminiModel?,
    thinkingLevel: String,
    isLoading: Boolean,
    isTranscribing: Boolean = false,
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    onRenameNotebook: (String) -> Unit = {},
    onDeleteNotebook: () -> Unit = {},
    onModelSelected: (GeminiModel) -> Unit,
    onThinkingLevelSelected: (String) -> Unit,
    onSelectConversation: (String) -> Unit,
    onConversationLongClick: (Conversation) -> Unit,
    onSendMessage: (String) -> Unit,
    onTranscribeVoice: (java.io.File, (String) -> Unit, (String) -> Unit) -> Unit = { _, _, _ -> },
    onAddSourcesClick: () -> Unit
) {
    var inputText by remember { mutableStateOf("") }
    var isInputFocused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    var showModelMenu by remember { mutableStateOf(false) }
    var showNotebookMenu by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val voiceInputManager = remember { VoiceInputManager(context) }
    var isListeningVoice by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            voiceInputManager.cancelRecording()
        }
    }

    if (showRenameDialog) {
        RenameDialog(
            initialTitle = notebook.title,
            onDismiss = { showRenameDialog = false },
            onConfirm = { newTitle ->
                onRenameNotebook(newTitle)
            }
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Удалить блокнот?") },
            text = { Text("Вы действительно хотите удалить блокнот «${notebook.title}»?") },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteDialog = false
                        onDeleteNotebook()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    val emoji = remember(notebook.title) {
        val lower = notebook.title.lowercase()
        when {
            lower.contains("китай") || lower.contains("тур") || lower.contains("поезд") || lower.contains("путеш") -> "🗺️"
            lower.contains("вайб") || lower.contains("код") || lower.contains("dev") -> "💻"
            lower.contains("идеи") || lower.contains("taobao") || lower.contains("шоп") -> "🛍️"
            lower.contains("контент") || lower.contains("медиа") -> "📝"
            else -> "📓"
        }
    }

    var pullDistance by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val maxPullPx = with(density) { 100.dp.toPx() }
    val triggerPx = with(density) { 60.dp.toPx() }

    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (pullDistance > 0 && available.y < 0) {
                    val consumed = available.y.coerceAtLeast(-pullDistance)
                    pullDistance += consumed
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (source == NestedScrollSource.Drag && available.y > 0) {
                    val newDist = (pullDistance + available.y * 0.5f).coerceAtMost(maxPullPx)
                    val diff = newDist - pullDistance
                    pullDistance = newDist
                    return Offset(0f, diff)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pullDistance >= triggerPx) {
                    onRefresh()
                }
                pullDistance = 0f
                return Velocity.Zero
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(nestedScrollConnection)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            if (isRefreshing || pullDistance > 0f) {
                LinearProgressIndicator(
                    progress = { if (isRefreshing) 0.7f else (pullDistance / triggerPx).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(4.dp))
            }

            // --- Top Row: Emoji, Title and Action Buttons ---
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Text(
                        text = emoji,
                        fontSize = 28.sp,
                        modifier = Modifier.padding(end = 10.dp)
                    )
                    Text(
                        text = notebook.title,
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 24.sp
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Обновить блокнот", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    Surface(
                        onClick = onAddSourcesClick,
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                "Источники",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(4.dp))

                    Box {
                        IconButton(
                            onClick = { showNotebookMenu = true },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.MoreVert, contentDescription = "Меню блокнота")
                        }

                        DropdownMenu(
                            expanded = showNotebookMenu,
                            onDismissRequest = { showNotebookMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Обновить") },
                                leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                                onClick = {
                                    showNotebookMenu = false
                                    onRefresh()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Переименовать") },
                                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                onClick = {
                                    showNotebookMenu = false
                                    showRenameDialog = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                                leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    showNotebookMenu = false
                                    showDeleteDialog = true
                                }
                            )
                        }
                    }
                }
            }

        // --- Search / Input Pill Container (matching 3.png) ---
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onAddSourcesClick,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        Icons.Default.Add,
                        contentDescription = "Прикрепить",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.width(4.dp))

                BasicTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                    decorationBox = { innerTextField ->
                        if (inputText.isEmpty()) {
                            Text(
                                when {
                                    isListeningVoice -> "Говорите..."
                                    isTranscribing -> "Распознавание речи..."
                                    else -> "Спросить Gemini"
                                },
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        }
                        innerTextField()
                    }
                )

                Spacer(modifier = Modifier.width(4.dp))

                // Model selector badge inside pill
                Box {
                    Surface(
                        onClick = { showModelMenu = true },
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 8.dp)
                        ) {
                            Text(
                                text = selectedModel?.shortName?.ifBlank { selectedModel.displayName } ?: "Flash",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                Icons.Default.ArrowDropDown,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = showModelMenu,
                        onDismissRequest = { showModelMenu = false }
                    ) {
                        models.forEach { model ->
                            DropdownMenuItem(
                                text = { Text(model.displayName) },
                                onClick = {
                                    onModelSelected(model)
                                    showModelMenu = false
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(4.dp))

                IconButton(
                    onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            if (isListeningVoice) {
                                isListeningVoice = false
                                val file = voiceInputManager.stopRecording()
                                if (file != null) {
                                    onTranscribeVoice(
                                        file,
                                        { recognized ->
                                            if (recognized.isNotBlank()) {
                                                inputText = if (inputText.isBlank()) recognized else "$inputText $recognized"
                                            }
                                        },
                                        { err ->
                                            Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                }
                            } else if (!isTranscribing) {
                                val ok = voiceInputManager.startRecording { err ->
                                    Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                }
                                if (ok) isListeningVoice = true
                            }
                        } else {
                            Toast.makeText(context, "Требуется разрешение на запись звука", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        if (isListeningVoice) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = "Голосовой ввод",
                        tint = if (isListeningVoice) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                IconButton(
                    onClick = {
                        if (inputText.isNotBlank() && !isLoading) {
                            val text = inputText
                            inputText = ""
                            onSendMessage(text)
                        }
                    },
                    enabled = inputText.isNotBlank() && !isLoading,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            if (inputText.isNotBlank() && !isLoading) MaterialTheme.colorScheme.primary
                            else Color.Transparent
                        )
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Отправить",
                        tint = if (inputText.isNotBlank() && !isLoading) Color.White else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // --- "Предыдущие чаты" Section ---
        Text(
            text = "Предыдущие чаты",
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            ),
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.padding(vertical = 8.dp)
        )

        if (conversations.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 32.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "В этом блокноте еще нет чатов.\nЗадайте вопрос выше, чтобы начать диалог.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth()
            ) {
                items(conversations) { convo ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectConversation(convo.id) }
                            .padding(vertical = 8.dp, horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = convo.title,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        val dt = convo.dateText
                        if (!dt.isNullOrBlank()) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = dt,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        }
                        IconButton(
                            onClick = { onConversationLongClick(convo) },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = "Опции",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        thickness = 0.5.dp
                    )
                }
            }
        }
    }
}
}

@Composable
fun ChatActionMenuDialog(
    conversation: Conversation,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onRename: () -> Unit,
    onMoveToNotebook: () -> Unit,
    onDelete: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                conversation.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                ListItem(
                    headlineContent = { Text("Поделиться") },
                    leadingContent = { Icon(Icons.Default.Share, contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDismiss()
                        onShare()
                    }
                )
                ListItem(
                    headlineContent = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                    leadingContent = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    modifier = Modifier.clickable {
                        onDismiss()
                        onDelete()
                    }
                )
                ListItem(
                    headlineContent = { Text("Переименовать") },
                    leadingContent = { Icon(Icons.Default.Edit, contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDismiss()
                        onRename()
                    }
                )
                ListItem(
                    headlineContent = { Text("Переместить в блокнот") },
                    leadingContent = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDismiss()
                        onMoveToNotebook()
                    }
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}

@Composable
fun NotebookChatActionMenuDialog(
    conversation: Conversation,
    onDismiss: () -> Unit,
    onMoveToOtherNotebook: () -> Unit,
    onRemoveFromNotebook: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                conversation.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                ListItem(
                    headlineContent = { Text("Перенести в другой блокнот") },
                    leadingContent = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDismiss()
                        onMoveToOtherNotebook()
                    }
                )
                ListItem(
                    headlineContent = { Text("Удалить из блокнота") },
                    leadingContent = { Icon(Icons.Default.Close, contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDismiss()
                        onRemoveFromNotebook()
                    }
                )
                ListItem(
                    headlineContent = { Text("Переименовать") },
                    leadingContent = { Icon(Icons.Default.Edit, contentDescription = null) },
                    modifier = Modifier.clickable {
                        onDismiss()
                        onRename()
                    }
                )
                ListItem(
                    headlineContent = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                    leadingContent = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    modifier = Modifier.clickable {
                        onDismiss()
                        onDelete()
                    }
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}

@Composable
fun SelectNotebookDialog(
    notebooks: List<Notebook>,
    currentNotebookId: String? = null,
    onDismiss: () -> Unit,
    onNotebookSelected: (Notebook) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Выберите блокнот") },
        text = {
            if (notebooks.isEmpty()) {
                Text("Нет доступных блокнотов")
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    items(notebooks) { nb ->
                        ListItem(
                            headlineContent = { Text(nb.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingContent = { Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null) },
                            modifier = Modifier.clickable {
                                onDismiss()
                                onNotebookSelected(nb)
                            }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}

@Composable
fun RenameDialog(
    initialTitle: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var title by remember { mutableStateOf(initialTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Переименовать") },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Название") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(onClick = {
                if (title.isNotBlank()) {
                    onConfirm(title.trim())
                    onDismiss()
                }
            }) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}

@Composable
fun AddSourceDialog(
    notebookTitle: String,
    onDismiss: () -> Unit,
    onAddSource: (String) -> Unit
) {
    var sourceText by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Добавить источники") },
        text = {
            Column {
                Text(
                    "Блокнот: $notebookTitle",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    "Поддерживаются файлы Google Диска, документы, ссылки и заметки.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = sourceText,
                    onValueChange = { sourceText = it },
                    label = { Text("Текст заметки или ссылка") },
                    placeholder = { Text("Введите содержание источника...") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 100.dp),
                    maxLines = 5
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                if (sourceText.isNotBlank()) {
                    onAddSource(sourceText.trim())
                    onDismiss()
                }
            }) {
                Text("Добавить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}
