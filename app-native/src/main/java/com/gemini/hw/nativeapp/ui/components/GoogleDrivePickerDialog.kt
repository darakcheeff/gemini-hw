package com.gemini.hw.nativeapp.ui.components

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONObject
import java.io.ByteArrayInputStream

enum class GooglePickerMode {
    DRIVE,
    PHOTOS
}

data class DrivePickedFile(
    val id: String,
    val name: String,
    val mimeType: String,
    val url: String,
    val directImageUrl: String? = null,
    val source: GooglePickerMode = GooglePickerMode.DRIVE,
    val sizeBytes: Long = 0
)

/**
 * Recognizable multicolor Google Drive triangle icon.
 */
@Composable
fun GoogleDriveIcon(modifier: Modifier = Modifier.size(24.dp)) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val green = Path().apply {
            moveTo(w * 0.34f, h * 0.12f)
            lineTo(w * 0.50f, h * 0.40f)
            lineTo(w * 0.24f, h * 0.86f)
            lineTo(w * 0.08f, h * 0.58f)
            close()
        }
        drawPath(green, Color(0xFF0F9D58))

        val yellow = Path().apply {
            moveTo(w * 0.34f, h * 0.12f)
            lineTo(w * 0.66f, h * 0.12f)
            lineTo(w * 0.92f, h * 0.58f)
            lineTo(w * 0.60f, h * 0.58f)
            close()
        }
        drawPath(yellow, Color(0xFFF4B400))

        val blue = Path().apply {
            moveTo(w * 0.36f, h * 0.58f)
            lineTo(w * 0.92f, h * 0.58f)
            lineTo(w * 0.76f, h * 0.86f)
            lineTo(w * 0.24f, h * 0.86f)
            close()
        }
        drawPath(blue, Color(0xFF4285F4))
    }
}

/**
 * Recognizable multicolor 4-petal Google Photos pinwheel icon.
 */
@Composable
fun GooglePhotosIcon(modifier: Modifier = Modifier.size(24.dp)) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val cy = h / 2f
        val r = minOf(w, h) * 0.44f

        drawArc(
            color = Color(0xFFEA4335),
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(cx, cy - r),
            size = Size(r, r)
        )
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = 270f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(cx, cy),
            size = Size(r, r)
        )
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(cx - r, cy),
            size = Size(r, r)
        )
        drawArc(
            color = Color(0xFFFBBC04),
            startAngle = 90f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(cx - r, cy - r),
            size = Size(r, r)
        )
    }
}

private const val PICKER_HOST_URL = "https://gemini.google.com/__picker_host"

