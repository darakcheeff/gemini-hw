package com.gemini.hw.nativeapp.ui.components

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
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
 * Recognizable multicolor Google Drive triangle icon.
 */
@Composable
fun GoogleDriveIcon(modifier: Modifier = Modifier.size(24.dp)) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        // Left green ribbon
        val green = Path().apply {
            moveTo(w * 0.34f, h * 0.12f)
            lineTo(w * 0.50f, h * 0.40f)
            lineTo(w * 0.24f, h * 0.86f)
            lineTo(w * 0.08f, h * 0.58f)
            close()
        }
        drawPath(green, Color(0xFF0F9D58))

        // Right yellow ribbon
        val yellow = Path().apply {
            moveTo(w * 0.34f, h * 0.12f)
            lineTo(w * 0.66f, h * 0.12f)
            lineTo(w * 0.92f, h * 0.58f)
            lineTo(w * 0.60f, h * 0.58f)
            close()
        }
        drawPath(yellow, Color(0xFFF4B400))

        // Bottom blue ribbon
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

        // Top-right petal (Red)
        drawArc(
            color = Color(0xFFEA4335),
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(cx, cy - r),
            size = Size(r, r)
        )
        // Bottom-right petal (Blue)
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = 270f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(cx, cy),
            size = Size(r, r)
        )
        // Bottom-left petal (Green)
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = Offset(cx - r, cy),
            size = Size(r, r)
        )
        // Top-left petal (Yellow)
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

/**
 * Full-screen authenticated WebView browser for Google Drive and Google Photos
 * using the app's active Google session cookies (/u/$accountIndex/).
 * Lets the user browse, search, preview any file or photo and attach it with one tap.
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
    var currentUrl by remember { mutableStateOf("") }
    var currentTitle by remember { mutableStateOf("") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val startUrl = remember(mode, accountIndex) {
        if (mode == GooglePickerMode.PHOTOS) {
            "https://photos.google.com/u/$accountIndex/"
        } else {
            "https://drive.google.com/drive/u/$accountIndex/my-drive"
        }
    }

    val canAttach = remember(currentUrl, mode) {
        if (mode == GooglePickerMode.PHOTOS) {
            currentUrl.contains("photos.google.com") &&
                (currentUrl.contains("/photo/") || currentUrl.contains("/share/") || currentUrl.contains("/album/"))
        } else {
            currentUrl.contains("/file/d/") ||
                currentUrl.contains("docs.google.com/document/d/") ||
                currentUrl.contains("docs.google.com/spreadsheets/d/") ||
                currentUrl.contains("docs.google.com/presentation/d/") ||
                currentUrl.contains("drive.google.com/open?id=")
        }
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
                            if (mode == GooglePickerMode.PHOTOS) {
                                GooglePhotosIcon(Modifier.size(22.dp))
                            } else {
                                GoogleDriveIcon(Modifier.size(22.dp))
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    if (mode == GooglePickerMode.PHOTOS) "Google Фото" else "Google Диск",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 16.sp
                                )
                                Text(
                                    if (canAttach) "Нажмите «Прикрепить»" else "Откройте нужный файл или фото",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = {
                            val wv = webViewRef
                            if (wv != null && wv.canGoBack()) {
                                wv.goBack()
                            } else {
                                onDismiss()
                            }
                        }) {
                            Icon(
                                if (webViewRef?.canGoBack() == true) Icons.AutoMirrored.Filled.ArrowBack else Icons.Default.Close,
                                contentDescription = "Закрыть"
                            )
                        }
                    },
                    actions = {
                        if (canAttach) {
                            Button(
                                onClick = {
                                    val cleanName = currentTitle
                                        .replace(" - Google Диск", "")
                                        .replace(" - Google Drive", "")
                                        .replace(" - Google Таблицы", "")
                                        .replace(" - Google Документы", "")
                                        .replace(" - Google Презентации", "")
                                        .replace(" - Google Фото", "")
                                        .trim()
                                        .ifBlank { if (mode == GooglePickerMode.PHOTOS) "Фото из Google Фото" else "Файл Google Диска" }
                                    val mime = if (mode == GooglePickerMode.PHOTOS) "image/jpeg" else "application/octet-stream"
                                    val idMatch = Regex("""/d/([A-Za-z0-9_-]+)""").find(currentUrl)?.groupValues?.get(1)
                                        ?: currentUrl.hashCode().toString()
                                    onFilePicked(DrivePickedFile(idMatch, cleanName, mime, currentUrl))
                                    onDismiss()
                                },
                                shape = RoundedCornerShape(18.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.padding(end = 8.dp)
                            ) {
                                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Прикрепить", fontSize = 12.sp)
                            }
                        } else {
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Default.Close, contentDescription = "Закрыть")
                            }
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
                            webViewRef = this
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)

                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.setSupportMultipleWindows(false)
                            settings.userAgentString = com.gemini.hw.core.network.GeminiWebClient.USER_AGENT

                            webChromeClient = object : WebChromeClient() {
                                override fun onReceivedTitle(view: WebView?, title: String?) {
                                    if (!title.isNullOrBlank()) currentTitle = title
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    val u = request?.url?.toString() ?: return false
                                    currentUrl = u
                                    return false
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    isLoading = false
                                    if (!url.isNullOrBlank()) currentUrl = url
                                    val t = view?.title
                                    if (!t.isNullOrBlank()) currentTitle = t
                                }

                                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                                    if (!url.isNullOrBlank()) currentUrl = url
                                    val t = view?.title
                                    if (!t.isNullOrBlank()) currentTitle = t
                                }
                            }

                            loadUrl(startUrl)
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
