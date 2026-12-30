package com.gemini.hw.nativeapp.network

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.gemini.hw.core.model.Attachment
import com.gemini.hw.core.model.ChatMessage
import com.gemini.hw.core.model.MessageRole
import com.gemini.hw.core.network.GeminiWebClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Browser-identical WebChannel bridge backed by a single warm hidden Android [WebView].
 *
 * Uses the exact same authenticated Google session in [CookieManager] as [GeminiWebClient]
 * and lets the official Gemini web client handle `processSession` (streaming, thoughts,
 * conversation IDs, and session tokens) while forwarding progressive chunks into our
 * native Compose [Flow]<[ChatMessage]>.
 */
class WebViewGeminiBridge(
    private val context: Context,
    private val geminiClient: GeminiWebClient
) {
    companion object {
        private const val TAG = "WebViewGeminiBridge"
        private const val JS_INTERFACE_NAME = "AndroidGeminiBridge"
        private const val EDITOR_WAIT_TIMEOUT_MS = 10_000L
        private const val FIRST_TOKEN_TIMEOUT_MS = 25_000L
        private const val MAX_GENERATION_MS = 180_000L
        private const val POLL_INTERVAL_MS = 150L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var lastAccountIndex: Int = -1
    private val isPageReady = AtomicBoolean(false)
    private val currentUrlRef = AtomicReference("")
    private val activeCallback = AtomicReference<((String) -> Unit)?>(null)

    private fun appBaseUrl(accountIndex: Int): String = "https://gemini.google.com/u/$accountIndex/app"

    fun prewarm() {
        mainHandler.post {
            try {
                ensureWebView()
            } catch (e: Exception) {
                Log.w(TAG, "prewarm failed: ${e.message}")
            }
        }
    }

    fun resetForAccountSwitch() {
        mainHandler.post {
            try {
                activeCallback.set(null)
                isPageReady.set(false)
                currentUrlRef.set("")
                webView?.stopLoading()
                webView?.destroy()
                webView = null
                lastAccountIndex = -1
            } catch (e: Exception) {
                Log.w(TAG, "resetForAccountSwitch failed: ${e.message}")
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private fun ensureWebView(): WebView {
        val accountIndex = geminiClient.getActiveAccountIndex()
        val existing = webView
        if (existing != null && lastAccountIndex == accountIndex) {
            return existing
        }
        try {
            existing?.stopLoading()
            existing?.destroy()
        } catch (_: Exception) {}

        val wv = WebView(context.applicationContext).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.userAgentString = GeminiWebClient.USER_AGENT

            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(this, true)

            addJavascriptInterface(object {
                @JavascriptInterface
                fun onUpdate(json: String) {
                    activeCallback.get()?.invoke(json)
                }
            }, JS_INTERFACE_NAME)

            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    val safeUrl = url.orEmpty()
                    currentUrlRef.set(safeUrl)
                    if (safeUrl.contains("gemini.google.com") && !safeUrl.contains("accounts.google.com")) {
                        isPageReady.set(true)
                        CookieManager.getInstance().flush()
                        view?.evaluateJavascript(
                            "(function(){ var w = window.WIZ_global_data; return w ? JSON.stringify({SNlM0e: w.SNlM0e || w.thykhd || '', FdrFJe: w.FdrFJe || '', cfb2h: w.cfb2h || '', qKIAYe: w.qKIAYe || '', Ylro7b: w.Ylro7b || '', PI9WOb: w.PI9WOb || ''}) : ''; })()"
                        ) { jsRes ->
                            if (!jsRes.isNullOrBlank() && jsRes != "null" && jsRes != "\"\"") {
                                geminiClient.applyWizTokensJson(jsRes)
                            }
                        }
                    } else if (safeUrl.contains("accounts.google.com")) {
                        isPageReady.set(false)
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val url = request?.url?.toString().orEmpty()
                    return !url.contains("google.com")
                }
            }
        }
        webView = wv
        lastAccountIndex = accountIndex
        isPageReady.set(false)
        val initialUrl = appBaseUrl(accountIndex)
        currentUrlRef.set(initialUrl)
        wv.loadUrl(initialUrl)
        Log.d(TAG, "Warm WebView created and loading $initialUrl")
        return wv
    }

    private suspend fun evalJs(wv: WebView, script: String): String =
        withContext(Dispatchers.Main) {
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                try {
                    wv.evaluateJavascript(script) { value ->
                        if (cont.isActive) cont.resume(value ?: "null") {}
                    }
                } catch (e: Exception) {
                    if (cont.isActive) cont.resume("ERROR:${e.message}") {}
                }
            }
        }

    private fun unquoteJsString(raw: String): String {
        val t = raw.trim()
        if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            return try {
                JSONObject("{\"v\":$t}").getString("v")
            } catch (_: Exception) {
                t.substring(1, t.length - 1)
            }
        }
        return t
    }

    fun sendMessageStream(
        conversationId: String?,
        prompt: String,
        modelId: String? = null,
        isTaskMode: Boolean = false,
        attachments: List<Attachment> = emptyList(),
        onStageUpdate: ((String?) -> Unit)? = null
    ): Flow<ChatMessage> = callbackFlow {
        val messageId = "m_" + System.currentTimeMillis()
        val accountIndex = geminiClient.getActiveAccountIndex()
        val rawCid = conversationId?.trim()?.removePrefix("c_").orEmpty()
        val targetUrl = if (rawCid.isNotBlank()) {
            "${appBaseUrl(accountIndex)}/$rawCid"
        } else {
            appBaseUrl(accountIndex)
        }

        val wv = withContext(Dispatchers.Main) { ensureWebView() }

        // Navigate only if needed (Gemini web URLs are /app/<hex>, WITHOUT the "c_" prefix)
        val curUrl = withContext(Dispatchers.Main) { wv.url.orEmpty() }
        val needsNav = when {
            rawCid.isNotBlank() -> !curUrl.contains("/app/$rawCid")
            curUrl.matches(Regex(""".*/app/[0-9a-fA-F]{10,}.*""")) -> true
            curUrl.isBlank() || !curUrl.contains("gemini.google.com") -> true
            else -> false
        }
        if (needsNav) {
            Log.d(TAG, "Navigating warm WebView to $targetUrl (was $curUrl)")
            withContext(Dispatchers.Main) {
                isPageReady.set(false)
                wv.loadUrl(targetUrl)
            }
            // Wait for the new page to actually start/finish loading so we never send into the dying old DOM
            val navStart = System.currentTimeMillis()
            while (!isPageReady.get() && (System.currentTimeMillis() - navStart) < EDITOR_WAIT_TIMEOUT_MS) {
                delay(120)
            }
        }

        // Wait for editor to be ready
        val waitStart = System.currentTimeMillis()
        var editorReady = false
        while (System.currentTimeMillis() - waitStart < EDITOR_WAIT_TIMEOUT_MS) {
            val state = unquoteJsString(
                evalJs(
                    wv,
                    """
                    (function(){
                      if (location.href.includes('accounts.google.com')) return 'AUTH_REQUIRED';
                      var ed = document.querySelector('div[contenteditable="true"], rich-textarea div[contenteditable="true"], textarea');
                      return ed ? 'READY' : 'WAIT';
                    })()
                    """.trimIndent()
                )
            )
            if (state == "AUTH_REQUIRED") {
                throw IllegalStateException("WebView redirected to accounts.google.com")
            }
            if (state == "READY") {
                editorReady = true
                break
            }
            delay(150)
        }
        if (!editorReady) {
            throw IllegalStateException("Gemini WebView editor not ready within ${EDITOR_WAIT_TIMEOUT_MS}ms")
        }

        // Record count of existing model responses before sending
        val beforeCountRaw = unquoteJsString(
            evalJs(wv, "String(document.querySelectorAll('model-response, message-content').length)")
        )
        val beforeCount = beforeCountRaw.toIntOrNull() ?: 0
        val beforeMrCountRaw = unquoteJsString(
            evalJs(wv, "String(document.querySelectorAll('model-response').length)")
        )
        val beforeMrCount = beforeMrCountRaw.toIntOrNull() ?: 0

        // Attach local files directly into the WebView composer via JS DataTransfer + paste/drop
        if (attachments.isNotEmpty()) {
            val attachStart = System.currentTimeMillis()
            // Clear any stale unsubmitted attachment chips first
            evalJs(
                wv,
                """
                (function(){
                  var rm = document.querySelectorAll('button[aria-label*="Удалить"], button[aria-label*="Remove file"], button[aria-label*="Remove image"]');
                  for (var i = 0; i < rm.length; i++) { try { rm[i].click(); } catch(e) {} }
                  return 'CLEARED:' + rm.length;
                })()
                """.trimIndent()
            )
            var attachedOk = 0
            attachments.forEachIndexed { idx, att ->
                onStageUpdate?.invoke("Загрузка файла (${idx + 1}/${attachments.size})...")
                val localUri = att.localUri ?: return@forEachIndexed
                val bytes = try {
                    val uri = Uri.parse(localUri)
                    if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                        java.io.File(uri.path!!).readBytes()
                    } else {
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed reading attachment ${att.name}: ${e.message}")
                    null
                }
                if (bytes == null || bytes.isEmpty()) {
                    throw IllegalStateException("Cannot read local attachment ${att.name}")
                }
                val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                val safeName = JSONObject.quote(att.name.ifBlank { "file_${idx + 1}" })
                val safeMime = JSONObject.quote(att.mimeType.ifBlank { "application/octet-stream" })
                val injectJs = """
                    (function(){
                      try {
                        var bin = atob('$b64');
                        var arr = new Uint8Array(bin.length);
                        for (var i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
                        var file = new File([arr], $safeName, { type: $safeMime });
                        var dt = new DataTransfer();
                        dt.items.add(file);
                        var ed = document.querySelector('rich-textarea div[contenteditable="true"], div[contenteditable="true"], textarea');
                        if (!ed) return 'NO_EDITOR';
                        ed.focus();
                        var pasteEv = new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true });
                        ed.dispatchEvent(pasteEv);
                        return 'PASTED';
                      } catch(e) {
                        return 'ERR:' + e.message;
                      }
                    })()
                """.trimIndent()
                val res = unquoteJsString(evalJs(wv, injectJs))
                if (res != "PASTED") {
                    throw IllegalStateException("WebView attach failed for ${att.name}: $res")
                }
                attachedOk++
                delay(250)
            }

            // Wait for Gemini's composer to finish uploading all attached files (send button enabled, no upload spinner)
            val uploadWaitStart = System.currentTimeMillis()
            while (System.currentTimeMillis() - uploadWaitStart < 25_000L) {
                val upState = unquoteJsString(
                    evalJs(
                        wv,
                        """
                        (function(){
                          var spinners = document.querySelectorAll('mat-progress-spinner, .upload-progress, [role="progressbar"]');
                          var uploading = false;
                          for (var i = 0; i < spinners.length; i++) {
                            if (spinners[i].offsetParent !== null) { uploading = true; break; }
                          }
                          var previews = document.querySelectorAll('uploader-file-preview, file-preview, img.preview-image, [data-test-id*="file-preview"], .file-preview-container');
                          return JSON.stringify({ uploading: uploading, previews: previews.length });
                        })()
                        """.trimIndent()
                    )
                )
                val obj = try { JSONObject(upState) } catch (_: Exception) { null }
                val uploading = obj?.optBoolean("uploading", false) ?: false
                val previews = obj?.optInt("previews", 0) ?: 0
                if (!uploading && (previews >= attachedOk || (System.currentTimeMillis() - uploadWaitStart) > 2500L)) {
                    break
                }
                delay(250)
            }
            onStageUpdate?.invoke(null)
            com.gemini.hw.core.network.NetworkDebugLog.log(
                event = "WC_ATTACH",
                target = if (rawCid.isNotBlank()) "c_$rawCid" else "new",
                durationMs = System.currentTimeMillis() - attachStart,
                note = "files=$attachedOk"
            )
        }

        val wantTaskJs = if (isTaskMode) "true" else "false"
        // Step 1: Switch "Задача" / "Чат" mode first and let Angular re-render the input form before typing
        val modeRes = unquoteJsString(evalJs(wv, """
            (function(){
              var wantTask = $wantTaskJs;
              try {
                var btns = document.querySelectorAll('button, [role="tab"], [role="button"]');
                for (var i = 0; i < btns.length; i++) {
                  var txt = (btns[i].innerText || '').trim().toLowerCase();
                  if (wantTask && (txt === 'задача' || txt === 'task')) { btns[i].click(); return 'CLICKED_TASK'; }
                  if (!wantTask && (txt === 'чат' || txt === 'chat')) { btns[i].click(); return 'CLICKED_CHAT'; }
                }
              } catch(e) {}
              return 'NO_SWITCH';
            })()
        """.trimIndent()))
        if (modeRes == "CLICKED_TASK" || modeRes == "CLICKED_CHAT") {
            delay(350)
        }

        val escapedPrompt = JSONObject.quote(prompt)
        val sendScript = """
            (function(){
              var ed = document.querySelector('rich-textarea div[contenteditable="true"], div[contenteditable="true"], textarea');
              if (!ed) return 'NO_EDITOR';
              ed.focus();
              if (ed.tagName === 'TEXTAREA') {
                ed.value = $escapedPrompt;
                ed.dispatchEvent(new Event('input', {bubbles: true}));
              } else {
                try {
                  document.execCommand('selectAll', false, null);
                  document.execCommand('delete', false, null);
                } catch(e) {}
                var ok = false;
                try { ok = document.execCommand('insertText', false, $escapedPrompt); } catch(e) {}
                if (!ok) {
                  ed.textContent = $escapedPrompt;
                  ed.dispatchEvent(new InputEvent('input', {bubbles: true, inputType: 'insertText', data: $escapedPrompt}));
                }
              }
              setTimeout(function(){
                var btn = document.querySelector('button[aria-label*="Отправить"], button[aria-label*="Send"], button.send-button');
                if (btn && !btn.disabled) {
                  btn.click();
                } else {
                  ed.dispatchEvent(new KeyboardEvent('keydown', {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true}));
                }
              }, 180);
              return 'SENT';
            })()
        """.trimIndent()

        val sendRes = unquoteJsString(evalJs(wv, sendScript))
        if (sendRes != "SENT") {
            throw IllegalStateException("WebView send failed: $sendRes")
        }
        Log.d(TAG, "WebView sent prompt (beforeMr=$beforeMrCount, beforeAny=$beforeCount, model=$modelId)")
        com.gemini.hw.core.network.NetworkDebugLog.log(
            event = "WC_SEND",
            target = if (rawCid.isNotBlank()) "c_$rawCid" else "new",
            note = "model=${modelId ?: "default"} len=${prompt.length}"
        )

        val lastText = AtomicReference("")
        val lastThoughts = AtomicReference("")
        val resolvedConvoId = AtomicReference(conversationId.orEmpty())
        val lastDiag = AtomicReference("")
        val gotAnyContent = AtomicBoolean(false)
        val isGeneratingNow = AtomicBoolean(false)
        val completed = AtomicBoolean(false)
        val streamStart = System.currentTimeMillis()
        var lastChangeAt = streamStart
        var stablePolls = 0

        activeCallback.set { json ->
            try {
                val obj = JSONObject(json)
                val cid = obj.optString("cid", "")
                if (cid.startsWith("c_") && resolvedConvoId.get() != cid) {
                    resolvedConvoId.set(cid)
                    if (isTaskMode && !gotAnyContent.get()) {
                        trySend(
                            ChatMessage(
                                id = messageId,
                                conversationId = cid,
                                role = MessageRole.MODEL,
                                text = "",
                                thoughts = null
                            )
                        )
                    }
                }
                val text = obj.optString("text", "")
                val thoughts = obj.optString("thoughts", "")
                val generating = obj.optBoolean("generating", false)
                isGeneratingNow.set(generating)
                lastDiag.set("gen=$generating mr=${obj.optInt("mrCount", -1)} url=${obj.optString("path", "")}")

                val changed = (text.isNotEmpty() && text != lastText.get()) ||
                    (thoughts.isNotEmpty() && thoughts != lastThoughts.get())
                if (changed || generating) {
                    if (changed) stablePolls = 0
                    lastChangeAt = System.currentTimeMillis()
                }
                if (!changed) {
                    stablePolls++
                }

                val prevGot = gotAnyContent.get()
                if (text.isNotEmpty()) {
                    lastText.set(text)
                    gotAnyContent.set(true)
                }
                if (thoughts.isNotEmpty()) {
                    lastThoughts.set(thoughts)
                    gotAnyContent.set(true)
                }
                if (!prevGot && gotAnyContent.get()) {
                    com.gemini.hw.core.network.NetworkDebugLog.log(
                        event = "WC_FIRST",
                        target = resolvedConvoId.get().ifBlank { "new" },
                        ttfbMs = System.currentTimeMillis() - streamStart,
                        note = "text=${text.length} thoughts=${thoughts.length}"
                    )
                }

                if (gotAnyContent.get()) {
                    trySend(
                        ChatMessage(
                            id = messageId,
                            conversationId = resolvedConvoId.get(),
                            role = MessageRole.MODEL,
                            text = lastText.get(),
                            thoughts = lastThoughts.get().ifBlank { null }
                        )
                    )
                }

                if (!generating && gotAnyContent.get() && lastText.get().isNotBlank() && stablePolls >= 4) {
                    completed.set(true)
                }
            } catch (e: Exception) {
                Log.w(TAG, "onUpdate parse error: ${e.message}")
            }
        }

        val pollScript = """
            (function(){
              var mrs = document.querySelectorAll('model-response');
              var isNew = mrs.length > $beforeMrCount;
              var text = '';
              var thoughts = '';
              if (isNew) {
                var last = mrs[mrs.length - 1];
                var thoughtEl = last.querySelector('model-thoughts, .thoughts-content, [data-test-id*="thought"]');
                if (thoughtEl) {
                  thoughts = (thoughtEl.innerText || '').trim();
                }
                var contentEl = last.querySelector('message-content .markdown, message-content, .markdown');
                if (contentEl) {
                  text = (function domToMd(node){
                    if (node.nodeType === 3) return node.nodeValue || '';
                    if (node.nodeType !== 1) return '';
                    var tag = node.tagName;
                    var lower = tag.toLowerCase();
                    if (lower === 'script' || lower === 'style' || lower === 'svg' || lower === 'mat-icon' ||
                        lower === 'button' || lower === 'sources-carousel-inline' || lower === 'sources-carousel' ||
                        lower === 'source-footnote' || lower === 'inline-citation' || lower === 'sup' ||
                        lower === 'model-thoughts' || lower === 'elicitations-group' || lower === 'elicitation-chip' ||
                        lower === 'follow-up-chips') {
                      return '';
                    }
                    if (node.getAttribute && (node.getAttribute('role') === 'button' || node.getAttribute('role') === 'tooltip')) {
                      return '';
                    }
                    if (tag === 'PRE') {
                      var codeEl = node.querySelector('code');
                      var lang = '';
                      if (codeEl && codeEl.className) {
                        var m = codeEl.className.match(/language-([a-zA-Z0-9_+-]+)/);
                        if (m) lang = m[1];
                      }
                      return '\n```' + lang + '\n' + (codeEl ? codeEl.innerText : node.innerText) + '\n```\n';
                    }
                    if (tag === 'CODE' && (!node.parentElement || node.parentElement.tagName !== 'PRE')) {
                      return '`' + (node.innerText || '') + '`';
                    }
                    if (tag === 'BR') return '\n';
                    var inner = '';
                    for (var i = 0; i < node.childNodes.length; i++) inner += domToMd(node.childNodes[i]);
                    if (tag === 'STRONG' || tag === 'B') return inner ? '**' + inner + '**' : '';
                    if (tag === 'EM' || tag === 'I') return inner ? '*' + inner + '*' : '';
                    if (tag === 'A') {
                      var href = node.getAttribute('href') || '';
                      return href ? '[' + inner + '](' + href + ')' : inner;
                    }
                    if (tag === 'H1') return '\n# ' + inner + '\n';
                    if (tag === 'H2') return '\n## ' + inner + '\n';
                    if (tag === 'H3') return '\n### ' + inner + '\n';
                    if (tag === 'LI') return '- ' + inner.trim() + '\n';
                    if (tag === 'P' || tag === 'DIV' || tag === 'UL' || tag === 'OL' || tag === 'BLOCKQUOTE') {
                      return inner + '\n';
                    }
                    return inner;
                  })(contentEl).replace(/\n{3,}/g, '\n\n').trim();
                }
              }
              var stopBtn = document.querySelector('button[aria-label*="Остановить"], button[aria-label*="Stop"], button.stop, [data-test-id="stop-button"]');
              var cm = location.pathname.match(/\/(?:app|task)\/([a-zA-Z0-9_-]+)/);
              var cid = cm ? ('c_' + cm[1].replace(/^c_/, '')) : '';
              if (!text && !thoughts && isNew && mrs.length > 0) {
                var rawLast = (mrs[mrs.length - 1].innerText || '').trim();
                if (rawLast.length > 3) {
                  thoughts = rawLast.slice(0, 600);
                }
              }
              var payload = JSON.stringify({
                cid: cid,
                text: text,
                thoughts: thoughts,
                generating: !!stopBtn,
                mrCount: mrs.length,
                path: location.pathname
              });
              if (window.$JS_INTERFACE_NAME) {
                window.$JS_INTERFACE_NAME.onUpdate(payload);
              }
              return isNew ? 'NEW' : 'WAITING';
            })()
        """.trimIndent()

        val firstTokenLimitMs = if (isTaskMode) 60_000L else FIRST_TOKEN_TIMEOUT_MS
        val maxWaitMs = if (isTaskMode) 300_000L else MAX_GENERATION_MS
        try {
            while (!completed.get() && (System.currentTimeMillis() - streamStart) < maxWaitMs) {
                evalJs(wv, pollScript)
                // Do NOT timeout while the stop button is visible (model/task is actively working!)
                if (!gotAnyContent.get() && !isGeneratingNow.get() && (System.currentTimeMillis() - streamStart) > firstTokenLimitMs) {
                    com.gemini.hw.core.network.NetworkDebugLog.log(
                        event = "WC_TIMEOUT",
                        target = resolvedConvoId.get().ifBlank { "new" },
                        durationMs = System.currentTimeMillis() - streamStart,
                        note = "task=$isTaskMode mode=$modeRes ${lastDiag.get()}",
                        isError = true
                    )
                    throw IllegalStateException("WebView WebChannel produced no content within ${firstTokenLimitMs}ms")
                }
                if (gotAnyContent.get() && !isGeneratingNow.get() && (System.currentTimeMillis() - lastChangeAt) > 25_000L) {
                    break
                }
                delay(POLL_INTERVAL_MS)
            }
            if (!gotAnyContent.get()) {
                com.gemini.hw.core.network.NetworkDebugLog.log(
                    event = "WC_ERR",
                    target = resolvedConvoId.get().ifBlank { "new" },
                    durationMs = System.currentTimeMillis() - streamStart,
                    note = "empty response",
                    isError = true
                )
                throw IllegalStateException("WebView WebChannel returned empty response")
            }
            com.gemini.hw.core.network.NetworkDebugLog.log(
                event = "WC_DONE",
                target = resolvedConvoId.get().ifBlank { "new" },
                durationMs = System.currentTimeMillis() - streamStart,
                bytes = lastText.get().length
            )
            close()
        } catch (e: CancellationException) {
            // Stop generation in WebView if user cancelled/switched chats
            mainHandler.post {
                try {
                    wv.evaluateJavascript(
                        "(function(){ var b = document.querySelector('button[aria-label*=\"Остановить\"], button[aria-label*=\"Stop\"], button.stop'); if (b) b.click(); })()",
                        null
                    )
                } catch (_: Exception) {}
            }
            throw e
        } finally {
            activeCallback.set(null)
            if (!completed.get()) {
                mainHandler.post {
                    try {
                        wv.evaluateJavascript(
                            """
                            (function(){
                              var rm = document.querySelectorAll('button[aria-label*="Удалить"], button[aria-label*="Remove file"], button[aria-label*="Remove image"]');
                              for (var i = 0; i < rm.length; i++) { try { rm[i].click(); } catch(e) {} }
                              var ed = document.querySelector('rich-textarea div[contenteditable="true"], div[contenteditable="true"], textarea');
                              if (ed) {
                                if (ed.tagName === 'TEXTAREA') ed.value = '';
                                else ed.textContent = '';
                              }
                            })()
                            """.trimIndent(),
                            null
                        )
                    } catch (_: Exception) {}
                }
            }
        }

        awaitClose {
            activeCallback.set(null)
        }
    }.flowOn(Dispatchers.IO)
}