private fun buildOfficialPickerHtml(mode: GooglePickerMode, accountIndex: Int): String {
    val isPhotos = mode == GooglePickerMode.PHOTOS
    val title = if (isPhotos) "Google Фото" else "Google Диск"
    return """
<!DOCTYPE html>
<html lang="ru">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
<style>
  html, body {
    margin: 0; padding: 0; width: 100%; height: 100%;
    overflow: hidden; background: #131314; color: #e3e3e3;
    font-family: -apple-system, BlinkMacSystemFont, Roboto, sans-serif;
  }
  #status {
    position: fixed; inset: 0; display: flex; flex-direction: column;
    align-items: center; justify-content: center; gap: 12px;
    font-size: 14px; color: #b0b3b8; text-align: center; padding: 24px;
  }
  .picker-dialog-bg {
    display: none !important;
  }
  .picker-api-container,
  .picker-dialog {
    position: fixed !important;
    top: 0 !important;
    left: 0 !important;
    right: 0 !important;
    bottom: 0 !important;
    width: 100vw !important;
    height: 100vh !important;
    margin: 0 !important;
    padding: 0 !important;
    border: none !important;
    border-radius: 0 !important;
    box-shadow: none !important;
    max-width: none !important;
    max-height: none !important;
    z-index: 9999 !important;
    display: block !important;
    visibility: visible !important;
    opacity: 1 !important;
  }
  .picker-iframe-container,
  .picker-dialog-content {
    width: 100vw !important;
    height: 100vh !important;
    margin: 0 !important;
    padding: 0 !important;
    display: block !important;
    visibility: visible !important;
  }
  .picker-api-container iframe,
  .picker-iframe-container iframe,
  .picker-dialog-content iframe,
  .picker-dialog iframe {
    width: 100vw !important;
    height: 100vh !important;
    border: none !important;
    display: block !important;
    visibility: visible !important;
    opacity: 1 !important;
  }
</style>
</head>
<body>
<div id="status">Загрузка $title…</div>
<script>
  var ACCOUNT_INDEX = $accountIndex;
  var IS_PHOTOS = $isPhotos;
  var pickerInstance = null;

  function reportError(msg) {
    var el = document.getElementById('status');
    if (el) { el.style.display = 'flex'; el.textContent = 'Ошибка: ' + msg; }
    try { AndroidPicker.onError(String(msg)); } catch (e) {}
  }

  function forcePickerFullScreen() {
    var vw = Math.max(window.innerWidth || 360, 320);
    var vh = Math.max(window.innerHeight || 640, 400);
    var frames = document.querySelectorAll('iframe.picker-dialog-frame, .picker-dialog iframe, .picker-api-container iframe');
    for (var i = 0; i < frames.length; i++) {
      var f = frames[i];
      f.removeAttribute('height');
      f.removeAttribute('width');
      f.style.setProperty('position', 'fixed', 'important');
      f.style.setProperty('top', '0px', 'important');
      f.style.setProperty('left', '0px', 'important');
      f.style.setProperty('width', vw + 'px', 'important');
      f.style.setProperty('height', vh + 'px', 'important');
      f.style.setProperty('min-height', vh + 'px', 'important');
      f.style.setProperty('max-height', vh + 'px', 'important');
      f.style.setProperty('border', 'none', 'important');
      f.style.setProperty('display', 'block', 'important');
      f.style.setProperty('visibility', 'visible', 'important');
      f.style.setProperty('opacity', '1', 'important');
      f.style.setProperty('z-index', '99999', 'important');
      f.style.setProperty('background', '#131314', 'important');
      var p = f.parentElement;
      for (var d = 0; d < 3 && p && p !== document.body; d++) {
        p.style.setProperty('position', 'fixed', 'important');
        p.style.setProperty('top', '0px', 'important');
        p.style.setProperty('left', '0px', 'important');
        p.style.setProperty('width', vw + 'px', 'important');
        p.style.setProperty('height', vh + 'px', 'important');
        p.style.setProperty('min-height', vh + 'px', 'important');
        p.style.setProperty('max-height', vh + 'px', 'important');
        p.style.setProperty('margin', '0px', 'important');
        p.style.setProperty('padding', '0px', 'important');
        p.style.setProperty('overflow', 'hidden', 'important');
        p.style.setProperty('display', 'block', 'important');
        p.style.setProperty('visibility', 'visible', 'important');
        p.style.setProperty('opacity', '1', 'important');
        p = p.parentElement;
      }
    }
    var bgs = document.querySelectorAll('.picker-dialog-bg');
    for (var j = 0; j < bgs.length; j++) {
      bgs[j].style.setProperty('display', 'none', 'important');
    }
  }

  function dumpDom(tag) {
    try {
      var iframes = document.querySelectorAll('iframe');
      var info = [];
      for (var i = 0; i < iframes.length; i++) {
        var r = iframes[i].getBoundingClientRect();
        info.push({
          src: (iframes[i].src || '').slice(0, 220),
          w: Math.round(r.width),
          h: Math.round(r.height),
          cls: iframes[i].className || '',
          parentCls: iframes[i].parentElement ? iframes[i].parentElement.className : ''
        });
      }
      console.log('DUMP[' + tag + '] vw=' + window.innerWidth + ' vh=' + window.innerHeight + ' iframes=' + JSON.stringify(info) + ' bodyLen=' + (document.body ? document.body.children.length : 0));
    } catch (e) {
      console.log('DUMP_ERR: ' + e);
    }
  }

  function openPicker() {
    try {
      console.log('openPicker start, hasGoogle=' + !!window.google + ' hasPicker=' + !!(window.google && google.picker) + ' origin=' + window.location.origin);
      if (!window.google || !google.picker) {
        reportError('Google Picker API не загрузился');
        return;
      }
      var w = Math.max(window.innerWidth || 360, 320);
      var h = Math.max(window.innerHeight || 640, 400);
      var builder = new google.picker.PickerBuilder()
        .setLocale('ru')
        .setOrigin('https://gemini.google.com')
        .setAuthUser(String(ACCOUNT_INDEX))
        .setSize(w, h)
        .setTitle('$title')
        .setCallback(function(data) {
          try {
            if (!data) return;
            var action = data[google.picker.Response.ACTION] || data.action;
            console.log('picker callback action=' + action);
            if (action === google.picker.Action.LOADED) {
              var el = document.getElementById('status');
              if (el) el.style.display = 'none';
              forcePickerFullScreen();
              dumpDom('LOADED');
              AndroidPicker.onLoaded();
            } else if (action === google.picker.Action.PICKED) {
              var docs = data[google.picker.Response.DOCUMENTS] || data.docs || [];
              if (docs.length > 0) {
                var d = docs[0];
                var payload = {
                  id: d[google.picker.Document.ID] || d.id || '',
                  name: d[google.picker.Document.NAME] || d.name || '',
                  mimeType: d[google.picker.Document.MIME_TYPE] || d.mimeType || '',
                  url: d[google.picker.Document.URL] || d.url || '',
                  iconUrl: d[google.picker.Document.ICON_URL] || d.iconUrl || '',
                  sizeBytes: d[google.picker.Document.SIZE_BYTES] || d.sizeBytes || 0
                };
                AndroidPicker.onPicked(JSON.stringify(payload));
              }
            } else if (action === google.picker.Action.CANCEL) {
              AndroidPicker.onCancelled();
            }
          } catch (cbErr) {
            reportError(cbErr.message || cbErr);
          }
        });

      if (IS_PHOTOS) {
        builder.addView(new google.picker.View(google.picker.ViewId.PHOTOS));
        builder.addView(new google.picker.View(google.picker.ViewId.PHOTO_ALBUMS));
      } else {
        var docsView = new google.picker.DocsView(google.picker.ViewId.DOCS)
          .setIncludeFolders(true)
          .setSelectFolderEnabled(false);
        builder.addView(docsView);
        builder.addView(new google.picker.View(google.picker.ViewId.RECENTLY_PICKED));
      }

      pickerInstance = builder.build();
      pickerInstance.setVisible(true);
      forcePickerFullScreen();
      console.log('pickerInstance.setVisible(true) called');
      setTimeout(function() { forcePickerFullScreen(); dumpDom('AFTER_1S'); }, 1000);
      setTimeout(function() { forcePickerFullScreen(); dumpDom('AFTER_3S'); }, 3000);
    } catch (e) {
      reportError(e.message || e);
    }
  }

  function onApiLoad() {
    try {
      console.log('api.js loaded, hasGapi=' + !!window.gapi);
      gapi.load('picker', {
        callback: openPicker,
        onerror: function() { reportError('Не удалось загрузить модуль picker'); },
        timeout: 15000,
        ontimeout: function() { reportError('Таймаут загрузки Google Picker'); }
      });
    } catch (e) {
      reportError(e.message || e);
    }
  }
</script>
<script src="https://apis.google.com/js/api.js" onload="onApiLoad()" onerror="reportError('Не удалось загрузить apis.google.com')"></script>
</body>
</html>
    """.trimIndent()
}

