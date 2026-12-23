package com.gemini.hw.nativeapp.ui.components

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.net.URLEncoder

enum class GooglePickerMode {
    DRIVE,
    PHOTOS
}

data class DrivePickedFile(
    val id: String,
    val name: String,
    val mimeType: String,
    val url: String
)

/**
 * Native dialog embedding Google's official Picker v2 (`docs.google.com/picker/v2/home`)
 * for both Google Drive and Google Photos using the app's active WebView Google session cookies.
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

    val pickerHtml = remember(mode, accountIndex) {
        val nowSec = System.currentTimeMillis() / 1000L
        val reqJson = if (mode == GooglePickerMode.PHOTOS) {
            """["ireq",[null,[null,null,null,null],[1,1,1],null,10,[1],null,"https://docs.google.com/picker/v2/","Google Фото","ru",null,null,null,null,null,null,null,null,null,["https://gemini.google.com",":0",2,2,[$nowSec,0],[$nowSec,0],[$nowSec,0]],null,null,80,"insert-drive-image",null,null,"https://gemini.google.com",null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[1,1]],[[11,null,[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[1]],null,null,null,null,"Фото",null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,11],[12,null,[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[1]],null,null,null,null,"Альбомы",null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,12]]]"""
        } else {
            """["ireq",[null,[null,null,null,["application/vnd.google-gemini.gem"]],[1,1,1],null,10,[1],null,"https://docs.google.com/picker/v2/","Выбрать файлы","ru",null,null,null,null,null,null,null,null,null,["https://gemini.google.com",":0",2,2,[$nowSec,0],[$nowSec,0],[$nowSec,0]],null,null,80,"insert-drive-image",null,null,"https://gemini.google.com",null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[1,1]],[[2,null,[null,null,[10,2],1,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[1]],null,null,null,null,"Недавние",null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,4],[2,null,["root",null,[4,1],1,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[1]],null,null,null,null,"Мой диск",null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,2],[2,null,[null,null,[7,2],1,1,null,null,null,null,null,null,null,null,null,null,null,null,null,[1]],null,null,null,null,"Доступные мне",null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,3],[2,null,[null,null,[4,1],1,null,null,1,null,null,null,null,null,null,null,null,null,null,null,[1]],null,null,null,null,"Помеченные",null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,7]]]"""
        }
        val encReq = URLEncoder.encode(reqJson, "UTF-8")
        val rpcToken = (10000000..99999999).random()
        val frameId = "I0_${System.currentTimeMillis()}"
        val iframeUrl = "https://docs.google.com/picker/v2/home?req=$encReq&hl=ru&authuser=$accountIndex&parent=https%3A%2F%2Fgemini.google.com&usegapi=1#id=$frameId&_gfid=$frameId&parent=https%3A%2F%2Fgemini.google.com&pfname=&rpctoken=$rpcToken"
        """
        <!DOCTYPE html>
        <html>
        <head>
          <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0">
          <style>
            html, body { margin: 0; padding: 0; width: 100%; height: 100%; background: #131314; overflow: hidden; }
            iframe { width: 100%; height: 100%; border: 0; background: #131314; }
          </style>
        </head>
        <body>
          <iframe id="pickerFrame" src="$iframeUrl" allow="clipboard-read; clipboard-write"></iframe>
          <script>
            function tryExtractPicked(obj) {
              if (!obj) return false;
              if (typeof obj === 'string') {
                try { return tryExtractPicked(JSON.parse(obj)); } catch (e) { return false; }
              }
              if (Array.isArray(obj)) {
                for (var i = 0; i < obj.length; i++) {
                  if (tryExtractPicked(obj[i])) return true;
                }
                return false;
              }
              if (typeof obj === 'object') {
                if (obj.action === 'cancel') {
                  if (window.AndroidDrivePicker) window.AndroidDrivePicker.onCancel();
                  return true;
                }
                if (obj.action === 'picked' && Array.isArray(obj.docs) && obj.docs.length > 0) {
                  var d = obj.docs[0];
                  if (window.AndroidDrivePicker) {
                    window.AndroidDrivePicker.onFilePicked(
                      String(d.id || ''),
                      String(d.name || 'Файл Google Диска'),
                      String(d.mimeType || 'application/octet-stream'),
                      String(d.url || ('https://drive.google.com/file/d/' + (d.id || '') + '/view'))
                    );
                  }
                  return true;
                }
                // Check nested fields (gapi rpc envelope)
                var keys = Object.keys(obj);
                for (var k = 0; k < keys.length; k++) {
                  if (tryExtractPicked(obj[keys[k]])) return true;
                }
              }
              return false;
            }

            window.addEventListener('message', function(ev) {
              try {
                tryExtractPicked(ev.data);
              } catch (e) {}
            }, false);
          </script>
        </body>
        </html>
        """.trimIndent()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (mode == GooglePickerMode.PHOTOS) Icons.Default.PhotoLibrary else Icons.Default.Cloud,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                if (mode == GooglePickerMode.PHOTOS) "Google Фото" else "Google Диск",
                                fontWeight = FontWeight.SemiBold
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
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)

                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.userAgentString = com.gemini.hw.core.network.GeminiWebClient.USER_AGENT

                            addJavascriptInterface(object {
                                @JavascriptInterface
                                fun onFilePicked(id: String, name: String, mimeType: String, url: String) {
                                    post {
                                        onFilePicked(DrivePickedFile(id, name, mimeType, url))
                                        onDismiss()
                                    }
                                }

                                @JavascriptInterface
                                fun onCancel() {
                                    post { onDismiss() }
                                }
                            }, "AndroidDrivePicker")

                            webChromeClient = WebChromeClient()
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    isLoading = false
                                }
                            }

                            loadDataWithBaseURL(
                                "https://gemini.google.com/",
                                pickerHtml,
                                "text/html",
                                "UTF-8",
                                null
                            )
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
            }
        }
    }
}
