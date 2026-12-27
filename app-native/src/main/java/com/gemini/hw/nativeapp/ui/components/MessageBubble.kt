package com.gemini.hw.nativeapp.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.gemini.hw.core.model.Attachment
import com.gemini.hw.core.model.CanvasDocument
import com.gemini.hw.core.model.ChatMessage
import com.gemini.hw.core.model.MessageRole
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun MessageBubble(
    message: ChatMessage,
    onEdit: (String) -> Unit,
    onBranch: () -> Unit,
    onOpenCanvas: (CanvasDocument) -> Unit,
    speakingMessageId: String? = null,
    onToggleTts: ((ChatMessage) -> Unit)? = null,
    thoughtsExpanded: Boolean = false,
    onToggleThoughts: (() -> Unit)? = null,
    isPromptSaved: Boolean = false,
    onToggleSavePrompt: (() -> Unit)? = null,
    onSendOption: ((String) -> Unit)? = null,
    onRegenerate: (() -> Unit)? = null,
    onAskGeminiQuote: ((String) -> Unit)? = null,
    onEditWithAttachments: ((String, List<Attachment>) -> Unit)? = null,
    onPickAttachmentForEdit: (((Attachment) -> Unit) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isEditing by remember(message.id) { mutableStateOf(false) }
    var editText by remember(message.id, message.text) { mutableStateOf(message.text) }
    var editAttachments by remember(message.id, message.attachments) { mutableStateOf(message.attachments) }
    var localShowThoughts by remember(message.id) { mutableStateOf(false) }
    val showThoughts = if (onToggleThoughts != null) thoughtsExpanded else localShowThoughts
    var activeVideoFile by remember { mutableStateOf<Pair<File, Attachment>?>(null) }
    var loadingVideoId by remember { mutableStateOf<String?>(null) }
    var activeImageAtt by remember { mutableStateOf<Attachment?>(null) }

    val isUser = message.role == MessageRole.USER

    activeVideoFile?.let { (file, att) ->
        VideoPlayerDialog(
            videoFile = file,
            title = att.name,
            downloadUrl = att.downloadUrl ?: att.url,
            onDismiss = { activeVideoFile = null }
        )
    }

    activeImageAtt?.let { att ->
        val model: Any? = att.url ?: att.localUri
        if (model != null) {
            FullscreenImageDialog(
                imageModel = model,
                title = att.name,
                downloadUrl = att.downloadUrl ?: att.url,
                onDismiss = { activeImageAtt = null }
            )
        }
    }
    val bubbleColor = if (isUser) {
        MaterialTheme.colorScheme.surfaceVariant
    } else {
        MaterialTheme.colorScheme.surface
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        Box(
            modifier = Modifier
                .then(if (isUser) Modifier.widthIn(max = 320.dp) else Modifier.fillMaxWidth())
                .clip(RoundedCornerShape(12.dp))
                .background(bubbleColor)
                .padding(12.dp)
        ) {
            Column {
                if (isEditing) {
                    if (editAttachments.isNotEmpty() || onPickAttachmentForEdit != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            editAttachments.forEach { att ->
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                                    modifier = Modifier.height(32.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = att.name,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.widthIn(max = 120.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = "Удалить вложение",
                                            modifier = Modifier
                                                .size(14.dp)
                                                .clickable { editAttachments = editAttachments.filter { it.id != att.id } }
                                        )
                                    }
                                }
                            }
                            if (onPickAttachmentForEdit != null) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                                    modifier = Modifier
                                        .height(32.dp)
                                        .clickable {
                                            onPickAttachmentForEdit { newAtt ->
                                                editAttachments = editAttachments + newAtt
                                            }
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.Add,
                                            contentDescription = "Добавить вложение",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(2.dp))
                                        Text(
                                            "Файл",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = editText,
                        onValueChange = { editText = it },
                        modifier = Modifier.fillMaxWidth(),
                        maxLines = 6
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = {
                            isEditing = false
                            editText = message.text
                            editAttachments = message.attachments
                        }) {
                            Text("Отмена")
                        }
                        Button(onClick = {
                            isEditing = false
                            if (onEditWithAttachments != null) {
                                onEditWithAttachments(editText, editAttachments)
                            } else {
                                onEdit(editText)
                            }
                        }) {
                            Text("Сохранить")
                        }
                    }
                } else {
                    // Parse <ElicitationsGroup> interactive option buttons if present in model reply
                    val parsedElicitations = remember(message.text, isUser) {
                        if (!isUser) parseElicitations(message.text) else ParsedElicitationResult(message.text, null, emptyList())
                    }

                    // Rich formatted markdown text
                    if (parsedElicitations.cleanText.isNotBlank()) {
                        MarkdownText(
                            text = parsedElicitations.cleanText,
                            color = MaterialTheme.colorScheme.onSurface,
                            isUser = isUser,
                            onOpenCanvas = { code, lang ->
                                onOpenCanvas(
                                    CanvasDocument(
                                        id = "canvas_${message.id}",
                                        title = "Код (${lang.ifBlank { "snippet" }})",
                                        content = code,
                                        language = lang
                                    )
                                )
                            },
                            onAskGeminiQuote = onAskGeminiQuote
                        )
                    }

                    // Interactive follow-up option buttons (<ElicitationsGroup>)
                    if (parsedElicitations.options.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        if (!parsedElicitations.groupMessage.isNullOrBlank()) {
                            Text(
                                text = parsedElicitations.groupMessage,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 6.dp)
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            parsedElicitations.options.forEach { option ->
                                Surface(
                                    onClick = { onSendOption?.invoke(option.query) },
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = option.label,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Icon(
                                            Icons.Default.ChevronRight,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Attachments (User uploaded images/files are collapsed by default with an expand toggle;
                    // Model generated images & Veo videos remain expanded)
                    if (message.attachments.isNotEmpty()) {
                        var userAttachmentsExpanded by remember(message.id) { mutableStateOf(!isUser) }
                        if (isUser) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Surface(
                                onClick = { userAttachmentsExpanded = !userAttachmentsExpanded },
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.AttachFile,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (message.attachments.size == 1) {
                                            "Вложение: ${message.attachments.first().name}"
                                        } else {
                                            "Вложения (${message.attachments.size})"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Icon(
                                        imageVector = if (userAttachmentsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                        contentDescription = if (userAttachmentsExpanded) "Свернуть вложения" else "Развернуть вложения",
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        AnimatedVisibility(visible = userAttachmentsExpanded) {
                            Column {
                                message.attachments.forEach { attachment ->
                        Spacer(modifier = Modifier.height(8.dp))
                        val isVideoAtt = attachment.isVideo || attachment.mimeType.startsWith("video/")
                        val mediaSource: Any? = attachment.url ?: attachment.localUri
                        if (isVideoAtt && attachment.url != null) {
                            val isThisLoading = loadingVideoId == attachment.id
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(210.dp)
                                            .background(Color.Black.copy(alpha = 0.85f))
                                            .clickable(enabled = !isThisLoading) {
                                                loadingVideoId = attachment.id
                                                scope.launch {
                                                    val res = downloadMediaToCache(context, attachment.downloadUrl ?: attachment.url!!, attachment.name)
                                                    loadingVideoId = null
                                                    if (res.isSuccess) {
                                                        activeVideoFile = res.getOrThrow() to attachment
                                                    } else {
                                                        Toast.makeText(context, "Не удалось загрузить видео: ${res.exceptionOrNull()?.message}", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (!attachment.previewUrl.isNullOrBlank()) {
                                            AsyncImage(
                                                model = attachment.previewUrl,
                                                contentDescription = attachment.name,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        }
                                        Surface(
                                            shape = CircleShape,
                                            color = Color.Black.copy(alpha = 0.6f),
                                            modifier = Modifier.size(56.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                if (isThisLoading) {
                                                    CircularProgressIndicator(
                                                        color = Color.White,
                                                        strokeWidth = 2.dp,
                                                        modifier = Modifier.size(28.dp)
                                                    )
                                                } else {
                                                    Icon(
                                                        Icons.Default.PlayArrow,
                                                        contentDescription = "Воспроизвести видео",
                                                        tint = Color.White,
                                                        modifier = Modifier.size(34.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = attachment.name,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = {
                                                scope.launch {
                                                    val dlUrl = attachment.downloadUrl ?: attachment.url ?: return@launch
                                                    Toast.makeText(context, "Скачивание видео...", Toast.LENGTH_SHORT).show()
                                                    val res = saveMediaToPublicStorage(context, dlUrl, attachment.name, "video/mp4")
                                                    Toast.makeText(
                                                        context,
                                                        if (res.isSuccess) "Видео сохранено" else "Ошибка: ${res.exceptionOrNull()?.message}",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Download,
                                                contentDescription = "Скачать видео",
                                                modifier = Modifier.size(18.dp),
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                        } else if (mediaSource != null && (attachment.mimeType.startsWith("image/") || attachment.isGenerated)) {
                            AsyncImage(
                                model = mediaSource,
                                contentDescription = attachment.name,
                                contentScale = ContentScale.FillWidth,
                                onError = { err ->
                                    android.util.Log.w("MessageBubble", "Image load failed for $mediaSource: ${err.result.throwable.message}")
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 120.dp, max = 360.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { activeImageAtt = attachment }
                            )
                        } else {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(Icons.Default.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(attachment.name, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                        }
                                    }
                                }
                            }
                            }
                        }
                    }

                    // Canvas button if message contains interactive document
                    val canvasDoc = message.canvas
                    if (canvasDoc != null) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Surface(
                            onClick = { onOpenCanvas(canvasDoc) },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(40.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.MenuBook,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = canvasDoc.title.ifBlank { "Документ Canvas" },
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        maxLines = 1
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = "Интерактивный документ Canvas • Нажмите для просмотра",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                    )
                                }
                                Icon(
                                    Icons.Default.OpenInNew,
                                    contentDescription = "Открыть",
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }

                // Streaming indicator
                if (message.isStreaming) {
                    Spacer(modifier = Modifier.height(4.dp))
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(2.dp),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // Action Toolbar below message: Copy, Edit, Branch
        if (!isEditing && !message.isStreaming) {
            Row(
                modifier = Modifier.padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Gemini Message", message.text))
                        Toast.makeText(context, "Скопировано", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        Icons.Default.ContentCopy,
                        contentDescription = "Копировать",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (isUser) {
                    IconButton(
                        onClick = { isEditing = true },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Default.Edit,
                            contentDescription = "Редактировать",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (onToggleSavePrompt != null && message.text.isNotBlank()) {
                        IconButton(
                            onClick = onToggleSavePrompt,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                if (isPromptSaved) Icons.Default.Star else Icons.Default.StarBorder,
                                contentDescription = if (isPromptSaved) "Убрать из избранных промптов" else "Сохранить в мои промпты",
                                modifier = Modifier.size(16.dp),
                                tint = if (isPromptSaved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (!isUser && onToggleTts != null) {
                    val isSpeaking = speakingMessageId == message.id
                    IconButton(
                        onClick = { onToggleTts(message) },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            if (isSpeaking) Icons.Default.Stop else Icons.Default.VolumeUp,
                            contentDescription = if (isSpeaking) "Остановить" else "Озвучить",
                            modifier = Modifier.size(16.dp),
                            tint = if (isSpeaking) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Regenerate button (model messages only)
                if (!isUser && onRegenerate != null) {
                    IconButton(
                        onClick = onRegenerate,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = "Перегенерировать ответ",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Branch in new chat button
                IconButton(
                    onClick = onBranch,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        Icons.Default.CallSplit,
                        contentDescription = "Создать ветвь в новом чате",
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Compact Brain icon to toggle Thoughts (expands BELOW toolbar so chat position never jumps)
                if (!isUser && !message.thoughts.isNullOrBlank()) {
                    IconButton(
                        onClick = {
                            if (onToggleThoughts != null) onToggleThoughts()
                            else localShowThoughts = !localShowThoughts
                        },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Default.Psychology,
                            contentDescription = "Ход рассуждений",
                            modifier = Modifier.size(16.dp),
                            tint = if (showThoughts) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Expanded Thoughts block BELOW the action toolbar so the message above never shifts position
        if (!isUser && !isEditing && !message.thoughts.isNullOrBlank() && showThoughts) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Ход рассуждений",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        IconButton(
                            onClick = {
                                if (onToggleThoughts != null) onToggleThoughts()
                                else localShowThoughts = false
                            },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                Icons.Default.ExpandLess,
                                contentDescription = "Свернуть рассуждения",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    MarkdownText(
                        text = message.thoughts ?: "",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        isUser = false
                    )
                }
            }
        }
    }
}

private data class ElicitationOption(
    val label: String,
    val query: String
)

private data class ParsedElicitationResult(
    val cleanText: String,
    val groupMessage: String?,
    val options: List<ElicitationOption>
)

private val ELICITATION_GROUP_REGEX = Regex(
    """<ElicitationsGroup(?:\s+message="([^"]*)")?[^>]*>([\s\S]*?)</ElicitationsGroup>""",
    RegexOption.IGNORE_CASE
)
private val ELICITATION_ITEM_REGEX = Regex(
    """<Elicitation\s+[^>]*?label="([^"]+)"[^>]*?query="([^"]+)"[^>]*/?>""",
    RegexOption.IGNORE_CASE
)
private val ELICITATION_ITEM_REV_REGEX = Regex(
    """<Elicitation\s+[^>]*?query="([^"]+)"[^>]*?label="([^"]+)"[^>]*/?>""",
    RegexOption.IGNORE_CASE
)

private fun unescapeXmlAttr(s: String): String = s
    .replace("&quot;", "\"")
    .replace("&amp;", "&")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&#39;", "'")

private fun parseElicitations(rawText: String): ParsedElicitationResult {
    if (!rawText.contains("<Elicitation", ignoreCase = true)) {
        return ParsedElicitationResult(rawText, null, emptyList())
    }
    var groupMessage: String? = null
    val options = mutableListOf<ElicitationOption>()

    val groupMatch = ELICITATION_GROUP_REGEX.find(rawText)
    val searchArea = if (groupMatch != null) {
        groupMessage = groupMatch.groupValues[1].takeIf { it.isNotBlank() }?.let(::unescapeXmlAttr)
        groupMatch.groupValues[2]
    } else {
        rawText
    }

    for (m in ELICITATION_ITEM_REGEX.findAll(searchArea)) {
        options.add(ElicitationOption(unescapeXmlAttr(m.groupValues[1]), unescapeXmlAttr(m.groupValues[2])))
    }
    if (options.isEmpty()) {
        for (m in ELICITATION_ITEM_REV_REGEX.findAll(searchArea)) {
            options.add(ElicitationOption(unescapeXmlAttr(m.groupValues[2]), unescapeXmlAttr(m.groupValues[1])))
        }
    }
    if (options.isEmpty()) {
        return ParsedElicitationResult(rawText, null, emptyList())
    }

    val cleaned = rawText
        .replace(ELICITATION_GROUP_REGEX, "")
        .replace(ELICITATION_ITEM_REGEX, "")
        .replace(ELICITATION_ITEM_REV_REGEX, "")
        .replace(Regex("""\n{3,}"""), "\n\n")
        .trim()

    return ParsedElicitationResult(cleaned, groupMessage, options)
}
