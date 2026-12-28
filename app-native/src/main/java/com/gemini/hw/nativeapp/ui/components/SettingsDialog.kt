package com.gemini.hw.nativeapp.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.gemini.hw.nativeapp.audio.TtsEngineMode
import com.gemini.hw.nativeapp.audio.VoiceRecognitionMode
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsDialog(
    ttsEngine: TtsEngineMode,
    onTtsEngineSelected: (TtsEngineMode) -> Unit,
    isTestingVoice: Boolean,
    onTestVoiceClick: () -> Unit,
    voiceMode: VoiceRecognitionMode,
    onVoiceModeSelected: (VoiceRecognitionMode) -> Unit,
    vadPauseMs: Int,
    onVadPauseSelected: (Int) -> Unit,
    voiceDebugEnabled: Boolean,
    onVoiceDebugChanged: (Boolean) -> Unit,
    useWebChannel: Boolean = true,
    onUseWebChannelChanged: (Boolean) -> Unit = {},
    aiStudioApiKey: String = "",
    onAiStudioApiKeyChanged: (String) -> Unit = {},
    aiStudioSttModel: String = "",
    onAiStudioSttModelChanged: (String) -> Unit = {},
    aiStudioLiveModel: String = "",
    onAiStudioLiveModelChanged: (String) -> Unit = {},
    liveDirectAiStudio: Boolean = false,
    onLiveDirectAiStudioChanged: (Boolean) -> Unit = {},
    savedPromptsCount: Int,
    onOpenSavedPrompts: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = { Text("Настройки", fontWeight = FontWeight.SemiBold) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Назад"
                            )
                        }
                    }
                )
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // --- Section 1: Озвучка и голос (TTS) ---
                SettingsSectionHeader(
                    icon = Icons.AutoMirrored.Filled.VolumeUp,
                    title = "Озвучка и голос (Live / Чтение)"
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TtsEngineMode.entries.forEach { engine ->
                        val selected = ttsEngine == engine
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onTtsEngineSelected(engine) }
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = { onTtsEngineSelected(engine) }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = engine.title,
                                        fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        text = engine.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = onTestVoiceClick,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = if (isTestingVoice) Icons.Default.Stop else Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (isTestingVoice) "Остановить проверку" else "Проверить голос")
                    }
                }

                HorizontalDivider()

                // --- Section 2: Голосовой ввод (STT) ---
                SettingsSectionHeader(
                    icon = Icons.Default.Mic,
                    title = "Голосовой ввод и Live-микрофон"
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    VoiceRecognitionMode.entries.forEach { mode ->
                        val selected = voiceMode == mode
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onVoiceModeSelected(mode) }
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = { onVoiceModeSelected(mode) }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = mode.title,
                                        fontWeight = FontWeight.SemiBold,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        text = mode.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Пауза для авто-отправки (Локальный VAD): $vadPauseMs мс",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(400, 600, 900, 1200).forEach { ms ->
                            FilterChip(
                                selected = vadPauseMs == ms,
                                onClick = { onVadPauseSelected(ms) },
                                label = { Text("$ms мс", fontSize = 12.sp) }
                            )
                        }
                    }
                }

                HorizontalDivider()

                // --- Section 3: Библиотека промптов ---
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenSavedPrompts() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Star,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Мои промпты",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (savedPromptsCount > 0) "Сохранено промптов: $savedPromptsCount"
                                else "Управление избранными промптами",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                HorizontalDivider()

                // --- Section 2b: AI Studio (Gemini 4 / 3.8 / 3.5 Live & Translate) ---
                var apiKeyDraft by remember(aiStudioApiKey) { mutableStateOf(aiStudioApiKey) }
                var sttModelDraft by remember(aiStudioSttModel) { mutableStateOf(aiStudioSttModel) }
                var liveModelDraft by remember(aiStudioLiveModel) { mutableStateOf(aiStudioLiveModel) }
                var discoveredSttModels by remember { mutableStateOf<List<String>>(emptyList()) }
                var discoveredLiveModels by remember { mutableStateOf<List<String>>(emptyList()) }
                var discoveryStatus by remember { mutableStateOf<String?>(null) }
                var isDiscovering by remember { mutableStateOf(false) }
                val scope = rememberCoroutineScope()

                SettingsSectionHeader(
                    icon = Icons.Default.Mic,
                    title = "AI Studio (Gemini 4 Live / Translate)"
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = apiKeyDraft,
                            onValueChange = {
                                apiKeyDraft = it
                                onAiStudioApiKeyChanged(it)
                            },
                            label = { Text("API ключ AI Studio (опционально)") },
                            placeholder = { Text("AIza...") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (apiKeyDraft.isBlank()) {
                                        discoveryStatus = "Введите API ключ"
                                        return@OutlinedButton
                                    }
                                    isDiscovering = true
                                    discoveryStatus = "Загрузка списка моделей..."
                                    scope.launch {
                                        val res = com.gemini.hw.nativeapp.audio.AiStudioLiveClient.discoverBidiModels(apiKeyDraft)
                                        isDiscovering = false
                                        if (res.isSuccess) {
                                            val (trList, lvList) = res.getOrThrow()
                                            discoveredSttModels = trList
                                            discoveredLiveModels = lvList
                                            if (trList.isNotEmpty()) {
                                                sttModelDraft = trList.first()
                                                onAiStudioSttModelChanged(trList.first())
                                            }
                                            if (lvList.isNotEmpty()) {
                                                liveModelDraft = lvList.first()
                                                onAiStudioLiveModelChanged(lvList.first())
                                            }
                                            discoveryStatus = "Найдено: ${trList.size} Translate, ${lvList.size} Live"
                                        } else {
                                            discoveryStatus = "Ошибка: ${res.exceptionOrNull()?.message}"
                                        }
                                    }
                                },
                                enabled = !isDiscovering
                            ) {
                                Text(if (isDiscovering) "Проверка..." else "Проверить и загрузить модели", fontSize = 12.sp)
                            }
                        }

                        if (!discoveryStatus.isNullOrBlank()) {
                            Text(
                                text = discoveryStatus!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }

                        OutlinedTextField(
                            value = sttModelDraft,
                            onValueChange = {
                                sttModelDraft = it
                                onAiStudioSttModelChanged(it)
                            },
                            label = { Text("Модель STT (Live Translate)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (discoveredSttModels.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                discoveredSttModels.forEach { m ->
                                    val short = m.removePrefix("models/")
                                    FilterChip(
                                        selected = sttModelDraft == m,
                                        onClick = {
                                            sttModelDraft = m
                                            onAiStudioSttModelChanged(m)
                                        },
                                        label = { Text(short, fontSize = 11.sp, maxLines = 1) }
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = liveModelDraft,
                            onValueChange = {
                                liveModelDraft = it
                                onAiStudioLiveModelChanged(it)
                            },
                            label = { Text("Модель Direct Audio Live") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (discoveredLiveModels.isNotEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                discoveredLiveModels.forEach { m ->
                                    val short = m.removePrefix("models/")
                                    FilterChip(
                                        selected = liveModelDraft == m,
                                        onClick = {
                                            liveModelDraft = m
                                            onAiStudioLiveModelChanged(m)
                                        },
                                        label = { Text(short, fontSize = 11.sp, maxLines = 1) }
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Прямой аудио-Live через AI Studio",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "Вкл: мгновенный живой голос 24 кГц + нативное перебивание (транскрипт сохраняется в чат). Выкл: полноценные развёрнутые ответы аккаунта Gemini.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Switch(
                                checked = liveDirectAiStudio,
                                onCheckedChange = onLiveDirectAiStudioChanged
                            )
                        }
                    }
                }

                HorizontalDivider()

                // --- Section 4: Отладка ---
                SettingsSectionHeader(
                    icon = Icons.Default.BugReport,
                    title = "Диагностика"
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Отладка голоса (WAV + лог)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Показывает RMS/пороги в Live и сохраняет аудио в files/voice_debug/",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = voiceDebugEnabled,
                            onCheckedChange = onVoiceDebugChanged
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Быстрый поток WebChannel",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Стрим ответов и рассуждений через processSession с авто-откатом на StreamGenerate",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = useWebChannel,
                            onCheckedChange = onUseWebChannelChanged
                        )
                    }
                }

                // Network timings & retry log viewer
                var showNetLog by remember { mutableStateOf(false) }
                var netLogText by remember { mutableStateOf("") }
                val netCtx = androidx.compose.ui.platform.LocalContext.current
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Лог сети и таймингов (GeminiPerf)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "HTTP-коды, TTFB, таймауты и ошибки (последние 200)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = {
                                netLogText = com.gemini.hw.core.network.NetworkDebugLog.getFormattedText()
                                showNetLog = !showNetLog
                            }) {
                                Text(if (showNetLog) "Скрыть" else "Открыть")
                            }
                        }
                        if (showNetLog) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = {
                                    netLogText = com.gemini.hw.core.network.NetworkDebugLog.getFormattedText()
                                }) { Text("Обновить") }
                                TextButton(onClick = {
                                    val cm = netCtx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("GeminiPerf", netLogText))
                                    android.widget.Toast.makeText(netCtx, "Лог скопирован", android.widget.Toast.LENGTH_SHORT).show()
                                }) { Text("Копировать") }
                                TextButton(onClick = {
                                    com.gemini.hw.core.network.NetworkDebugLog.clear()
                                    netLogText = ""
                                }) { Text("Очистить") }
                            }
                            Text(
                                text = netLogText.ifBlank { "Лог пуст" },
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun SettingsSectionHeader(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
    }
}
