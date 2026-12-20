package org.museswitcher.android.webview

import android.annotation.SuppressLint
import android.app.Dialog
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.museswitcher.android.data.AccountRecord
import org.museswitcher.android.data.AppSettings
import org.museswitcher.android.data.CookieParser
import org.museswitcher.android.data.CookieSpec
import org.museswitcher.android.data.MuseJson
import org.museswitcher.android.data.QuotaInfo
import org.museswitcher.android.ui.AppLang
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Manages isolated multi-account WebViews backed by AndroidX WebKit `ProfileStore`,
 * with an LRU hot-swap pool so switching between active accounts is instantaneous.
 */
class ProfileWebViewPool(
    private val context: Context,
    private val getLatestAccount: (String) -> AccountRecord? = { null },
    private val onFileChooserRequest: (
        callback: ValueCallback<Array<Uri>>,
        params: WebChromeClient.FileChooserParams,
    ) -> Unit,
    private val onStatusUpdate: (accountId: String, authState: String, botState: String) -> Unit,
    private val onQuotaUpdate: (accountId: String, quota: QuotaInfo) -> Unit,
    private val onAutoApproved: (accountId: String, label: String) -> Unit,
    private val onPageProgress: (accountId: String, progress: Int) -> Unit,
    private val onToast: (String) -> Unit,
) {
    companion object {
        const val MUSE_HOME_URL = "https://muse.ai/"
        private const val DESKTOP_CHROME_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    }

    val isMultiProfileSupported: Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    val systemWebViewVersion: String =
        WebViewCompat.getCurrentWebViewPackage(context)?.versionName ?: "未知"

    // Fallback cookie vault when system WebView < 119 lacks native MULTI_PROFILE
    private val fallbackCookiesByAccount = HashMap<String, List<CookieSpec>>()
    private val activePopupDialogs = LinkedHashSet<Dialog>()
    private var switchGeneration = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private var injectGeneration = 0L

    private val hostContainer = FrameLayout(context).apply {
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
    }

    // LinkedHashMap in access-order gives clean LRU eviction
    private val warmViews = LinkedHashMap<String, WebView>(8, 0.75f, true)
    private var activeAccountId: String? = null
    private var currentSettings: AppSettings = AppSettings()
    private val bridgeScript: String by lazy {
        context.assets.open("muse_bridge.js").bufferedReader().use { it.readText() }
    }

    fun containerView(): FrameLayout = hostContainer

    fun updateSettings(settings: AppSettings) {
        val uaChanged = currentSettings.desktopUserAgent != settings.desktopUserAgent
        currentSettings = settings
        for ((_, wv) in warmViews) {
            pushAutoApproveFlags(wv)
            if (uaChanged) {
                applyUserAgent(wv, settings.desktopUserAgent)
                wv.reload()
            }
        }
        evictExcessWarmViews()
    }

    fun showAccount(account: AccountRecord) {
        val prevId = activeAccountId
        if (prevId != account.id) {
            ++injectGeneration
        }
        if (!isMultiProfileSupported && prevId != account.id) {
            // Snapshot previous account's cookies (if any) and swap global CookieManager asynchronously
            // INSIDE removeAllCookies callback (also handles prevId == null on fresh import/delete).
            if (prevId != null) {
                val prevStub = AccountRecord(id = prevId, alias = "")
                fallbackCookiesByAccount[prevId] = exportCookiesFromProfile(prevStub)
                destroyWebView(prevId)
            }
            destroyWebView(account.id)
            activeAccountId = account.id
            val gen = ++switchGeneration
            val cm = CookieManager.getInstance()
            WebStorage.getInstance().deleteAllData()
            cm.removeAllCookies {
                if (gen != switchGeneration || activeAccountId != account.id) return@removeAllCookies
                val saved = fallbackCookiesByAccount[account.id].orEmpty()
                for (c in saved) {
                    val (url, header) = CookieParser.toSetCookiePair(c) ?: continue
                    cm.setCookie(url, header)
                }
                cm.flush()
                mountAndShowAccountView(account)
            }
            return
        }

        activeAccountId = account.id
        mountAndShowAccountView(account)
    }

    private fun mountAndShowAccountView(account: AccountRecord) {
        val target = warmViews[account.id] ?: createWebViewForAccount(account).also { wv ->
            warmViews[account.id] = wv
            hostContainer.addView(
                wv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            wv.loadUrl(MUSE_HOME_URL)
        }

        for ((id, wv) in warmViews) {
            if (id == account.id) {
                wv.visibility = View.VISIBLE
                wv.onResume()
            } else {
                val bgAcc = getLatestAccount(id)
                // Keep JS timers and layout metrics alive for background accounts actively generating
                // so completion/approval notifications fire; pause immediately once idle.
                if (bgAcc?.botState == "working") {
                    wv.visibility = View.INVISIBLE
                } else {
                    wv.visibility = View.GONE
                    wv.onPause()
                }
            }
        }
        evictExcessWarmViews()
        pushAutoApproveFlags(target)
    }

    fun pauseIfBackgroundIdle(accountId: String) {
        if (accountId == activeAccountId) return
        val wv = warmViews[accountId] ?: return
        wv.visibility = View.GONE
        wv.onPause()
    }

    private fun isMuseOrigin(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            return false
        }
        val host = uri.host?.lowercase() ?: ""
        return uri.scheme == "https" && (host == "muse.ai" || host.endsWith(".muse.ai"))
    }

    /**
     * Extracts recent visible chat messages from the currently active Muse WebView
     * for Cross-Account Continue Handoff (strictly origin-locked to HTTPS muse.ai).
     */
    fun extractActiveTranscript(onResult: (String) -> Unit) {
        val wv = activeWebView()
        if (wv == null || !isMuseOrigin(wv.url)) {
            onResult("")
            return
        }
        wv.evaluateJavascript(
            "(function(){ try { return typeof window.__museExtractTranscript === 'function' ? window.__museExtractTranscript() : ''; } catch(_) { return ''; } })()"
        ) { raw ->
            val decoded = decodeJsStringResult(raw)
            onResult(decoded)
        }
    }

    /**
     * Inserts prompt text into the specified account's Muse composer (switching to it if needed),
     * retrying briefly while a freshly loaded WebView finishes hydrating. Strictly origin-locked to HTTPS muse.ai.
     */
    fun injectTextToAccount(account: AccountRecord, text: String, onDone: (Boolean) -> Unit) {
        if (activeAccountId != account.id) {
            showAccount(account)
        }
        val gen = ++injectGeneration
        val encodedArg = JsonPrimitive(text)
            .toString()
            .replace("\u2028", "\\u2028")
            .replace("\u2029", "\\u2029")
        val js = "(function(){ try { return typeof window.__museFillComposer === 'function' ? window.__museFillComposer($encodedArg) : false; } catch(_) { return false; } })()"

        fun attempt(remaining: Int) {
            if (gen != injectGeneration) return
            val wv = warmViews[account.id]
            if (wv == null) {
                if (remaining > 0) {
                    mainHandler.postDelayed({ attempt(remaining - 1) }, 450L)
                } else {
                    onDone(false)
                }
                return
            }
            if (!isMuseOrigin(wv.url)) {
                val curUrl = wv.url
                if (remaining > 0 && (curUrl.isNullOrBlank() || curUrl == "about:blank")) {
                    mainHandler.postDelayed({ attempt(remaining - 1) }, 450L)
                } else {
                    onDone(false)
                }
                return
            }
            wv.evaluateJavascript(js) { res ->
                if (gen != injectGeneration) return@evaluateJavascript
                if (res?.trim() == "true") {
                    onDone(true)
                } else if (remaining > 0) {
                    mainHandler.postDelayed({ attempt(remaining - 1) }, 500L)
                } else {
                    onDone(false)
                }
            }
        }

        mainHandler.postDelayed({ attempt(10) }, if (warmViews.containsKey(account.id)) 120L else 850L)
    }

    private fun decodeJsStringResult(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return try {
            MuseJson.parseToJsonElement(raw).jsonPrimitive.content
        } catch (_: Exception) {
            raw.trim('"')
        }
    }

    fun reloadActive() {
        activeWebView()?.reload()
    }

    fun goHomeActive() {
        activeWebView()?.loadUrl(MUSE_HOME_URL)
    }

    fun canActiveGoBack(): Boolean = activeWebView()?.canGoBack() == true

    fun goBackActive(): Boolean {
        val wv = activeWebView() ?: return false
        if (wv.canGoBack()) {
            wv.goBack()
            return true
        }
        return false
    }

    fun activeWebView(): WebView? = activeAccountId?.let { warmViews[it] }

    fun importCookiesToProfile(account: AccountRecord, cookies: List<CookieSpec>): Int {
        if (!isMultiProfileSupported) {
            fallbackCookiesByAccount[account.id] = cookies
            if (activeAccountId != account.id) {
                return cookies.count { CookieParser.toSetCookiePair(it) != null }
            }
        }
        val cm = cookieManagerFor(account)
        cm.setAcceptCookie(true)
        var written = 0
        for (c in cookies) {
            val (url, header) = CookieParser.toSetCookiePair(c) ?: continue
            cm.setCookie(url, header)
            written += 1
        }
        cm.flush()
        warmViews[account.id]?.reload()
        return written
    }

    fun exportCookiesFromProfile(account: AccountRecord): List<CookieSpec> {
        if (!isMultiProfileSupported && activeAccountId != account.id) {
            return fallbackCookiesByAccount[account.id].orEmpty()
        }
        val cm = cookieManagerFor(account)
        val dedup = LinkedHashMap<String, CookieSpec>()
        val seenMetaNames = HashSet<String>()
        for (url in CookieParser.EXPORT_URLS) {
            val host = Uri.parse(url).host ?: continue
            val domain = if (host.startsWith("www.")) ".${host.removePrefix("www.")}" else ".$host"
            val header = cm.getCookie(url) ?: continue
            for (spec in CookieParser.fromCookieHeaderForDomain(header, domain)) {
                if (domain == ".meta.com") {
                    seenMetaNames.add(spec.name)
                } else if (domain == ".auth.meta.com" && seenMetaNames.contains(spec.name)) {
                    continue
                }
                dedup["${spec.domain}|${spec.name}"] = spec
            }
        }
        return dedup.values.toList()
    }

    fun clearAccountSession(account: AccountRecord) {
        if (!isMultiProfileSupported) {
            fallbackCookiesByAccount.remove(account.id)
            destroyWebView(account.id)
            if (activeAccountId == account.id) {
                val cm = CookieManager.getInstance()
                WebStorage.getInstance().deleteAllData()
                cm.removeAllCookies {
                    cm.flush()
                    if (activeAccountId == account.id) {
                        mountAndShowAccountView(account)
                    }
                }
            }
            return
        }
        val profile = ProfileStore.getInstance().getOrCreateProfile(account.profileName())
        profile.webStorage.deleteAllData()
        val cm = profile.cookieManager
        cm.removeAllCookies {
            cm.flush()
            destroyWebView(account.id)
            if (activeAccountId == account.id) {
                mountAndShowAccountView(account)
            }
        }
    }

    fun deleteAccountProfile(account: AccountRecord) {
        destroyWebView(account.id)
        val wasActive = activeAccountId == account.id
        if (wasActive) activeAccountId = null
        fallbackCookiesByAccount.remove(account.id)
        if (isMultiProfileSupported) {
            try {
                ProfileStore.getInstance().deleteProfile(account.profileName())
            } catch (_: Exception) {
                // Profile may not exist yet on disk
            }
        } else if (wasActive) {
            val cm = CookieManager.getInstance()
            WebStorage.getInstance().deleteAllData()
            cm.removeAllCookies(null)
            cm.flush()
        }
    }

    fun destroyAll() {
        injectGeneration += 1
        mainHandler.removeCallbacksAndMessages(null)
        for (dlg in activePopupDialogs.toList()) {
            try {
                dlg.dismiss()
            } catch (_: Exception) {
            }
        }
        activePopupDialogs.clear()
        val ids = warmViews.keys.toList()
        for (id in ids) destroyWebView(id)
        activeAccountId = null
    }

    private fun cookieManagerFor(account: AccountRecord): CookieManager {
        if (isMultiProfileSupported) {
            val profile: Profile = ProfileStore.getInstance().getOrCreateProfile(account.profileName())
            return profile.cookieManager
        }
        return CookieManager.getInstance()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebViewForAccount(account: AccountRecord): WebView {
        val wv = WebView(context)
        if (isMultiProfileSupported) {
            ProfileStore.getInstance().getOrCreateProfile(account.profileName())
            WebViewCompat.setProfile(wv, account.profileName())
        }

        configureWebViewSettings(wv, currentSettings.desktopUserAgent)

        val cm = cookieManagerFor(account)
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(wv, true)

        MuseJsBridge(
            accountId = account.id,
            webView = wv,
            onStatusUpdate = onStatusUpdate,
            onQuotaUpdate = onQuotaUpdate,
            onAutoApproved = onAutoApproved,
            onDownloadChunk = { id, index, total, name, mime, data ->
                handleDownloadChunk(id, index, total, name, mime, data)
            },
            onDownloadError = { id ->
                pendingDownloads.remove(id)
                downloadToast("下载失败", "Download failed")
            },
        ).attachTo(wv)

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: ""
                if (scheme == "http" || scheme == "https") {
                    return false
                }
                // Only allow explicit user-gesture mailto: links; block arbitrary intent:// / tel: / custom schemes
                if (request.hasGesture() && scheme == "mailto") {
                    return try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        true
                    } catch (_: Exception) {
                        true
                    }
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val target = view ?: return
                if (url != null && url.startsWith("https://")) {
                    val host = Uri.parse(url).host?.lowercase() ?: ""
                    if (host == "muse.ai" || host.endsWith(".muse.ai")) {
                        val fresh = getLatestAccount(account.id) ?: account
                        injectTimezoneAndBridge(target, fresh)
                    }
                }
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                onPageProgress(account.id, newProgress)
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: FileChooserParams,
            ): Boolean {
                onFileChooserRequest(filePathCallback, fileChooserParams)
                return true
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?,
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val popup = createOAuthPopupWebView(account)
                transport.webView = popup
                resultMsg.sendToTarget()
                return true
            }
        }

        wv.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            enqueueSystemDownload(wv, account, url, userAgent, contentDisposition, mimetype)
        }

        return wv
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createOAuthPopupWebView(account: AccountRecord): WebView {
        val dialog = Dialog(context, android.R.style.Theme_DeviceDefault_Light_NoActionBar_Fullscreen)
        val popup = WebView(context)
        if (isMultiProfileSupported) {
            ProfileStore.getInstance().getOrCreateProfile(account.profileName())
            WebViewCompat.setProfile(popup, account.profileName())
        }
        configureWebViewSettings(popup, currentSettings.desktopUserAgent)
        val cm = cookieManagerFor(account)
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(popup, true)

        popup.webViewClient = WebViewClient()
        popup.webChromeClient = object : WebChromeClient() {
            override fun onCloseWindow(window: WebView?) {
                dialog.dismiss()
                popup.destroy()
            }
        }
        dialog.setContentView(popup)
        activePopupDialogs.add(dialog)
        dialog.setOnDismissListener {
            activePopupDialogs.remove(dialog)
            try {
                popup.stopLoading()
                popup.destroy()
            } catch (_: Exception) {
            }
        }
        dialog.show()
        return popup
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebViewSettings(wv: WebView, desktopUa: Boolean) {
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = false
            displayZoomControls = false
        }
        applyUserAgent(wv, desktopUa)
    }

    private fun applyUserAgent(wv: WebView, desktopUa: Boolean) {
        if (desktopUa) {
            wv.settings.userAgentString = DESKTOP_CHROME_UA
        } else {
            val defaultUa = WebSettings.getDefaultUserAgent(context)
            // Remove `; wv` token so Meta / Google OAuth does not reject Android WebView sign-in
            wv.settings.userAgentString = defaultUa.replace("; wv)", ")").replace("Version/4.0 ", "")
        }
    }

    private fun injectTimezoneAndBridge(wv: WebView, account: AccountRecord) {
        pushAutoApproveFlags(wv)
        val tz = account.timezone?.trim().orEmpty()
        if (tz.isNotEmpty() && tz.matches(Regex("^[A-Za-z0-9_+\\-/]{1,64}$"))) {
            val tzJs = """
                (function(){
                  try {
                    const orig = Intl.DateTimeFormat.prototype.resolvedOptions;
                    Intl.DateTimeFormat.prototype.resolvedOptions = function() {
                      const r = orig.apply(this, arguments);
                      r.timeZone = "$tz";
                      return r;
                    };
                  } catch(_) {}
                })();
            """.trimIndent()
            wv.evaluateJavascript(tzJs, null)
        }
        wv.evaluateJavascript(bridgeScript, null)
    }

    private fun pushAutoApproveFlags(wv: WebView) {
        val js = """
            window.__museAutoApproveEnabled = ${currentSettings.autoApproveEnabled};
            window.__museAutoApprovePreferAlways = ${currentSettings.autoApprovePreferAlways};
            window.__museAutoApproveAllTools = ${currentSettings.autoApproveAllTools};
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    private class PendingDownload(
        val fileName: String,
        val mimeType: String,
        val assembler: WebDownloads.ChunkAssembler,
    )

    private val pendingDownloads = HashMap<String, PendingDownload>()

    private fun downloadToast(zh: String, en: String) {
        onToast(AppLang.bi(AppLang.isEnglish(currentSettings.language), zh, en))
    }

    private fun enqueueSystemDownload(
        wv: WebView,
        account: AccountRecord,
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimetype: String,
    ) {
        val suggestedName = WebDownloads.fileNameFromContentDisposition(contentDisposition)
            ?: URLUtil.guessFileName(url, contentDisposition, mimetype)
        val fileName = WebDownloads.sanitizeFileName(suggestedName, mimetype)
        when {
            url.startsWith("blob:", ignoreCase = true) -> {
                // DownloadManager cannot read blob: URLs; ask the page (muse.ai
                // origin only, enforced by the bridge) to stream the bytes back.
                if (!isMuseOrigin(wv.url)) {
                    downloadToast("仅支持下载 HTTPS 链接文件", "Only HTTPS downloads are supported here")
                    return
                }
                startBlobDownload(wv, url, fileName, mimetype)
            }
            url.startsWith("data:", ignoreCase = true) -> {
                val payload = WebDownloads.parseDataUrl(url)
                if (payload == null) {
                    downloadToast("下载失败：文件过大或格式无效", "Download failed: file too large or invalid")
                    return
                }
                saveToDownloads(
                    WebDownloads.sanitizeFileName(suggestedName, payload.mimeType),
                    payload.mimeType,
                    payload.bytes,
                )
            }
            url.startsWith("https://", ignoreCase = true) -> {
                try {
                    val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                    val req = DownloadManager.Request(Uri.parse(url))
                        .setTitle(fileName)
                        .setMimeType(mimetype)
                        .addRequestHeader("User-Agent", userAgent)
                        .setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED,
                        )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                    } else {
                        req.setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, fileName)
                    }
                    cookieManagerFor(account).getCookie(url)?.let { req.addRequestHeader("Cookie", it) }
                    dm.enqueue(req)
                    downloadToast("开始下载：$fileName", "Downloading: $fileName")
                } catch (e: Exception) {
                    downloadToast("下载失败：${e.message}", "Download failed: ${e.message}")
                }
            }
            else -> downloadToast("仅支持下载 HTTPS 链接文件", "Only HTTPS downloads are supported here")
        }
    }

    /**
     * Reads a blob: URL inside the page and streams it back to native in
     * base64 chunks over the origin-restricted bridge (see MuseJsBridge).
     * The blob URL itself is only ever fetched by the page that created it.
     */
    private fun startBlobDownload(wv: WebView, blobUrl: String, fileName: String, mimetype: String) {
        val downloadId = "dl-" + System.nanoTime().toString(36)
        pendingDownloads[downloadId] = PendingDownload(
            fileName = fileName,
            mimeType = mimetype,
            assembler = WebDownloads.ChunkAssembler(0), // replaced on first chunk
        )
        downloadToast("开始下载：$fileName", "Downloading: $fileName")
        val js = """
            (function() {
              var id = ${JSONObject.quote(downloadId)};
              var name = ${JSONObject.quote(fileName)};
              var fallbackMime = ${JSONObject.quote(mimetype)};
              var maxBytes = ${WebDownloads.MAX_DOWNLOAD_BYTES};
              var chunkBytes = ${WebDownloads.CHUNK_BYTES};
              function post(obj) {
                var s = JSON.stringify(obj);
                if (window.MuseAndroidBridge && window.MuseAndroidBridge.postMessage) {
                  window.MuseAndroidBridge.postMessage(s);
                } else if (window.MuseAndroid && window.MuseAndroid.reportDownloadChunk) {
                  window.MuseAndroid.reportDownloadChunk(s);
                }
              }
              fetch(${JSONObject.quote(blobUrl)})
                .then(function(r) { return r.blob(); })
                .then(function(blob) {
                  if (blob.size > maxBytes) { post({type: 'downloadError', id: id}); return null; }
                  return blob.arrayBuffer().then(function(buffer) {
                    var bytes = new Uint8Array(buffer);
                    var total = Math.max(1, Math.ceil(bytes.length / chunkBytes));
                    for (var i = 0; i < total; i++) {
                      var slice = bytes.subarray(i * chunkBytes, (i + 1) * chunkBytes);
                      var bin = '';
                      for (var j = 0; j < slice.length; j += 8192) {
                        bin += String.fromCharCode.apply(null, slice.subarray(j, j + 8192));
                      }
                      post({
                        type: 'downloadChunk', id: id, index: i, total: total,
                        name: name, mime: blob.type || fallbackMime, data: btoa(bin)
                      });
                    }
                  });
                })
                .catch(function() { post({type: 'downloadError', id: id}); });
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    private fun handleDownloadChunk(
        downloadId: String,
        index: Int,
        total: Int,
        fileName: String,
        mimeType: String,
        base64Data: String,
    ) {
        var pending = pendingDownloads[downloadId] ?: return
        if (index == 0 && !pending.assembler.isValidTotal) {
            // First chunk reveals the real chunk count; start assembling now.
            pending = PendingDownload(
                fileName = WebDownloads.sanitizeFileName(fileName.ifBlank { pending.fileName }, mimeType),
                mimeType = mimeType.ifBlank { pending.mimeType },
                assembler = WebDownloads.ChunkAssembler(total),
            )
            if (!pending.assembler.isValidTotal) {
                pendingDownloads.remove(downloadId)
                downloadToast("下载失败：文件过大", "Download failed: file too large")
                return
            }
            pendingDownloads[downloadId] = pending
        }
        val bytes = WebDownloads.decodeChunk(base64Data)
        if (bytes == null) {
            pendingDownloads.remove(downloadId)
            downloadToast("下载失败", "Download failed")
            return
        }
        val complete = pending.assembler.add(index, bytes) ?: return
        pendingDownloads.remove(downloadId)
        saveToDownloads(pending.fileName, pending.mimeType, complete)
    }

    /**
     * Saves bytes into the public Downloads folder. On Android 10+ this goes
     * through MediaStore (no storage permission needed); older versions fall
     * back to the app-specific external Downloads directory.
     */
    private fun saveToDownloads(fileName: String, mimeType: String, bytes: ByteArray) {
        val safeName = WebDownloads.sanitizeFileName(fileName, mimeType)
        val safeMime = mimeType.substringBefore(';').trim().lowercase()
            .ifEmpty { "application/octet-stream" }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, safeMime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("MediaStore insert failed")
                try {
                    resolver.openOutputStream(uri)?.use { it.write(bytes) }
                        ?: throw IllegalStateException("Cannot open output stream")
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
            } else {
                val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: throw IllegalStateException("No external files dir")
                FileOutputStream(File(dir, safeName)).use { it.write(bytes) }
            }
            downloadToast("已保存到下载文件夹：$safeName", "Saved to Downloads: $safeName")
        } catch (e: Exception) {
            downloadToast("下载失败：${e.message}", "Download failed: ${e.message}")
        }
    }

    private fun evictExcessWarmViews() {
        val limit = currentSettings.maxWarmWebViews.coerceIn(1, 8)
        while (warmViews.size > limit) {
            val victimId = warmViews.keys.firstOrNull { it != activeAccountId } ?: break
            destroyWebView(victimId)
        }
    }

    private fun destroyWebView(accountId: String) {
        val wv = warmViews.remove(accountId) ?: return
        try {
            wv.onPause()
            wv.stopLoading()
            hostContainer.removeView(wv)
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.removeWebMessageListener(wv, MuseJsBridge.WEB_MESSAGE_OBJ)
            } else {
                wv.removeJavascriptInterface(MuseJsBridge.LEGACY_JS_OBJ)
            }
            wv.destroy()
        } catch (_: Exception) {
        }
    }
}
