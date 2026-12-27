package com.gemini.hw.nativeapp.ui.components

import android.content.ClipData
import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import androidx.appcompat.widget.AppCompatEditText
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ContentInfoCompat
import androidx.core.view.OnReceiveContentListener
import androidx.core.view.ViewCompat
import com.gemini.hw.core.model.Attachment
import java.io.File
import java.io.FileOutputStream

private val SUPPORTED_RICH_MIME_TYPES = arrayOf(
    "image/*",
    "video/*",
    "audio/*",
    "application/*",
    "text/*"
)

/**
 * Text input backed by AppCompatEditText with ViewCompat.setOnReceiveContentListener.
 * Supports pasting/inserting screenshots, images, and files directly from Gboard,
 * clipboard ("Вставить"), and drag-and-drop without going through the attachment picker.
 */
@Composable
fun RichContentTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onAttachmentReceived: (Attachment) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    maxLines: Int = 4,
    clearFocusSignal: Int = 0
) {
    val context = LocalContext.current
    var isFocused by remember { mutableStateOf(false) }
    var editTextRef by remember { mutableStateOf<AppCompatEditText?>(null) }

    val textColorArgb = MaterialTheme.colorScheme.onSurface.toArgb()
    val hintColorArgb = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f).toArgb()
    val borderColor = if (isFocused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val borderWidth = if (isFocused) 1.5.dp else 1.dp

    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestOnAttachment by rememberUpdatedState(onAttachmentReceived)
    val latestOnFocusChange by rememberUpdatedState(onFocusChange)

    LaunchedEffect(clearFocusSignal) {
        if (clearFocusSignal > 0) {
            editTextRef?.let { et ->
                et.clearFocus()
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(et.windowToken, 0)
            }
            isFocused = false
            latestOnFocusChange(false)
        }
    }

    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = modifier
            .heightIn(min = 46.dp)
            .border(width = borderWidth, color = borderColor, shape = RoundedCornerShape(24.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                editTextRef?.let { et ->
                    et.requestFocus()
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
                }
            }
            .onFocusChanged { focusState ->
                val focused = focusState.isFocused || focusState.hasFocus
                if (isFocused != focused) {
                    isFocused = focused
                    latestOnFocusChange(focused)
                }
            }
    ) {
        AndroidView(
            modifier = Modifier.fillMaxWidth(),
            factory = { ctx ->
                val dp = ctx.resources.displayMetrics.density
                val padH = (14f * dp).toInt()
                val padV = (10f * dp).toInt()
                AppCompatEditText(ctx).apply {
                    editTextRef = this
                    background = null
                    setPadding(padH, padV, padH, padV)
                    minHeight = (46f * dp).toInt()
                    isFocusable = true
                    isFocusableInTouchMode = true
                    isCursorVisible = true
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.DEFAULT
                    inputType = InputType.TYPE_CLASS_TEXT or
                        InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                        InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                    imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    isVerticalScrollBarEnabled = true
                    setHorizontallyScrolling(false)
                    this.maxLines = maxLines
                    this.minLines = 1
                    this.hint = placeholder
                    setTextColor(textColorArgb)
                    setHintTextColor(hintColorArgb)
                    if (text?.toString() != value) {
                        setText(value)
                        setSelection(value.length)
                    }

                    setOnFocusChangeListener { _, hasFocus ->
                        isFocused = hasFocus
                        latestOnFocusChange(hasFocus)
                    }

                    addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                        override fun afterTextChanged(s: Editable?) {
                            val updated = s?.toString().orEmpty()
                            latestOnValueChange(updated)
                        }
                    })

                    // Receive images/screenshots/files from Gboard, clipboard paste, or drag-and-drop
                    ViewCompat.setOnReceiveContentListener(
                        this,
                        SUPPORTED_RICH_MIME_TYPES,
                        OnReceiveContentListener { _, payload ->
                            val split = payload.partition { item -> item.uri != null }
                            val uriContent: ContentInfoCompat? = split.first
                            val remainingText: ContentInfoCompat? = split.second

                            if (uriContent != null) {
                                val clip: ClipData = uriContent.clip
                                for (i in 0 until clip.itemCount) {
                                    val uri = clip.getItemAt(i).uri ?: continue
                                    val attachment = copyUriToCacheAttachment(context, uri)
                                    if (attachment != null) {
                                        latestOnAttachment(attachment)
                                    }
                                }
                            }
                            remainingText
                        }
                    )
                }
            },
            update = { editText ->
                editText.setTextColor(textColorArgb)
                editText.setHintTextColor(hintColorArgb)
                editText.hint = placeholder
                editText.maxLines = maxLines
                val current = editText.text?.toString().orEmpty()
                if (current != value) {
                    editText.setText(value)
                    editText.setSelection(value.length.coerceAtLeast(0))
                }
            }
        )
    }
}

fun copyUriToCacheAttachment(context: Context, uri: Uri): Attachment? {
    return try {
        val resolver = context.contentResolver
        val rawMime = resolver.getType(uri)
        val mime = when {
            !rawMime.isNullOrBlank() && rawMime != "*/*" -> rawMime
            else -> {
                val ext = MimeTypeMap.getFileExtensionFromUrl(uri.toString())
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext?.lowercase()) ?: "image/png"
            }
        }

        var displayName: String? = null
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) displayName = cursor.getString(idx)
                }
            }
        } catch (_: Exception) {}

        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            ?: when {
                mime.startsWith("image/") -> "png"
                mime == "application/pdf" -> "pdf"
                else -> "bin"
            }

        val finalName = displayName?.takeIf { it.isNotBlank() }
            ?: "paste_${System.currentTimeMillis()}.$ext"

        val safeName = finalName.replace(Regex("""[^a-zA-Z0-9._\-\u0400-\u04FF]"""), "_")
        val destFile = File(context.cacheDir, "pasted_${System.currentTimeMillis()}_$safeName")

        resolver.openInputStream(uri)?.use { input ->
            FileOutputStream(destFile).use { output ->
                input.copyTo(output)
            }
        } ?: return null

        if (!destFile.exists() || destFile.length() == 0L) {
            destFile.delete()
            return null
        }

        Log.d("RichContentInput", "Pasted content saved: ${destFile.name} (${destFile.length()} bytes, mime=$mime)")
        Attachment(
            id = "paste_${System.currentTimeMillis()}_${uri.hashCode()}",
            name = finalName,
            mimeType = mime,
            localUri = "file://${destFile.absolutePath}",
            sizeBytes = destFile.length()
        )
    } catch (e: Exception) {
        Log.e("RichContentInput", "Failed to copy pasted URI $uri: ${e.message}", e)
        null
    }
}
