package com.gemini.hw.nativeapp.ui.components

import android.annotation.SuppressLint
import android.content.Intent
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Title
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.gemini.hw.core.model.CanvasDocument
import org.json.JSONObject

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CanvasDialog(
    document: CanvasDocument,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onRevisionPrompt: ((displayTitle: String, fullServerPrompt: String) -> Unit)? = null
) {
    var content by remember(document.content) { mutableStateOf(document.content) }
    val isHtml = remember(document.content, document.language) {
        document.content.contains("<html", ignoreCase = true) ||
            document.content.contains("<!doctype html", ignoreCase = true) ||
            document.language.equals("html", ignoreCase = true)
    }
    var showRawCode by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(6.dp)
                .clip(RoundedCornerShape(16.dp)),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp)
            ) {
                // Top Bar (Brave Canvas style: Title + Undo/Redo + Code toggle + Share + Close)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = document.title.ifBlank { "Canvas документ" },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!isHtml && !showRawCode) {
                            IconButton(
                                onClick = { webViewRef?.evaluateJavascript("document.execCommand('undo'); syncBack();", null) },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Отменить", modifier = Modifier.size(20.dp))
                            }
                            IconButton(
                                onClick = { webViewRef?.evaluateJavascript("document.execCommand('redo'); syncBack();", null) },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Redo, contentDescription = "Повторить", modifier = Modifier.size(20.dp))
                            }
                        }
                        IconButton(
                            onClick = { showRawCode = !showRawCode },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.Default.Code,
                                contentDescription = if (showRawCode) "Визуальный редактор" else "Исходный код",
                                tint = if (showRawCode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                val sendIntent = Intent().apply {
                                    action = Intent.ACTION_SEND
                                    putExtra(Intent.EXTRA_TEXT, content)
                                    putExtra(Intent.EXTRA_TITLE, document.title)
                                    type = "text/plain"
                                }
                                context.startActivity(Intent.createChooser(sendIntent, "Поделиться документом"))
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.Share, contentDescription = "Поделиться", modifier = Modifier.size(20.dp))
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Закрыть", modifier = Modifier.size(20.dp))
                        }
                    }
                }

                // Compact WYSIWYG formatting toolbar (only for visual Markdown document mode)
                if (!isHtml && !showRawCode) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SmallFormatButton(Icons.Default.FormatBold, "Жирный") {
                            webViewRef?.evaluateJavascript("document.execCommand('bold'); syncBack();", null)
                        }
                        SmallFormatButton(Icons.Default.FormatItalic, "Курсив") {
                            webViewRef?.evaluateJavascript("document.execCommand('italic'); syncBack();", null)
                        }
                        SmallFormatButton(Icons.Default.Title, "Заголовок") {
                            webViewRef?.evaluateJavascript("document.execCommand('formatBlock', false, 'h2'); syncBack();", null)
                        }
                        SmallFormatButton(Icons.AutoMirrored.Filled.FormatListBulleted, "Маркированный список") {
                            webViewRef?.evaluateJavascript("document.execCommand('insertUnorderedList'); syncBack();", null)
                        }
                        SmallFormatButton(Icons.Default.FormatListNumbered, "Нумерованный список") {
                            webViewRef?.evaluateJavascript("document.execCommand('insertOrderedList'); syncBack();", null)
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        AssistChip(
                            onClick = {
                                clipboard.setText(AnnotatedString(content))
                                Toast.makeText(context, "Скопировано в буфер", Toast.LENGTH_SHORT).show()
                            },
                            label = { Text("Копировать", fontSize = 12.sp) },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp)) }
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.height(6.dp))
                }

                // Document Body
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f))
                ) {
                    if (showRawCode) {
                        OutlinedTextField(
                            value = content,
                            onValueChange = { content = it },
                            modifier = Modifier.fillMaxSize(),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            )
                        )
                    } else if (isHtml) {
                        val preparedHtml = remember(content) { buildHtmlPreviewDocument(content) }
                        AndroidView(
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.loadWithOverviewMode = true
                                    settings.useWideViewPort = true
                                    settings.builtInZoomControls = true
                                    settings.displayZoomControls = false
                                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                    webViewClient = WebViewClient()
                                    tag = preparedHtml
                                    loadDataWithBaseURL("https://gemini.google.com/", preparedHtml, "text/html", "UTF-8", null)
                                }
                            },
                            update = { wv ->
                                if (wv.tag != preparedHtml) {
                                    wv.tag = preparedHtml
                                    wv.loadDataWithBaseURL("https://gemini.google.com/", preparedHtml, "text/html", "UTF-8", null)
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        // Visual WYSIWYG editor in WebView (Brave Canvas style: direct editing of text, lists & tables)
                        val editorHtml = remember(document.id) { buildVisualWysiwygEditorHtml(content) }
                        AndroidView(
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                    setBackgroundColor(android.graphics.Color.parseColor("#131314"))
                                    webViewClient = WebViewClient()
                                    addJavascriptInterface(object {
                                        @JavascriptInterface
                                        fun onContentChanged(updatedMd: String) {
                                            post { content = updatedMd }
                                        }
                                    }, "AndroidBridge")
                                    tag = editorHtml
                                    loadDataWithBaseURL("https://gemini.google.com/", editorHtml, "text/html", "UTF-8", null)
                                    webViewRef = this
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Quick AI revision chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val docTitle = document.title.ifBlank { "документ" }
                    SuggestionChip(
                        onClick = {
                            onDismiss()
                            onRevisionPrompt?.invoke(
                                "🔍 Найти ошибки в «$docTitle»",
                                "Найди и исправь возможные ошибки, баги и неточности в этом документе:\n\n```${document.language ?: ""}\n$content\n```"
                            )
                        },
                        label = { Text("🔍 Найти ошибки", fontSize = 12.sp) }
                    )
                    SuggestionChip(
                        onClick = {
                            onDismiss()
                            onRevisionPrompt?.invoke(
                                "📝 Сделать короче «$docTitle»",
                                "Сделай этот документ более лаконичным, кратким и четким:\n\n```${document.language ?: ""}\n$content\n```"
                            )
                        },
                        label = { Text("📝 Сделать короче", fontSize = 12.sp) }
                    )
                    SuggestionChip(
                        onClick = {
                            onDismiss()
                            onRevisionPrompt?.invoke(
                                "💬 Добавить комментарии в «$docTitle»",
                                "Добавь подробные поясняющие комментарии и документацию к этому тексту/коду:\n\n```${document.language ?: ""}\n$content\n```"
                            )
                        },
                        label = { Text("💬 Добавить комментарии", fontSize = 12.sp) }
                    )
                    SuggestionChip(
                        onClick = {
                            onDismiss()
                            onRevisionPrompt?.invoke(
                                "👔 Деловой стиль для «$docTitle»",
                                "Сделай стиль текста более деловым и формальным:\n\n$content"
                            )
                        },
                        label = { Text("👔 Деловой стиль", fontSize = 12.sp) }
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Bottom Save / Close buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Закрыть")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(onClick = {
                        onSave(content)
                        onDismiss()
                    }) {
                        Text("Сохранить")
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallFormatButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        modifier = Modifier.size(34.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                icon,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

private fun buildHtmlPreviewDocument(rawHtml: String): String {
    val scaleAndStylePatch = """
        <style>
          html, body { width: 100% !important; min-height: 100% !important; margin: 0 !important; padding: 0 !important; }
          #slideshow-holder { min-height: 280px !important; width: 100% !important; display: flex !important; justify-content: center !important; }
          .slide-container.active, .slide-container:first-of-type { opacity: 1 !important; pointer-events: auto !important; }
        </style>
        <script>
          function safeApplySlideScale() {
            try {
              var wrapper = document.getElementById('slideshow-wrapper');
              var holder = document.getElementById('slideshow-holder');
              if (!wrapper) return;
              var baseW = 1280, baseH = 720;
              var w = holder ? holder.clientWidth : window.innerWidth;
              var h = holder ? holder.clientHeight : window.innerHeight;
              if (!w || w <= 0) w = window.innerWidth || screen.width || 360;
              if (!h || h <= 0) h = window.innerHeight || 480;
              var scale = Math.min((w - 16) / baseW, (h - 60) / baseH);
              if (!scale || scale <= 0.05 || isNaN(scale)) scale = (w - 16) / baseW;
              if (scale < 0.2) scale = 0.25;
              wrapper.style.zoom = scale;
              var firstSlide = document.querySelector('.slide-container');
              if (firstSlide && !firstSlide.classList.contains('active')) firstSlide.classList.add('active');
            } catch(e) {}
          }
          window.addEventListener('load', function() {
            setTimeout(safeApplySlideScale, 50);
            setTimeout(safeApplySlideScale, 250);
          });
          window.addEventListener('resize', safeApplySlideScale);
        </script>
    """.trimIndent()
    return if (rawHtml.contains("</head>", ignoreCase = true)) {
        rawHtml.replace("</head>", "$scaleAndStylePatch</head>", ignoreCase = true)
    } else {
        scaleAndStylePatch + rawHtml
    }
}

private fun buildVisualWysiwygEditorHtml(initialMarkdown: String): String {
    val escapedJson = JSONObject.quote(initialMarkdown)
    return """
<!DOCTYPE html>
<html lang="ru">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0">
<style>
  * { box-sizing: border-box; }
  html, body {
    margin: 0; padding: 0;
    background: #131314; color: #e3e3e3;
    font-family: -apple-system, BlinkMacSystemFont, 'Roboto', 'Segoe UI', sans-serif;
    font-size: 16px; line-height: 1.6;
  }
  #editor {
    padding: 16px;
    min-height: 100vh;
    outline: none;
    word-wrap: break-word;
  }
  h1 { font-size: 1.65em; font-weight: 600; margin: 0.4em 0 0.5em; color: #fff; }
  h2 { font-size: 1.35em; font-weight: 600; margin: 0.9em 0 0.4em; color: #fff; }
  h3 { font-size: 1.15em; font-weight: 600; margin: 0.8em 0 0.35em; color: #e8eaed; }
  p { margin: 0.45em 0; }
  ul, ol { padding-left: 22px; margin: 0.5em 0; }
  li { margin: 0.25em 0; }
  code {
    background: #282a2c; color: #a8c7fa;
    padding: 2px 5px; border-radius: 4px;
    font-family: monospace; font-size: 0.9em;
  }
  pre {
    background: #1e1f20; border: 1px solid #3c4043;
    border-radius: 8px; padding: 12px; overflow-x: auto;
    font-family: monospace; font-size: 0.88em;
  }
  blockquote {
    border-left: 3px solid #8ab4f8; margin: 0.6em 0;
    padding: 4px 12px; color: #bdc1c6;
  }
  .table-wrap { overflow-x: auto; margin: 10px 0; border-radius: 8px; border: 1px solid #3c4043; }
  table { border-collapse: collapse; width: 100%; min-width: 480px; font-size: 14px; }
  th, td {
    border: 1px solid #3c4043; padding: 8px 10px;
    text-align: left; vertical-align: top;
  }
  th { background: #1e1f20; color: #a8c7fa; font-weight: 600; }
  td:focus, th:focus { outline: 2px solid #8ab4f8; background: #1f2430; }
</style>
</head>
<body>
<div id="editor" contenteditable="true" spellcheck="false"></div>
<script>
  function escapeHtml(s) {
    return s.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;');
  }
  function inlineMd(s) {
    return escapeHtml(s)
      .replace(/`([^`]+)`/g, '<code>$1</code>')
      .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
      .replace(/\*([^*]+)\*/g, '<em>$1</em>');
  }
  function mdToHtml(md) {
    const lines = md.replace(/\r\n/g, '\n').split('\n');
    let out = [];
    let i = 0;
    while (i < lines.length) {
      const line = lines[i];
      if (line.trim().startsWith('```')) {
        let code = [];
        i++;
        while (i < lines.length && !lines[i].trim().startsWith('```')) {
          code.push(lines[i]);
          i++;
        }
        i++;
        out.push('<pre><code>' + escapeHtml(code.join('\n')) + '</code></pre>');
        continue;
      }
      if (line.includes('|') && i + 1 < lines.length && /^\s*\|?[\s:-]+\|[\s|:-]*$/.test(lines[i + 1])) {
        const parseRow = r => r.trim().replace(/^\|/, '').replace(/\|$/, '').split('|').map(c => c.trim());
        const headers = parseRow(line);
        i += 2;
        let rows = [];
        while (i < lines.length && lines[i].includes('|') && lines[i].trim() !== '') {
          rows.push(parseRow(lines[i]));
          i++;
        }
        let tbl = '<div class="table-wrap"><table><thead><tr>' + headers.map(h => '<th>' + inlineMd(h) + '</th>').join('') + '</tr></thead><tbody>';
        rows.forEach(r => {
          tbl += '<tr>' + headers.map((_, ci) => '<td>' + inlineMd(r[ci] || '') + '</td>').join('') + '</tr>';
        });
        tbl += '</tbody></table></div>';
        out.push(tbl);
        continue;
      }
      const h = line.match(/^(#{1,3})\s+(.*)$/);
      if (h) {
        const lvl = h[1].length;
        out.push('<h' + lvl + '>' + inlineMd(h[2]) + '</h' + lvl + '>');
        i++;
        continue;
      }
      if (/^\s*[-*•]\s+/.test(line)) {
        let items = [];
        while (i < lines.length && /^\s*[-*•]\s+/.test(lines[i])) {
          items.push('<li>' + inlineMd(lines[i].replace(/^\s*[-*•]\s+/, '')) + '</li>');
          i++;
        }
        out.push('<ul>' + items.join('') + '</ul>');
        continue;
      }
      if (/^\s*\d+\.\s+/.test(line)) {
        let items = [];
        while (i < lines.length && /^\s*\d+\.\s+/.test(lines[i])) {
          items.push('<li>' + inlineMd(lines[i].replace(/^\s*\d+\.\s+/, '')) + '</li>');
          i++;
        }
        out.push('<ol>' + items.join('') + '</ol>');
        continue;
      }
      if (line.trim() === '') { i++; continue; }
      out.push('<p>' + inlineMd(line) + '</p>');
      i++;
    }
    return out.join('\n');
  }

  function nodeToInlineMd(node) {
    if (node.nodeType === 3) return node.nodeValue || '';
    if (node.nodeType !== 1) return '';
    const tag = node.tagName.toLowerCase();
    const inner = Array.from(node.childNodes).map(nodeToInlineMd).join('');
    if (tag === 'strong' || tag === 'b') return '**' + inner + '**';
    if (tag === 'em' || tag === 'i') return '*' + inner + '*';
    if (tag === 'code') return '`' + inner + '`';
    if (tag === 'br') return '\n';
    return inner;
  }

  function htmlToMd(root) {
    const blocks = [];
    for (const el of Array.from(root.childNodes)) {
      if (el.nodeType === 3) {
        const t = (el.nodeValue || '').trim();
        if (t) blocks.push(t);
        continue;
      }
      if (el.nodeType !== 1) continue;
      const tag = el.tagName.toLowerCase();
      if (tag === 'h1') blocks.push('# ' + nodeToInlineMd(el).trim());
      else if (tag === 'h2') blocks.push('## ' + nodeToInlineMd(el).trim());
      else if (tag === 'h3') blocks.push('### ' + nodeToInlineMd(el).trim());
      else if (tag === 'pre') blocks.push('```\n' + el.textContent + '\n```');
      else if (tag === 'ul') {
        const lis = Array.from(el.querySelectorAll(':scope > li')).map(li => '- ' + nodeToInlineMd(li).trim());
        blocks.push(lis.join('\n'));
      } else if (tag === 'ol') {
        const lis = Array.from(el.querySelectorAll(':scope > li')).map((li, idx) => (idx + 1) + '. ' + nodeToInlineMd(li).trim());
        blocks.push(lis.join('\n'));
      } else if (tag === 'table' || el.classList.contains('table-wrap')) {
        const tbl = tag === 'table' ? el : el.querySelector('table');
        if (tbl) {
          const rows = Array.from(tbl.querySelectorAll('tr')).map(tr =>
            Array.from(tr.querySelectorAll('th,td')).map(td => nodeToInlineMd(td).replace(/\n+/g, ' ').trim())
          );
          if (rows.length > 0) {
            const mdRows = ['| ' + rows[0].join(' | ') + ' |', '| ' + rows[0].map(() => '---').join(' | ') + ' |'];
            for (let r = 1; r < rows.length; r++) mdRows.push('| ' + rows[r].join(' | ') + ' |');
            blocks.push(mdRows.join('\n'));
          }
        }
      } else {
        const t = nodeToInlineMd(el).trim();
        if (t) blocks.push(t);
      }
    }
    return blocks.join('\n\n');
  }

  const editor = document.getElementById('editor');
  editor.innerHTML = mdToHtml($escapedJson);

  let syncTimer = null;
  function syncBack() {
    clearTimeout(syncTimer);
    syncTimer = setTimeout(() => {
      try {
        if (window.AndroidBridge) {
          window.AndroidBridge.onContentChanged(htmlToMd(editor));
        }
      } catch(e) {}
    }, 200);
  }
  editor.addEventListener('input', syncBack);
</script>
</body>
</html>
    """.trimIndent()
}