/**
 * Full-screen official Google Picker dialog for Google Drive and Google Photos,
 * hosted on an intercepted https://gemini.google.com/__picker_host origin so
 * Google Picker v2 uses the app's active Google session cookies and returns
 * native Drive cosmoId / Photos mediaKey without downloading file bytes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GoogleDrivePickerDialog(
    mode: GooglePickerMode = GooglePickerMode.DRIVE,
    accountIndex: Int = 0,
    onFilePicked: (DrivePickedFile) -> Unit,
    onDismiss: () -> Unit
) {
    var isLoading by remember { mutableStateOf(true) }
    var errorText by remember { mutableStateOf<String?>(null) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val pickerHtml = remember(mode, accountIndex) { buildOfficialPickerHtml(mode, accountIndex) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (mode == GooglePickerMode.PHOTOS) {
                                GooglePhotosIcon(Modifier.size(22.dp))
                            } else {
                                GoogleDriveIcon(Modifier.size(22.dp))
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                if (mode == GooglePickerMode.PHOTOS) "Google Фото" else "Google Диск",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Закрыть")
                        }
                    }
                )
            }
        ) { padding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            setBackgroundColor(android.graphics.Color.parseColor("#131314"))
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)

                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.useWideViewPort = false
                            settings.loadWithOverviewMode = false
                            settings.javaScriptCanOpenWindowsAutomatically = true
                            settings.setSupportMultipleWindows(false)
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                            settings.userAgentString = com.gemini.hw.core.network.GeminiWebClient.USER_AGENT

                            addJavascriptInterface(object {
                                @JavascriptInterface
                                fun onLoaded() {
                                    Log.d("GooglePickerWV", "AndroidPicker.onLoaded()")
                                    mainHandler.post {
                                        isLoading = false
                                        errorText = null
                                    }
                                }

                                @JavascriptInterface
                                fun onPicked(jsonStr: String) {
                                    Log.d("GooglePickerWV", "Picked: $jsonStr")
                                    mainHandler.post {
                                        try {
                                            val obj = JSONObject(jsonStr)
                                            val id = obj.optString("id", "")
                                            val rawName = obj.optString("name", "")
                                            val mime = obj.optString("mimeType", "")
                                                .ifBlank { if (mode == GooglePickerMode.PHOTOS) "image/jpeg" else "application/octet-stream" }
                                            val url = obj.optString("url", "")
                                            val iconUrl = obj.optString("iconUrl", "").takeIf { it.startsWith("https://") }
                                            val sizeBytes = obj.optLong("sizeBytes", 0L)
                                            if (id.isNotBlank()) {
                                                onFilePicked(
                                                    DrivePickedFile(
                                                        id = id,
                                                        name = rawName.ifBlank { if (mode == GooglePickerMode.PHOTOS) "photo.jpg" else "drive_file" },
                                                        mimeType = mime,
                                                        url = url.ifBlank {
                                                            if (mode == GooglePickerMode.DRIVE) "https://drive.google.com/file/d/$id/view" else ""
                                                        },
                                                        directImageUrl = if (mode == GooglePickerMode.PHOTOS) (url.takeIf { it.startsWith("https://") } ?: iconUrl) else iconUrl,
                                                        source = mode,
                                                        sizeBytes = sizeBytes
                                                    )
                                                )
                                                onDismiss()
                                            }
                                        } catch (e: Exception) {
                                            Log.e("GooglePickerWV", "Parse picked error: ${e.message}")
                                        }
                                    }
                                }

                                @JavascriptInterface
                                fun onCancelled() {
                                    mainHandler.post { onDismiss() }
                                }

                                @JavascriptInterface
                                fun onError(msg: String) {
                                    Log.e("GooglePickerWV", "Picker error: $msg")
                                    mainHandler.post {
                                        isLoading = false
                                        errorText = msg
                                    }
                                }
                            }, "AndroidPicker")

                            webChromeClient = object : WebChromeClient() {
                                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                    Log.d("GooglePickerWV", "JS[${consoleMessage?.messageLevel()}]: ${consoleMessage?.message()}")
                                    return super.onConsoleMessage(consoleMessage)
                                }
                            }

                            webViewClient = object : WebViewClient() {
                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): WebResourceResponse? {
                                    val reqUrl = request?.url?.toString() ?: return null
                                    if (reqUrl.startsWith(PICKER_HOST_URL)) {
                                        return WebResourceResponse(
                                            "text/html",
                                            "UTF-8",
                                            200,
                                            "OK",
                                            mapOf("Cache-Control" to "no-store"),
                                            ByteArrayInputStream(pickerHtml.toByteArray(Charsets.UTF_8))
                                        )
                                    }
                                    return super.shouldInterceptRequest(view, request)
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    Log.d("GooglePickerWV", "onPageFinished: $url")
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: android.webkit.WebResourceError?
                                ) {
                                    Log.e("GooglePickerWV", "onReceivedError url=${request?.url} code=${error?.errorCode} desc=${error?.description}")
                                }

                                override fun onReceivedHttpError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    errorResponse: WebResourceResponse?
                                ) {
                                    Log.e("GooglePickerWV", "onReceivedHttpError url=${request?.url} status=${errorResponse?.statusCode}")
                                }
                            }

                            loadUrl("$PICKER_HOST_URL?mode=${mode.name}&u=$accountIndex")
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )

                if (isLoading) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                    )
                }

                errorText?.let { err ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(12.dp),
                        shape = MaterialTheme.shapes.medium
                    ) {
                        Text(
                            text = err,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }
        }
    }
}
