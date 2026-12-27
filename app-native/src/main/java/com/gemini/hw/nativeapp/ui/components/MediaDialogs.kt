package com.gemini.hw.nativeapp.ui.components

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.gemini.hw.core.network.GeminiWebClient
import com.gemini.hw.nativeapp.GeminiApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

private fun buildAuthorizedMediaClient(): OkHttpClient {
    val authRepo = GeminiApp.instance.authRepository
    val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val cm = CookieManager.getInstance()
            for (c in cookies) cm.setCookie(url.toString(), c.toString())
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val cm = CookieManager.getInstance()
            val raw = cm.getCookie(url.toString())
                ?: if (url.host.contains("google") || url.host.contains("ggpht")) authRepo.getCookieString() else null
            if (raw.isNullOrBlank()) return emptyList()
            return raw.split(";").mapNotNull { part ->
                val t = part.trim()
                if (t.isEmpty()) null else Cookie.parse(url, t)
            }
        }
    }
    return OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .followRedirects(true)
        .followSslRedirects(true)
        .addNetworkInterceptor { chain ->
            val orig = chain.request()
            val cmCookie = CookieManager.getInstance().getCookie(orig.url.toString())
            val fallbackCookie = authRepo.getCookieString()
            val combined = listOfNotNull(
                cmCookie?.takeIf { it.isNotBlank() },
                fallbackCookie.takeIf { it.isNotBlank() }
            ).joinToString("; ")
            val b = orig.newBuilder()
                .header("User-Agent", GeminiWebClient.USER_AGENT)
                .header("Referer", "https://gemini.google.com/")
            if (orig.header("Cookie").isNullOrBlank() && combined.isNotBlank()) {
                b.header("Cookie", combined)
            }
            chain.proceed(b.build())
        }
        .build()
}

suspend fun downloadMediaToCache(context: Context, url: String, fileName: String): Result<File> =
    withContext(Dispatchers.IO) {
        try {
            val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val target = File(context.cacheDir, "media_${url.hashCode()}_$safeName")
            if (target.exists() && target.length() > 1024) {
                return@withContext Result.success(target)
            }
            val client = buildAuthorizedMediaClient()
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(Exception("HTTP ${resp.code}"))
                }
                val body = resp.body ?: return@withContext Result.failure(Exception("Пустой ответ"))
                FileOutputStream(target).use { out ->
                    body.byteStream().copyTo(out)
                }
            }
            Result.success(target)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

suspend fun saveMediaToPublicStorage(
    context: Context,
    url: String,
    fileName: String,
    mimeType: String
): Result<String> = withContext(Dispatchers.IO) {
    try {
        val cached = downloadMediaToCache(context, url, fileName).getOrThrow()
        val displayName = "${System.currentTimeMillis()}_$fileName"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = when {
                mimeType.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                mimeType.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
            }
            val relDir = when {
                mimeType.startsWith("video/") -> Environment.DIRECTORY_MOVIES + "/Gemini"
                mimeType.startsWith("image/") -> Environment.DIRECTORY_PICTURES + "/Gemini"
                else -> Environment.DIRECTORY_DOWNLOADS
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
            }
            val uri = context.contentResolver.insert(collection, values)
                ?: return@withContext Result.failure(Exception("Не удалось создать файл"))
            context.contentResolver.openOutputStream(uri)?.use { out ->
                cached.inputStream().use { it.copyTo(out) }
            }
            Result.success(displayName)
        } else {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, displayName)
            cached.copyTo(outFile, overwrite = true)
            Result.success(outFile.name)
        }
    } catch (e: Exception) {
        Result.failure(e)
    }
}

@Composable
fun VideoPlayerDialog(
    videoFile: File,
    title: String,
    downloadUrl: String?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isSaving by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            AndroidView(
                factory = { ctx ->
                    VideoView(ctx).apply {
                        val mc = MediaController(ctx)
                        mc.setAnchorView(this)
                        setMediaController(mc)
                        setVideoURI(Uri.fromFile(videoFile))
                        setOnPreparedListener { mp ->
                            mp.isLooping = true
                            start()
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.Center)
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!downloadUrl.isNullOrBlank()) {
                        IconButton(
                            onClick = {
                                if (!isSaving) {
                                    isSaving = true
                                    scope.launch {
                                        val res = saveMediaToPublicStorage(context, downloadUrl, title, "video/mp4")
                                        isSaving = false
                                        Toast.makeText(
                                            context,
                                            if (res.isSuccess) "Видео сохранено: ${res.getOrNull()}" else "Ошибка сохранения: ${res.exceptionOrNull()?.message}",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            },
                            modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape)
                        ) {
                            Icon(Icons.Default.Download, contentDescription = "Скачать", tint = Color.White)
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Закрыть", tint = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
fun FullscreenImageDialog(
    imageModel: Any,
    title: String,
    downloadUrl: String?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isSaving by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            AsyncImage(
                model = imageModel,
                contentDescription = title,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .align(Alignment.Center)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.End
            ) {
                if (!downloadUrl.isNullOrBlank()) {
                    IconButton(
                        onClick = {
                            if (!isSaving) {
                                isSaving = true
                                scope.launch {
                                    val res = saveMediaToPublicStorage(context, downloadUrl, title.ifBlank { "gemini_image.jpg" }, "image/jpeg")
                                    isSaving = false
                                    Toast.makeText(
                                        context,
                                        if (res.isSuccess) "Сохранено: ${res.getOrNull()}" else "Ошибка сохранения: ${res.exceptionOrNull()?.message}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        },
                        modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape)
                    ) {
                        Icon(Icons.Default.Download, contentDescription = "Скачать", tint = Color.White)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape)
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Закрыть", tint = Color.White)
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskBrowserDialog(
    url: String,
    title: String = "Режим «Задача» (Браузер)",
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Закрыть")
                        }
                    }
                )
            }
        ) { innerPadding ->
            var isLoadingPage by remember { mutableStateOf(true) }
            var webViewRef by remember { mutableStateOf<WebView?>(null) }
            DisposableEffect(Unit) {
                onDispose {
                    try {
                        webViewRef?.stopLoading()
                        webViewRef?.destroy()
                    } catch (_: Exception) {}
                    webViewRef = null
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            webViewRef = this
                            setBackgroundColor(android.graphics.Color.parseColor("#131314"))
                            setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.databaseEnabled = true
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.cacheMode = WebSettings.LOAD_DEFAULT
                            settings.mediaPlaybackRequiresUserGesture = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            settings.userAgentString = GeminiWebClient.USER_AGENT
                            webChromeClient = object : WebChromeClient() {
                                override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage?): Boolean {
                                    if (consoleMessage != null) {
                                        android.util.Log.d(
                                            "TaskBrowser",
                                            "[${consoleMessage.messageLevel()}] ${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})"
                                        )
                                    }
                                    return super.onConsoleMessage(consoleMessage)
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                    super.onPageStarted(view, url, favicon)
                                    isLoadingPage = true
                                }
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    isLoadingPage = false
                                }
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean = false
                            }
                            loadUrl(url)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
                if (isLoadingPage) {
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
