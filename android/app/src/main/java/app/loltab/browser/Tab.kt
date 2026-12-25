package app.loltab.browser

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import org.json.JSONObject
import android.net.http.SslError
import android.os.Message
import android.os.SystemClock
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.loltab.browser.filters.FilterEngine
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/** One browser tab: a WebView with Loltab's blocker, page scripts and pop-up rules. */
class Tab(
	val activity: MainActivity,
	val id: Int,
	var parent: Tab? = null,
	val openedByPage: Boolean = false,
	/** Incognito: no history, not among the saved tabs, own cookies where the WebView can; ad blocking as usual. */
	val incognito: Boolean = false,
) {
	/** The tab's WebView, made the first time it's needed: a tab on Loltab Home (native) or a saved tab that hasn't
	 * been opened yet has none, which keeps starting and switching fast. */
	private var wv: WebView? = null
	val webView: WebView
		get() = wv ?: createWebView().also {
			wv = it
			activity.onWebViewCreated(this)
		}

	/** The WebView if there is one (never makes one). */
	val webViewOrNull: WebView? get() = wv

	/** On Loltab Home (Loltab's own screen, not a web page). */
	var onHome = false
		private set

	/** This tab came from Home to its first page: Back on that page goes to Home again. */
	var cameFromHome = false

	/** What the address bar shows while nothing is loaded yet (restored tabs load when opened). */
	var url: String = ""
	var title: String = ""
	var progress = 100
	var icon: Bitmap? = null
	var pendingUrl: String? = null

	/** Host of the page in this tab, for "third-party" rules and per-site switches. */
	@Volatile
	var pageHost: String? = null

	/** Ads and trackers blocked on the current page. */
	val blocked = AtomicInteger()

	/** Hosts the user chose to open anyway from the "blocked page" screen. */
	val allowOnce: MutableSet<String> = Collections.synchronizedSet(HashSet<String>())

	/** Desktop sites in this tab (null = the setting's default). */
	var desktop: Boolean? = null

	@Volatile
	private var internalPage = false
	@Volatile
	private var firstNavigation = openedByPage
	private var scriptGeneration = -1
	private val scripts = ArrayList<ScriptHandler>()
	private var legacyScripts = false
	private var sizeScript: ScriptHandler? = null
	private var sizeCfg = ""
	private var consentScript: ScriptHandler? = null
	private var consentCfg = ""
	/** The page size the page on screen was opened with (it is reloaded when that changes). */
	private var shownSize = 100
	private val assetLoader by lazy {
		WebViewAssetLoader.Builder()
			.setDomain(Blocker.ASSET_HOST)
			.addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(activity))
			.addPathHandler("/icons/", IconHandler())
			.build()
	}

	val isInternal: Boolean get() = onHome || internalPage

	val isLoaded: Boolean get() = pendingUrl == null

	// ── WebView ──────────────────────────────────────────────────────────────────────────────
	@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
	private fun createWebView(): WebView {
		val wv = WebView(activity)
		// Incognito tabs get their own cookies and site data (WebView 121 and newer); it is wiped when Loltab starts.
		if (incognito && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
			try {
				ProfileStore.getInstance().getOrCreateProfile(INCOGNITO_PROFILE)
				WebViewCompat.setProfile(wv, INCOGNITO_PROFILE)
			} catch (e: Exception) {
				// older WebView: no history is kept all the same
			}
		}
		val s = wv.settings
		s.javaScriptEnabled = true
		s.domStorageEnabled = true
		s.mediaPlaybackRequiresUserGesture = false
		s.setSupportMultipleWindows(true)
		s.javaScriptCanOpenWindowsAutomatically = false
		s.useWideViewPort = true
		s.loadWithOverviewMode = true
		s.setSupportZoom(true)
		s.builtInZoomControls = true
		s.displayZoomControls = false
		s.allowFileAccess = false
		s.allowContentAccess = false
		s.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
		s.cacheMode = WebSettings.LOAD_DEFAULT
		// Faster: no Safe Browsing look-up before each page (the URLhaus list already stops malware sites).
		if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
			try {
				WebSettingsCompat.setSafeBrowsingEnabled(s, false)
			} catch (e: Exception) {
				// older WebView
			}
		}
		// Tabs in the background give way to the one you look at.
		try {
			wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
		} catch (e: Throwable) {
			// Android before 8
		}
		applySettings(wv)

		// Pages see a normal Chrome, not "an app's WebView" (Google sign-in refuses those).
		if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
			try {
				WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, emptySet())
			} catch (e: Exception) {
				// older WebView
			}
		}

		wv.setBackgroundColor(activity.palette.bg)
		wv.isFocusable = true
		wv.isFocusableInTouchMode = true
		wv.overScrollMode = View.OVER_SCROLL_NEVER

		// Page scripts talk to Loltab through these.
		if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
			WebViewCompat.addWebMessageListener(wv, "loltabPage", setOf("*")) { view, message, origin, isMainFrame, reply ->
				PageChannel.onPageMessage(this, message.data ?: "", origin, isMainFrame) { answer ->
					activity.runOnUiThread {
						try {
							reply.postMessage(answer)
						} catch (e: Exception) {
							// the frame is gone
						}
					}
				}
			}
			WebViewCompat.addWebMessageListener(wv, "loltabApp", setOf("https://${Blocker.ASSET_HOST}")) { _, message, _, _, reply ->
				PageChannel.onAppMessage(this, message.data ?: "") { answer ->
					activity.runOnUiThread {
						try {
							reply.postMessage(answer)
						} catch (e: Exception) {
							// page gone
						}
					}
				}
			}
		} else {
			wv.addJavascriptInterface(LegacyBridge(), "loltabLegacy")
		}
		installScripts(wv)
		installSize(wv)
		installConsent(wv)

		wv.webViewClient = Client()
		wv.webChromeClient = Chrome()
		wv.setDownloadListener { url, userAgent, contentDisposition, mimeType, contentLength ->
			activity.download(url, userAgent, contentDisposition, mimeType, contentLength)
		}
		return wv
	}

	/** The sizes the size script gets: every site's, and the sites with their own. */
	private fun sizeConfig(): String {
		val p = activity.prefs
		return JSONObject().put("all", p.int(Prefs.KEY_PAGE_ZOOM).coerceIn(50, 200)).put("sites", p.obj(Prefs.KEY_SITE_ZOOM)).toString()
	}

	/** The page size script (Settings › Sites & size): added before each page's own scripts, again when the sizes change. */
	private fun installSize(wv: WebView) {
		if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
		val cfg = sizeConfig()
		if (cfg == sizeCfg && sizeScript != null) return
		sizeScript?.remove()
		sizeScript = WebViewCompat.addDocumentStartJavaScript(wv, Scripts.size(activity, cfg), setOf("*"))
		sizeCfg = cfg
	}

	/** Cookie pop-ups (Settings › Ad blocking): the script that answers them, for the next pages. */
	private fun installConsent(wv: WebView) {
		if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
		val cfg = Scripts.consentConfig(activity.prefs)
		if (cfg == consentCfg) return
		consentScript?.remove()
		consentScript = if (cfg.isEmpty()) null else WebViewCompat.addDocumentStartJavaScript(wv, Scripts.consent(activity, cfg), setOf("*"))
		consentCfg = cfg
	}

	fun consentChanged() {
		wv?.let { installConsent(it) }
	}

	/** The sizes changed (Menu › Page size, Settings): the page on screen takes its new size at once. */
	fun sizeChanged() {
		val w = wv ?: return
		installSize(w)
		if (isInternal || url.isEmpty()) return
		val want = activity.prefs.zoomFor(Uri.parse(url).host)
		if (want == shownSize) return
		shownSize = want
		// Without a reload: the size script lays the page out again (old WebViews: reload).
		w.evaluateJavascript("window.__loltabResize?(window.__loltabResize($want),'ok'):'no'") { r ->
			if (r == null || !r.contains("ok")) w.reload()
		}
	}

	/** Settings that follow Loltab's own settings (text size, desktop sites, cookies). */
	fun applySettings(wv: WebView? = this.wv) {
		if (wv == null) return
		val p = activity.prefs
		val s = wv.settings
		s.textZoom = p.int(Prefs.KEY_TEXT_ZOOM).coerceIn(50, 300)
		val desk = desktop ?: activity.desktopByDefault()
		val ua = if (desk) UserAgents.desktop(activity) else UserAgents.mobile(activity)
		if (s.userAgentString != ua) s.userAgentString = ua
		// The user agent alone isn't enough: sites also read the "client hints" (navigator.userAgentData,
		// Sec-CH-UA-Mobile/-Platform), which still said "Android phone" - so they sent the mobile site and the
		// "get the app" prompts. Desktop sites: the hints say a Linux desktop too.
		if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
			try {
				val base = defaultUaMetadata ?: WebSettingsCompat.getUserAgentMetadata(s).also { defaultUaMetadata = it }
				val want = if (!desk) base else UserAgentMetadata.Builder(base)
					.setMobile(false)
					.setPlatform("Linux")
					.setPlatformVersion("")
					.setArchitecture("x86")
					.setModel("")
					.setBitness(64)
					.build()
				if (WebSettingsCompat.getUserAgentMetadata(s) != want) WebSettingsCompat.setUserAgentMetadata(s, want)
			} catch (e: Exception) {
				// the user agent string above still applies
			}
		}
		CookieManager.getInstance().setAcceptThirdPartyCookies(wv, p.bool(Prefs.KEY_THIRD_PARTY_COOKIES))
	}

	/** Adds the page scripts (they run before each page's own scripts), or refreshes them. */
	private fun installScripts(wv: WebView) {
		val gen = Blocker.generation
		if (gen == scriptGeneration && (scripts.isNotEmpty() || legacyScripts)) return
		scriptGeneration = gen
		for (h in scripts) h.remove()
		scripts.clear()
		if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
			scripts.add(WebViewCompat.addDocumentStartJavaScript(wv, Scripts.page(activity), setOf("*")))
			scripts.add(WebViewCompat.addDocumentStartJavaScript(wv, Scripts.youtube(activity), Scripts.YOUTUBE_ORIGINS))
		} else {
			legacyScripts = true
		}
	}

	/** After the lists change: new generic selectors for the next pages. */
	fun refreshScripts() {
		wv?.let { installScripts(it) }
	}

	// ── Navigation ───────────────────────────────────────────────────────────────────────────
	/** Shows Loltab Home in this tab (the page underneath stays, Back goes to it). */
	fun showHome() {
		pendingUrl = null
		onHome = true
		url = Internal.HOME
		title = ""
		progress = 100
		icon = null
		pageHost = null
		blocked.set(0)
		wv?.let {
			it.stopLoading()
			it.onPause()
		}
		activity.onTabChanged(this)
	}

	/** From Home back to the page the tab had (Back on Home); false when there is none. */
	fun leaveHomeToPage(): Boolean {
		val w = wv ?: return false
		val page = w.url
		if (!onHome || page.isNullOrEmpty() || page == "about:blank") return false
		onHome = false
		url = page
		title = w.title ?: ""
		w.onResume()
		activity.onTabChanged(this)
		return true
	}

	fun load(target: String) {
		if (Internal.isHome(target)) {
			showHome()
			return
		}
		pendingUrl = null
		if (onHome && (wv == null || wv?.url.isNullOrEmpty() || wv?.url == "about:blank")) cameFromHome = true
		val wasHome = onHome
		onHome = false
		url = target
		if (wasHome) wv?.onResume()
		val host = Uri.parse(target).host
		if (host != null && target.startsWith("http") && !isAssetHost(host)) {
			val v = Blocker.decide(target, host, host, FilterEngine.T_DOCUMENT, wait = false)
			if (v.block && !allowOnce.contains(host)) {
				showBlocked(target, v.rule)
				return
			}
		}
		webView.loadUrl(target)
	}

	/** For restored tabs: remember the address, load it when the tab is opened. */
	fun loadLater(target: String, savedTitle: String) {
		pendingUrl = target
		url = target
		title = savedTitle
	}

	fun ensureLoaded() {
		val p = pendingUrl ?: return
		load(p)
	}

	/** Back from this tab's first page (it came from Home): Home again. */
	fun backToHome(): Boolean {
		if (onHome || !cameFromHome) return false
		if (canStepBack()) return false
		cameFromHome = false
		showHome()
		return true
	}

	/**
	 * How far Back goes in this tab, or 0: past a page that didn't load. Loltab's own error page stands on top of it,
	 * and one step back only tried it again and brought the same error, so Back never got any further.
	 */
	private fun backSteps(): Int {
		val w = wv ?: return 0
		if (!w.canGoBack()) return 0
		var steps = 1
		if (Internal.pageOf(w.url) == "error") {
			val failed = Uri.parse(w.url).getQueryParameter("u")
			val list = w.copyBackForwardList()
			while (w.canGoBackOrForward(-steps) && list.getItemAtIndex(list.currentIndex - steps)?.url == failed) steps++
			if (!w.canGoBackOrForward(-steps)) return 0
		}
		return steps
	}

	fun canStepBack(): Boolean = backSteps() > 0

	/** One page back; false when there is none. */
	fun stepBack(): Boolean {
		val steps = backSteps()
		if (steps <= 0) return false
		wv?.goBackOrForward(-steps)
		return true
	}

	fun showBlocked(target: String, rule: String?) {
		Stats.blocked()
		val page = Internal.url("blocked") + "?u=" + Uri.encode(target) + "&r=" + Uri.encode(rule ?: "")
		webView.loadUrl(page)
	}

	private fun errorPage(target: String, message: String): String =
		Internal.url("error") + "?u=" + Uri.encode(target) + "&e=" + Uri.encode(message)

	private fun showError(target: String, message: String) {
		webView.loadUrl(errorPage(target, message))
	}

	fun destroy() {
		val w = wv ?: return
		try {
			w.stopLoading()
			(w.parent as? android.view.ViewGroup)?.removeView(w)
			w.destroy()
		} catch (e: Exception) {
			// already gone
		}
		wv = null
	}

	private fun isAssetHost(host: String?) = host == Blocker.ASSET_HOST

	// ── Requests and pages ───────────────────────────────────────────────────────────────────
	private inner class Client : WebViewClient() {
		override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
			val uri = request.url
			val host = uri.host ?: return null
			if (isAssetHost(host)) return assetLoader.shouldInterceptRequest(uri)
			val scheme = uri.scheme ?: return null
			if (scheme != "http" && scheme != "https" && scheme != "ws" && scheme != "wss") return null
			val url = uri.toString()
			if (request.isForMainFrame) {
				pageHost = host
				blocked.set(0)
				activity.onBlockedCountChanged(this@Tab)
				val type = if (firstNavigation) FilterEngine.T_POPUP else FilterEngine.T_DOCUMENT
				var v = Blocker.decide(url, host, host, type)
				// A pop-up: also the rules for the site that opened it ("not from other sites", "only on this site").
				val opener = if (firstNavigation) parent?.pageHost else null
				if (!v.block && opener != null && Blocker.isOn(host)) v = Blocker.decide(url, host, opener, type)
				if (v.block && !allowOnce.contains(host)) {
					if (firstNavigation && activity.prefs.bool(Prefs.KEY_POPUPS)) {
						// A pop-up to an ad: close it.
						Stats.popup()
						activity.runOnUiThread { activity.closeTab(this@Tab, popupBlocked = true) }
						return empty()
					}
					activity.runOnUiThread { showBlocked(url, v.rule) }
					return empty()
				}
				firstNavigation = false
				return null
			}
			val accept = request.requestHeaders?.get("Accept")
			val type = FilterEngine.guessType(url, accept, false)
			val v = Blocker.decide(url, host, pageHost, type)
			if (v.block) {
				blocked.incrementAndGet()
				Stats.blocked()
				activity.onBlockedCountChanged(this@Tab)
				return empty()
			}
			return null
		}

		override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
			val uri = request.url
			val scheme = uri.scheme?.lowercase() ?: return false
			when (scheme) {
				"http", "https" -> {
					if (!request.isForMainFrame) return false
					val host = uri.host ?: return false
					if (isAssetHost(host)) return false
					// A page jumping to an app store by itself ("get the app"): stay on the site. A link you tap still opens.
					if (!request.hasGesture() && isAppStore(host, uri.path.orEmpty())) return true
					val v = Blocker.decide(uri.toString(), host, host, FilterEngine.T_DOCUMENT, wait = false)
					if (v.block && !allowOnce.contains(host)) {
						showBlocked(uri.toString(), v.rule)
						return true
					}
					return false
				}
				"about", "data", "blob", "javascript" -> return false
				"file", "content" -> return true // pages may not open your files
				else -> {
					// intent:, market:, mailto:, tel:… open the app that handles it, but only when
					// you tapped something (ads like to jump to the Play Store by themselves).
					if (!request.hasGesture()) return true
					activity.openExternal(uri.toString(), this@Tab)
					return true
				}
			}
		}

		override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
			super.onPageStarted(view, url, favicon)
			val u = url ?: ""
			this@Tab.url = u
			internalPage = Uri.parse(u).host == Blocker.ASSET_HOST
			icon = favicon
			if (legacyScripts && !internalPage) {
				view.evaluateJavascript(Scripts.page(activity), null)
				if (Scripts.isYouTube(u)) view.evaluateJavascript(Scripts.youtube(activity), null)
			}
			activity.onTabChanged(this@Tab)
		}

		override fun onPageCommitVisible(view: WebView, url: String?) {
			super.onPageCommitVisible(view, url)
			shownSize = if (internalPage) 100 else activity.prefs.zoomFor(Uri.parse(url ?: this@Tab.url).host)
			// Old WebViews without scripts that run first: as early as they allow.
			if (legacyScripts && !internalPage && shownSize != 100) view.evaluateJavascript(Scripts.size(activity, sizeConfig()), null)
		}

		override fun onPageFinished(view: WebView, url: String?) {
			super.onPageFinished(view, url)
			val u = url ?: return
			this@Tab.url = u
			if (legacyScripts && !internalPage) {
				// Old WebViews: make sure the scripts are there (they ignore a second copy).
				view.evaluateJavascript(Scripts.page(activity), null)
				if (Scripts.isYouTube(u)) view.evaluateJavascript(Scripts.youtube(activity), null)
			}
			if (!internalPage && !incognito) Store.addHistory(u, view.title)
			LoltabApp.saveCookies()
			activity.onTabChanged(this@Tab)
		}

		override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
			super.doUpdateVisitedHistory(view, url, isReload)
			if (url != null) {
				this@Tab.url = url
				activity.onTabChanged(this@Tab)
			}
		}

		override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
			super.onReceivedError(view, request, error)
			if (!request.isForMainFrame) return
			val code = error.errorCode
			// Cancelled loads (you went elsewhere) aren't errors.
			if (error.description?.contains("ERR_ABORTED") == true) return
			val target = request.url.toString()
			if (Uri.parse(target).host == Blocker.ASSET_HOST) return
			Reports.log("page didn't load: ${request.url.host} (${error.description ?: "error $code"})")
			showError(target, error.description?.toString() ?: "Error $code")
		}

		@SuppressLint("WebViewClientOnReceivedSslError")
		override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
			handler.cancel()
			val target = error.url ?: return
			if (Uri.parse(target).host == pageHost) {
				showError(target, "The site's security certificate isn't valid, so Loltab didn't open it.")
			}
		}

		override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
			// The page ran out of memory or crashed: start this tab again instead of closing Loltab.
			Reports.problem("page crashed", "the page engine stopped on ${Uri.parse(url).host ?: "a page"} (crash or out of memory)")
			activity.runOnUiThread { if (wv === view) pageEngineGone() }
			return true
		}
	}

	private fun empty(): WebResourceResponse =
		WebResourceResponse("text/plain", "utf-8", 204, "No Content", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0)))

	/**
	 * The page engine stopped: it crashed, or Android took its memory while Loltab was in the background. All tabs share
	 * it, so every tab gets this. The page on screen opens again; the others when you go to them (all at once ran out of
	 * memory again, and a video could start to play behind another app). A page that does it twice in a row isn't opened
	 * a third time by itself.
	 */
	private fun pageEngineGone() {
		val now = SystemClock.elapsedRealtime()
		val again = now - goneAt < 30_000
		goneAt = now
		dropWebView()
		if (onHome) {
			activity.onTabChanged(this)
			return
		}
		if (again && !internalPage) pendingUrl = errorPage(url, "The page stopped twice in a row. It may need more memory than this device has.")
		activity.onPageEngineGone(this)
	}

	private var goneAt = 0L

	/** The TV is short of memory: a tab in the background lets go of its page and loads it again when you open it. */
	fun sleep() {
		if (wv == null || onHome || incognito || openedByPage || !url.startsWith("http")) return
		dropWebView()
	}

	/** Away with the WebView; the tab keeps its address and loads it when it is shown again. */
	private fun dropWebView() {
		val old = wv ?: return
		wv = null
		(old.parent as? android.view.ViewGroup)?.removeView(old)
		try {
			old.destroy()
		} catch (e: Exception) {
			// already gone
		}
		scripts.clear()
		scriptGeneration = -1
		sizeScript = null
		sizeCfg = ""
		progress = 100
		if (!onHome) pendingUrl = url.ifEmpty { Internal.HOME }
	}

	// ── Browser features ─────────────────────────────────────────────────────────────────────
	private inner class Chrome : WebChromeClient() {
		override fun onProgressChanged(view: WebView, newProgress: Int) {
			progress = newProgress
			activity.onProgress(this@Tab)
		}

		override fun onReceivedTitle(view: WebView, t: String?) {
			title = t ?: ""
			if (!internalPage && !incognito && url.startsWith("http") && !t.isNullOrBlank()) Store.updateTitle(url, t)
			activity.onTabChanged(this@Tab)
		}

		override fun onReceivedIcon(view: WebView, bmp: Bitmap?) {
			icon = bmp
			val h = pageHost
			if (bmp != null && h != null && !internalPage && !incognito) Store.saveIcon(h, bmp)
			activity.onTabChanged(this@Tab)
		}

		override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
			if (!isUserGesture && activity.prefs.bool(Prefs.KEY_POPUPS)) {
				Stats.popup()
				activity.toast(activity.getString(R.string.popup_blocked))
				return false
			}
			val child = activity.newTab(null, foreground = true, parent = this@Tab, openedByPage = true)
			val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
			transport.webView = child.webView
			resultMsg.sendToTarget()
			return true
		}

		override fun onCloseWindow(window: WebView) {
			activity.closeTab(this@Tab)
		}

		override fun onShowCustomView(view: View, callback: CustomViewCallback) {
			activity.showFullscreen(view, callback)
		}

		override fun onHideCustomView() {
			activity.hideFullscreen()
		}

		override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean =
			activity.openFileChooser(callback, params)

		override fun onPermissionRequest(request: PermissionRequest) {
			// Protected video (Netflix-style DRM) is fine; camera and microphone are not asked for.
			if (request.resources.contains(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)) {
				request.grant(arrayOf(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID))
			} else {
				request.deny()
			}
		}

		override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback?) {
			callback?.invoke(origin, false, false)
		}

		// No grey "play" picture before videos start.
		override fun getDefaultVideoPoster(): Bitmap? = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
	}

	/** Old WebViews without message listeners: the page scripts post through this instead. */
	private inner class LegacyBridge {
		@JavascriptInterface
		fun post(message: String) {
			PageChannel.onPageMessage(this@Tab, message, null, true) { answer ->
				activity.runOnUiThread {
					webView.evaluateJavascript("window.__loltabReply&&window.__loltabReply(${org.json.JSONObject.quote(answer)})", null)
				}
			}
		}

		@JavascriptInterface
		fun app(message: String) {
			// Only Loltab's own pages may change settings.
			if (!internalPage) return
			PageChannel.onAppMessage(this@Tab, message) { answer ->
				activity.runOnUiThread {
					webView.evaluateJavascript("window.__loltabAppReply&&window.__loltabAppReply(${org.json.JSONObject.quote(answer)})", null)
				}
			}
		}
	}

	/** Serves saved site icons to Loltab Home: https://appassets.androidplatform.net/icons/<host>.png */
	private class IconHandler : WebViewAssetLoader.PathHandler {
		override fun handle(path: String): WebResourceResponse? {
			val host = path.removeSuffix(".png")
			val f: File = Store.iconFile(host)
			if (!f.isFile) return WebResourceResponse("image/png", null, 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
			return WebResourceResponse("image/png", null, FileInputStream(f))
		}
	}

	companion object {
		/** The WebView's own client hints, from before Loltab changed any (the phone/mobile ones). */
		@Volatile
		private var defaultUaMetadata: UserAgentMetadata? = null

		fun isAppStore(host: String, path: String): Boolean {
			val h = host.lowercase()
			return (h == "play.google.com" && path.startsWith("/store/apps")) || h == "apps.apple.com" || h == "itunes.apple.com" ||
				h == "appgallery.huawei.com" || h == "www.amazon.com" && path.startsWith("/gp/mas/")
		}

		const val INCOGNITO_PROFILE = "loltab-incognito"

		fun openExternalIntent(activity: MainActivity, url: String): Boolean {
			return try {
				val intent = if (url.startsWith("intent:")) Intent.parseUri(url, Intent.URI_INTENT_SCHEME) else Intent(Intent.ACTION_VIEW, Uri.parse(url))
				intent.addCategory(Intent.CATEGORY_BROWSABLE)
				intent.component = null
				intent.selector = null
				activity.startActivity(intent)
				true
			} catch (e: ActivityNotFoundException) {
				false
			} catch (e: Exception) {
				false
			}
		}
	}
}
