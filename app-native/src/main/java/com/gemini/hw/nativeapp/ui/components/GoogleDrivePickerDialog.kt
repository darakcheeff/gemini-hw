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

/**
 * Builds the host HTML for Google Picker v2 (docs.google.com/picker/v2/home) using gapi.iframes,
 * matching gemini.google.com's exact Dark Mode Material 3 Picker configuration for both
 * Google Photos (real photos + albums) and Google Drive (Recent / My Drive / Shared / Starred).
 */
private fun buildPickerV2Html(mode: GooglePickerMode, accountIndex: Int): String {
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
    z-index: 10; pointer-events: none;
  }
  #picker-root {
    position: fixed; top: 0; left: 0; width: 100vw; height: 100vh;
    background: #131314;
  }
  #picker-root iframe {
    display: block !important;
    width: 100vw !important;
    height: 100vh !important;
    border: none !important;
  }
</style>
</head>
<body>
<div id="status">Загрузка $title…</div>
<div id="picker-root" class="picker-api-container content-library dark-mode"></div>
<script>
  var ACCOUNT_INDEX = $accountIndex;
  var IS_PHOTOS = $isPhotos;
  var pickerIframe = null;

  function reportError(msg) {
    var el = document.getElementById('status');
    if (el) { el.style.display = 'flex'; el.textContent = 'Ошибка: ' + msg; }
    try { AndroidPicker.onError(String(msg)); } catch (e) {}
  }

  function buildIreq() {
    var tsSec = Math.floor(Date.now() / 1000);
    var ts = [tsSec, 0];
    if (IS_PHOTOS) {
      return [
        "ireq",
        [
          null, null, [1, null, 1], null, 10, [ACCOUNT_INDEX], null,
          "https://docs.google.com/picker/v2/",
          "Google Фото", "ru",
          null, null, null, null, null, null, null, null, null,
          ["https://gemini.google.com", ":0", 1, 2, ts, ts, ts],
          null, null, 80, "insert-drive-image", null, null,
          "https://gemini.google.com",
          null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
          [1, 1]
        ],
        [
          [3, null, null, null, null, [null, 1, 1, null, 1], null, "Фото",
            null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 10],
          [3, null, null, null, null, [null, null, 2, null, 1], null, "Альбомы",
            null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 11]
        ]
      ];
    } else {
      return [
        "ireq",
        [
          null,
          [null, null, null, [
            "application/vnd.google-gsuite.encrypted; content=\"application/vnd.google-gsuite.document-blob\"",
            "application/vnd.google-gsuite.encrypted; content=\"application/vnd.google-gsuite.spreadsheet-blob\"",
            "application/vnd.google-gsuite.encrypted; content=\"application/vnd.google-gsuite.presentation-blob\"",
            "application/vnd.google-gsuite.encrypted; content=\"application/vnd.google-apps.document\"",
            "application/vnd.google-gsuite.encrypted; content=\"application/vnd.google-apps.spreadsheet\"",
            "application/vnd.google-gsuite.encrypted; content=\"application/vnd.google-apps.presentation\"",
            "application/vnd.google-gemini.gem"
          ]],
          [1, 1, 1], null, 10, [ACCOUNT_INDEX], null,
          "https://docs.google.com/picker/v2/",
          "Выбрать файлы", "ru",
          null, null, null, null, null, null, null, null, null,
          ["https://gemini.google.com", ":1", 1, 2, ts, ts, ts],
          null, null, 80, "insert-drive-image", null, null,
          "https://gemini.google.com",
          null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
          [1, 1]
        ],
        [
          [2, null, [null, null, [10, 2], 1, null, null, null, null, null, null, null, null, null, null, null, null, null, null, [1]], null, null, null, null, "Недавние", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 4],
          [2, null, ["root", null, [4, 1], 1, null, null, null, null, null, null, null, null, null, null, null, null, null, null, [1]], null, null, null, null, "Мой диск", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 2],
          [2, null, [null, null, null, null, null, null, null, null, null, null, 1, null, null, null, null, null, null, null, [1]], null, null, null, null, "Общие диски", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 8],
          [2, null, [null, null, [7, 2], 1, 1, null, null, null, null, null, null, null, null, null, null, null, null, null, [1]], null, null, null, null, "Доступные мне", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 3],
          [2, null, [null, null, [4, 1], 1, null, null, 1, null, null, null, null, null, null, null, null, null, null, null, [1]], null, null, null, null, "Помеченные", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 7]
        ]
      ];
    }
  }

  var pickerFilter = null;

  function sendPickerCmd(arr) {
    try {
      if (pickerIframe && pickerFilter) {
        pickerIframe.send("picker-message-handler", { "iframe-command": JSON.stringify(arr) }, undefined, pickerFilter);
      }
    } catch (e) {
      console.log("sendPickerCmd err: " + e);
    }
  }

  function ensureIframeSized(tag) {
    try {
      var frames = document.querySelectorAll("#picker-root iframe, iframe");
      for (var i = 0; i < frames.length; i++) {
        var f = frames[i];
        f.removeAttribute("height");
        f.removeAttribute("width");
        f.style.setProperty("display", "block", "important");
        f.style.setProperty("position", "fixed", "important");
        f.style.setProperty("top", "0px", "important");
        f.style.setProperty("left", "0px", "important");
        f.style.setProperty("width", window.innerWidth + "px", "important");
        f.style.setProperty("height", window.innerHeight + "px", "important");
        f.style.setProperty("border", "none", "important");
        var r = f.getBoundingClientRect();
        console.log("IFRAME[" + tag + "] w=" + Math.round(r.width) + " h=" + Math.round(r.height) + " src=" + (f.src || "").slice(0, 80));
      }
    } catch (e) {}
  }

  function handleIframeCommand(msg) {
    try {
      var raw = msg && msg["iframe-command"];
      if (!raw) return;
      var cmdArr = (typeof raw === "string") ? JSON.parse(raw) : raw;
      if (!Array.isArray(cmdArr)) return;
      var op = cmdArr[0];
      console.log("picker-v2 cmd=" + op);
      if (op === 4) {
        var el = document.getElementById("status");
        if (el) el.style.display = "none";
        ensureIframeSized("LOADED");
        sendPickerCmd([7, null, null, null, 1, 0, null, null, null, null, null, null, 1]);
        AndroidPicker.onLoaded();
      } else if (op === 3) {
        AndroidPicker.onCancelled();
      } else if (op === 1) {
        var age = cmdArr[1];
        if (!Array.isArray(age)) {
          AndroidPicker.onCancelled();
          return;
        }
        var status = age[0];
        var items = age[1];
        if (status === 2 || !Array.isArray(items) || items.length === 0) {
          AndroidPicker.onCancelled();
          return;
        }
        var item = items[0];
        var idField = item[0];
        var id = Array.isArray(idField) ? (idField[0] || "") : (idField || "");
        var name = item[1] || "";
        var mimeType = item[6] || "";
        var url = item[7] || "";
        var thumbUrl = item[19] || "";
        var sizeBytes = Number(item[22] || 0) || 0;
        var payload = {
          id: String(id),
          name: String(name),
          mimeType: String(mimeType),
          url: String(url),
          thumbnailUrl: String(thumbUrl),
          sizeBytes: sizeBytes
        };
        console.log("picker-v2 picked=" + JSON.stringify(payload));
        AndroidPicker.onPicked(JSON.stringify(payload));
      }
    } catch (e) {
      console.log("handleIframeCommand err: " + e);
    }
  }

  function openPickerV2() {
    try {
      if (!window.gapi || !gapi.iframes) {
        reportError("gapi.iframes не загрузился");
        return;
      }
      var container = document.getElementById("picker-root");
      var ireq = buildIreq();
      pickerFilter = gapi.iframes.makeWhiteListIframesFilter(["https://docs.google.com"]);
      var handlers = {};
      handlers["host-message-handler"] = handleIframeCommand;

      pickerIframe = gapi.iframes.getContext().openChild({
        url: "https://docs.google.com/picker/v2/home",
        where: container,
        queryParams: {
          req: JSON.stringify(ireq),
          hl: "ru",
          authuser: String(ACCOUNT_INDEX),
          parent: "https://gemini.google.com"
        },
        messageHandlers: handlers,
        messageHandlersFilter: pickerFilter,
        attributes: {
          style: "display:block;width:100%;height:100%;border:none;"
        }
      });
      console.log("picker-v2 openChild called");
      ensureIframeSized("OPEN");
      sendPickerCmd([10]);
      sendPickerCmd([7, null, null, null, 1, 0, null, null, null, null, null, null, 0]);
      setTimeout(function() {
        ensureIframeSized("T1S");
        sendPickerCmd([7, null, null, null, 1, 0, null, null, null, null, null, null, 1]);
      }, 1200);
      setTimeout(function() {
        var el = document.getElementById("status");
        if (el) el.style.display = "none";
        AndroidPicker.onLoaded();
      }, 4000);
    } catch (e) {
      reportError(e.message || e);
    }
  }

  function onApiLoad() {
    try {
      console.log("api.js loaded, loading gapi.iframes...");
      gapi.load("gapi.iframes", {
        callback: openPickerV2,
        onerror: function() { reportError("Не удалось загрузить gapi.iframes"); },
        timeout: 15000,
        ontimeout: function() { reportError("Таймаут загрузки Google Picker v2"); }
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
 * Full-screen official Google Picker v2 (Material 3 Dark Mode) dialog for Google Drive and Google Photos,
 * hosted on an intercepted https://gemini.google.com/__picker_host origin via gapi.iframes.
 * Uses the active Google session cookies (/u/$accountIndex/) and returns native Drive driveId /
 * Photos mediaKey + lh3 thumbnailUrl without downloading file bytes.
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
    val pickerHtml = remember(mode, accountIndex) { buildPickerV2Html(mode, accountIndex) }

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
                                    Log.d("GooglePickerWV", "PickerV2 onLoaded()")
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
                                            val thumbUrl = obj.optString("thumbnailUrl", "").takeIf { it.startsWith("https://") }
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
                                                        directImageUrl = thumbUrl ?: url.takeIf { mode == GooglePickerMode.PHOTOS && it.startsWith("https://") },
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
