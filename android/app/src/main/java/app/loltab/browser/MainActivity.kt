package app.loltab.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.app.SearchManager
import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.FocusFinder
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import app.loltab.browser.filters.FilterLists
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Loltab's window: the toolbar, the tabs and the panels on top of them. */
class MainActivity : ComponentActivity() {
	val prefs: Prefs get() = LoltabApp.prefs
	var palette: Palette = Palette.AMBER
		private set
	private lateinit var ui: Ui
	private var isTv = false
	private var hasTouch = true
	private val main = Handler(Looper.getMainLooper())

	// Views
	private lateinit var root: FrameLayout
	private lateinit var column: LinearLayout
	private lateinit var topBar: LinearLayout
	private lateinit var marksBar: BookmarksBar
	private lateinit var progressLine: ProgressLine
	private lateinit var content: FrameLayout
	private lateinit var cursor: RemoteCursor
	private lateinit var backBtn: ImageView
	private lateinit var forwardBtn: ImageView
	private lateinit var reloadBtn: ImageView
	private lateinit var addressBox: LinearLayout
	private lateinit var siteIcon: ImageView
	private lateinit var address: EditText
	private lateinit var shieldIcon: ImageView
	private lateinit var shieldCount: TextView
	private lateinit var tabsCount: TextView
	private var suggestions: LinearLayout? = null
	private var keyboardUp = false
	private var panel: View? = null
	/** Where the selection was before a menu or a question opened over a screen. */
	private var focusBeforePanel: View? = null
	/** Settings or History over everything (Back closes it). */
	private var screen: View? = null
	private var homeView: HomeView? = null
	private lateinit var starBtn: ImageView
	private var zoomBtn: ImageView? = null
	/** OK is being held down (it brought the pointer out); its release must not click. */
	private var okHeld = false
	private var toastView: TextView? = null
	private var narrow = false

	// Tabs
	private val tabs = ArrayList<Tab>()
	var current: Tab? = null
		private set
	private var nextTabId = 0

	// Full-screen video
	private var customView: View? = null
	private var customCallback: WebChromeClient.CustomViewCallback? = null
	private var fullscreenHolder: FrameLayout? = null
	private var orientationBeforeFullscreen = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

	// Files and downloads
	private var fileCallback: ValueCallback<Array<Uri>>? = null
	private var pendingDownload: (() -> Unit)? = null
	private val pickFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
		fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data))
		fileCallback = null
	}
	private val storagePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
		val d = pendingDownload
		pendingDownload = null
		if (granted) d?.invoke() else toast(getString(R.string.download_needs_permission))
	}

	@Volatile
	private var updateInfo: JSONObject? = null
	private var lastBack = 0L
	private var blockedUiPending = false
	private var resumed = false

	/** Taken away again in onDestroy: what stays on these lists keeps the whole closed window in memory. */
	private val prefListener: (String) -> Unit = { key -> runOnUiThread { if (!isDestroyed) onPrefChanged(key) } }
	private val listsListener: () -> Unit = { runOnUiThread { tabs.forEach { it.refreshScripts() } } }
	private val syncApplied: (String) -> Unit = { message -> if (!isFinishing && !isDestroyed) onSettingsLoaded(message) }
	private val browsersCame: (String) -> Unit = { message ->
		if (!isFinishing && !isDestroyed) {
			marksChanged()
			if (message.isNotEmpty() && hasWindowFocus()) toast(message)
		}
	}
	private val syncMessage: (String) -> Unit = { if (!isFinishing && !isDestroyed) toast(it) }

	// ── Start ────────────────────────────────────────────────────────────────────────────────
	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		LoltabApp.startBrowsing(this)
		isTv = detectTv()
		hasTouch = packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
		palette = Palette.of(prefs.string(Prefs.KEY_THEME))
		ui = Ui(this, palette, prefs.int(Prefs.KEY_UI_SCALE).coerceIn(70, 160) / 100f)

		val crash = LoltabApp.takeLastCrash(this)
		applyShine()
		buildViews()
		applyOrientation()
		prefs.onChange(prefListener)
		Blocker.onRebuilt(listsListener)
		Store.onNewIcon = newIcon

		onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
			override fun handleOnBackPressed() = onBack()
		})

		if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
			try {
				ProfileStore.getInstance().deleteProfile(Tab.INCOGNITO_PROFILE) // last time's incognito cookies and data
			} catch (e: Exception) {
				// not there, or still in use
			}
		}
		val restored = restoreSession()
		// Opened again by Android (from Recents, after a restart): the link it was once opened with is among the tabs
		// already; each time added another tab with it.
		val reopened = savedInstanceState != null || intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
		val fromIntent = if (restored && reopened) false else handleIntent(intent)
		if (!restored && !fromIntent) newTab(homeUrl(), foreground = true)
		// Home is native and shows at once; the WebView (slow to start the first time) gets ready behind it.
		root.post {
			main.postDelayed({
				val t = current
				if (t != null && t.onHome && t.webViewOrNull == null) t.webView
			}, 500)
		}
		if (crash != null) {
			toast(getString(R.string.stopped_last_time))
			Reports.crash(crash)
		}
		// Settings kept on Li'Server: the newer copy (from another TV) at start; a hello to Li'Server a little later.
		LiSync.onApplied = syncApplied
		LiSync.onMessage = syncMessage
		LiSync.onBrowsers = browsersCame
		Thread { LiSync.startupSync() }.start()

		if (prefs.bool(Prefs.KEY_AUTO_UPDATE) && System.currentTimeMillis() - prefs.long(Prefs.KEY_LAST_UPDATE_CHECK) > 20 * 3600_000L) {
			Thread {
				try {
					checkForUpdate(force = false)
				} catch (e: Exception) {
					// offline: try another day
				}
			}.start()
		}
	}

	override fun onNewIntent(intent: Intent) {
		super.onNewIntent(intent)
		handleIntent(intent)
	}

	/** Bookmarks changed in Chrome or Edge: looked for every ten minutes while Loltab is open, and when it opens. Soon again while Google packs them. */
	private val lookAtBrowsers: Runnable = object : Runnable {
		override fun run() {
			val look = this
			Thread {
				LiSync.syncBrowsersQuietly(now = LiSync.googlePacking)
				runOnUiThread { if (resumed) lookAgain(look, LiSync.lookAgainIn()) }
			}.start()
		}
	}

	private fun lookAgain(look: Runnable, after: Long) {
		main.removeCallbacks(look)
		main.postDelayed(look, after)
	}

	override fun onResume() {
		super.onResume()
		resumed = true
		lookAgain(lookAtBrowsers, 5_000)
		current?.let { if (!it.onHome) if (it.webViewOrNull == null) reopen(it) else it.webViewOrNull?.onResume() }
		if (customView != null) enterImmersive()
	}

	override fun onPause() {
		resumed = false
		main.removeCallbacks(lookAtBrowsers)
		if (customView != null) noteWatched(tell = true)
		current?.webViewOrNull?.onPause()
		saveSession()
		Stats.save()
		CookieManager.getInstance().flush()
		super.onPause()
	}

	override fun onDestroy() {
		prefs.offChange(prefListener)
		Blocker.offRebuilt(listsListener)
		if (Store.onNewIcon === newIcon) Store.onNewIcon = null
		main.removeCallbacks(showNewIcons)
		if (LiSync.onApplied === syncApplied) LiSync.onApplied = null
		if (LiSync.onMessage === syncMessage) LiSync.onMessage = null
		if (LiSync.onBrowsers === browsersCame) LiSync.onBrowsers = null
		for (t in tabs) t.destroy()
		tabs.clear()
		super.onDestroy()
	}

	/** Almost no memory left: tabs you aren't looking at let go of their pages, before Android ends the page engine for all. */
	override fun onTrimMemory(level: Int) {
		super.onTrimMemory(level)
		@Suppress("DEPRECATION")
		if (level != ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL && level < ComponentCallbacks2.TRIM_MEMORY_MODERATE) return
		val now = current
		// (not a page that opened the one you look at: signing in often works that way)
		for (t in tabs) if (t !== now && t !== now?.parent && tabs.none { it.parent === t }) t.sleep()
	}

	private fun detectTv(): Boolean {
		val m = getSystemService(UI_MODE_SERVICE) as? UiModeManager
		return m?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
			packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
	}

	fun desktopByDefault(): Boolean = when (prefs.string(Prefs.KEY_DESKTOP)) {
		"on" -> true
		"off" -> false
		else -> isTv
	}

	private fun cursorActive(): Boolean = when (prefs.string(Prefs.KEY_CURSOR)) {
		"on" -> true
		"off" -> false
		else -> isTv || !hasTouch
	}

	fun homeUrl(): String = prefs.string(Prefs.KEY_HOME_PAGE).trim().ifEmpty { Internal.HOME }

	val isTvDevice: Boolean get() = isTv

	// ── Views ────────────────────────────────────────────────────────────────────────────────
	private fun buildViews() {
		root = FrameLayout(this)
		root.setBackgroundColor(palette.bar)
		setContentView(root)
		column = LinearLayout(this)
		column.orientation = LinearLayout.VERTICAL
		root.addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
		topBar = buildTopBar()
		column.addView(topBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(56)))
		addMarksBar()
		progressLine = ProgressLine()
		column.addView(progressLine, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(2)))
		content = FrameLayout(this)
		content.setBackgroundColor(palette.bg)
		column.addView(content, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
		addHomeView()
		// The pointer covers the whole window, so it can go up onto the toolbar like a mouse.
		cursor = RemoteCursor(this, ui)
		cursor.speed = prefs.int(Prefs.KEY_CURSOR_SPEED).coerceIn(40, 250) / 100f
		cursor.bars = { listOf(topBar, marksBar) }
		cursor.onBarClick = { v -> pointerClick(v) }
		root.addView(cursor, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
		applySystemBars()

		// Phones draw behind the status and navigation bars (Android 15+): keep clear of them and
		// of the keyboard.
		root.setOnApplyWindowInsetsListener { v, insets ->
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
				val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
				val ime = insets.getInsets(WindowInsets.Type.ime())
				v.setPadding(bars.left, bars.top, bars.right, max(bars.bottom, ime.bottom))
				val imeNow = insets.isVisible(WindowInsets.Type.ime())
				if (keyboardUp && !imeNow) onKeyboardClosed()
				keyboardUp = imeNow
				WindowInsets.CONSUMED
			} else {
				@Suppress("DEPRECATION")
				v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
				@Suppress("DEPRECATION")
				insets.consumeSystemWindowInsets()
			}
		}
	}

	/** The bookmarks bar, right under the address bar. */
	private fun addMarksBar() {
		marksBar = BookmarksBar(this, ui)
		marksBar.visibility = if (wantMarksBar()) View.VISIBLE else View.GONE
		column.addView(marksBar, 1, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(BookmarksBar.HEIGHT + 5)))
	}

	/** Settings › Bookmarks: always, not on Home (it has them as tiles), or never. On a phone held upright there is no room for it. */
	private fun wantMarksBar(): Boolean = !narrow && when (prefs.string(Prefs.KEY_MARKS_BAR)) {
		"off" -> false
		"web" -> current?.onHome != true
		else -> true
	}

	private fun addHomeView() {
		val h = HomeView(this, ui)
		h.visibility = View.GONE
		content.addView(h, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
		homeView = h
	}

	/** Loltab Home over the page when the tab is on Home. */
	private fun showHomeIfNeeded() {
		val h = homeView ?: return
		val t = current
		val on = t?.onHome == true
		val w = t?.webViewOrNull
		if (on) {
			// The page under Home must not take the selection (the arrows went to it, out of sight - 17 Dec),
			// and the pointer has nothing to point at here.
			w?.let { pageSelectable(it, false) }
			if (h.visibility != View.VISIBLE) {
				h.refresh()
				h.visibility = View.VISIBLE
				cursor.hideNow()
				val f = currentFocus
				if (f == null || !isInside(f, topBar) && !isInside(f, marksBar)) h.post { if (current?.onHome == true) h.focusFirst() }
			}
		} else {
			w?.let { pageSelectable(it, true) }
			if (h.visibility == View.VISIBLE) {
				val homeHadFocus = h.findFocus() != null
				h.visibility = View.GONE
				// a tile opened a site: the selection goes into the page, not off somewhere
				if (homeHadFocus && w != null && !address.hasFocus()) main.post { if (current?.onHome == false) focusContent() }
			}
		}
	}

	private fun pageSelectable(w: WebView, on: Boolean) {
		if (w.isFocusable == on) return
		if (!on && w.hasFocus()) w.clearFocus()
		w.isFocusable = on
		w.isFocusableInTouchMode = on
		w.descendantFocusability = if (on) ViewGroup.FOCUS_AFTER_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS
	}

	/** The L button: your bookmarks and the sites you visited lately, with the selection on the first tile. */
	private fun openBookmarksAndRecent() {
		closePanels()
		val t = current ?: newTab(null, foreground = true)
		if (!t.onHome) t.showHome() else refreshChrome()
		cursor.hideNow()
		hideSuggestions()
		address.clearFocus()
		homeView?.let { h -> h.post { h.scrollTo(0, 0); h.focusFirst() } }
	}

	/** The selection into the page: Home's first bookmark, or the web page. */
	fun focusContent() {
		val t = current ?: return
		if (t.onHome) homeView?.focusFirst()
		else t.webViewOrNull?.let {
			it.requestFocus()
			cursor.intoPage(it)
		}
	}

	/** OK with the pointer on the toolbar: press that button (the address bar: type an address). */
	private fun pointerClick(v: View) {
		if (v === address || v === addressBox) {
			focusAddress()
			showKeyboard()
			return
		}
		if (v.isEnabled) v.performClick()
	}

	/** The on-screen keyboard went away while typing: the suggestions under the address bar get the selection. */
	private fun onKeyboardClosed() {
		if (!address.hasFocus()) return
		val first = suggestions?.takeIf { it.childCount > 0 }?.getChildAt(0) ?: return
		first.post { if (address.hasFocus()) first.requestFocus() }
	}

	private fun buildTopBar(): LinearLayout {
		val bar = LinearLayout(this)
		bar.orientation = LinearLayout.HORIZONTAL
		bar.gravity = Gravity.CENTER_VERTICAL
		bar.setBackgroundColor(palette.bar)
		bar.setPadding(ui.dp(8), ui.dp(6), ui.dp(6), ui.dp(6))
		val widthDp = resources.configuration.screenWidthDp / ui.scale
		narrow = widthDp < 560

		val logo = ImageView(this)
		logo.setImageResource(R.drawable.ic_launcher)
		logo.contentDescription = getString(R.string.home)
		logo.background = ui.focusBg(Color.TRANSPARENT, 12f, Color.TRANSPARENT)
		logo.setPadding(ui.dp(3), ui.dp(3), ui.dp(3), ui.dp(3))
		logo.isFocusable = true
		logo.isClickable = true
		logo.setOnClickListener { openBookmarksAndRecent() }
		bar.addView(logo, LinearLayout.LayoutParams(ui.dp(42), ui.dp(42)))

		backBtn = ui.iconButton(R.drawable.ic_back, getString(R.string.back)) { goBack() }
		forwardBtn = ui.iconButton(R.drawable.ic_forward, getString(R.string.forward)) { current?.webViewOrNull?.goForward() }
		reloadBtn = ui.iconButton(R.drawable.ic_refresh, getString(R.string.reload)) { reloadOrStop() }
		val btn = LinearLayout.LayoutParams(ui.dp(42), ui.dp(42))
		bar.addView(backBtn, LinearLayout.LayoutParams(btn))
		if (!narrow) bar.addView(forwardBtn, LinearLayout.LayoutParams(btn))
		bar.addView(reloadBtn, LinearLayout.LayoutParams(btn))
		// Page size, one press away.
		zoomBtn = if (narrow) null else ui.iconButton(R.drawable.ic_zoom, getString(R.string.zoom)) {
			val t = current
			val h = t?.takeIf { !it.isInternal }?.let { Uri.parse(it.url).host }
			if (h != null) showZoom(h) else toast("Page size is for websites")
		}.also { bar.addView(it, LinearLayout.LayoutParams(btn)) }

		// The address pill: site icon, address, Shield.
		addressBox = LinearLayout(this)
		addressBox.orientation = LinearLayout.HORIZONTAL
		addressBox.gravity = Gravity.CENTER_VERTICAL
		addressBox.background = ui.rounded(palette.surface, 22f, ui.dp(1), palette.border)
		addressBox.setPadding(ui.dp(12), 0, ui.dp(4), 0)
		addressBox.setOnClickListener {
			focusAddress()
			showKeyboard()
		}
		siteIcon = ImageView(this)
		siteIcon.imageTintList = ColorStateList.valueOf(palette.text3)
		addressBox.addView(siteIcon, LinearLayout.LayoutParams(ui.dp(16), ui.dp(16)))
		address = EditText(this)
		address.background = null
		address.isSingleLine = true
		address.maxLines = 1
		address.setTextColor(palette.text)
		address.setHintTextColor(palette.text3)
		address.hint = getString(R.string.address_hint)
		address.textSize = ui.sp(15f)
		address.typeface = ui.sans
		address.ellipsize = TextUtils.TruncateAt.END
		address.id = View.generateViewId()
		address.setSelectAllOnFocus(true)
		address.imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
		address.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
		address.setPadding(ui.dp(8), 0, ui.dp(4), 0)
		address.highlightColor = ui.withAlpha(palette.accent, 0.35f)
		address.setOnFocusChangeListener { _, has -> onAddressFocus(has) }
		address.setOnEditorActionListener { _, action, event ->
			if (action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_DONE || action == EditorInfo.IME_ACTION_SEARCH ||
				event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
			) {
				submitAddress()
				true
			} else false
		}
		address.addTextChangedListener(object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
			override fun afterTextChanged(s: Editable?) {
				if (address.hasFocus()) showSuggestions(s?.toString() ?: "")
			}
		})
		addressBox.addView(address, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

		// Bookmark this page: one press (amber when it's bookmarked).
		starBtn = ImageView(this)
		starBtn.setImageResource(R.drawable.ic_star_border)
		starBtn.contentDescription = "Bookmark this page"
		starBtn.background = ui.focusBg(Color.TRANSPARENT, 16f)
		val sp0 = ui.dp(7)
		starBtn.setPadding(sp0, sp0, sp0, sp0)
		starBtn.isFocusable = true
		starBtn.isClickable = true
		starBtn.setOnClickListener { toggleBookmark() }
		// Holding it: this page's bookmark with its name, address and folder.
		starBtn.setOnLongClickListener {
			editThisBookmark()
			true
		}
		addressBox.addView(starBtn, LinearLayout.LayoutParams(ui.dp(34), ui.dp(34)))

		val shield = LinearLayout(this)
		shield.orientation = LinearLayout.HORIZONTAL
		shield.gravity = Gravity.CENTER_VERTICAL
		shield.background = ui.focusBg(Color.TRANSPARENT, 16f)
		shield.setPadding(ui.dp(8), ui.dp(6), ui.dp(10), ui.dp(6))
		shield.isFocusable = true
		shield.isClickable = true
		shield.contentDescription = getString(R.string.shield)
		shield.setOnClickListener { showShield() }
		shieldIcon = ImageView(this)
		shieldIcon.setImageResource(R.drawable.ic_shield)
		shieldIcon.imageTintList = ColorStateList.valueOf(palette.accent)
		shield.addView(shieldIcon, LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)))
		shieldCount = ui.text("", 12f, palette.accent, ui.sansBold)
		val scp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
		scp.marginStart = ui.dp(4)
		shield.addView(shieldCount, scp)
		addressBox.addView(shield, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(34)))

		val ap = LinearLayout.LayoutParams(0, ui.dp(42), 1f)
		ap.marginStart = ui.dp(6)
		ap.marginEnd = ui.dp(4)
		bar.addView(addressBox, ap)

		// Tabs: a rounded square with the number of tabs, like other browsers.
		val tabsBtn = FrameLayout(this)
		tabsBtn.background = ui.focusBg(Color.TRANSPARENT, 12f)
		tabsBtn.isFocusable = true
		tabsBtn.isClickable = true
		tabsBtn.contentDescription = getString(R.string.tabs)
		tabsBtn.setOnClickListener { showTabs() }
		tabsCount = ui.text("1", 12f, palette.text2, ui.sansBold)
		tabsCount.gravity = Gravity.CENTER
		tabsCount.background = ui.rounded(Color.TRANSPARENT, 6f, ui.dp(2), palette.text2)
		tabsBtn.addView(tabsCount, FrameLayout.LayoutParams(ui.dp(22), ui.dp(22), Gravity.CENTER))
		tabsBtn.setOnFocusChangeListener { _, has ->
			val c = if (has) palette.accent else palette.text2
			tabsCount.setTextColor(c)
			tabsCount.background = ui.rounded(Color.TRANSPARENT, 6f, ui.dp(2), c)
		}
		bar.addView(tabsBtn, LinearLayout.LayoutParams(btn))
		bar.addView(ui.iconButton(R.drawable.ic_more, getString(R.string.menu)) { showMenu() }, LinearLayout.LayoutParams(btn))
		return bar
	}

	/** The thin loading line under the toolbar. */
	private inner class ProgressLine : View(this@MainActivity) {
		var value = 100
			set(v) {
				field = v
				invalidate()
			}
		private val paint = Paint()

		override fun onDraw(canvas: Canvas) {
			if (value >= 100) return
			paint.color = palette.accent
			canvas.drawRect(0f, 0f, width * max(value, 8) / 100f, height.toFloat(), paint)
		}
	}

	@Suppress("DEPRECATION")
	private fun applySystemBars() {
		if (Build.VERSION.SDK_INT < 35) {
			window.statusBarColor = palette.bar
			window.navigationBarColor = palette.bar
		}
	}

	/** Theme or size changed in Settings: redraw the toolbar (tabs stay as they are). */
	private fun restyle() {
		palette = Palette.of(prefs.string(Prefs.KEY_THEME))
		ui.palette = palette
		ui.scale = prefs.int(Prefs.KEY_UI_SCALE).coerceIn(70, 160) / 100f
		closePanels()
		root.setBackgroundColor(palette.bar)
		content.setBackgroundColor(palette.bg)
		column.removeView(topBar)
		column.removeView(marksBar)
		topBar = buildTopBar()
		column.addView(topBar, 0, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(56)))
		addMarksBar()
		progressLine.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui.dp(2))
		cursor.applyPalette()
		toastView?.let { root.removeView(it) }
		toastView = null
		applySystemBars()
		for (t in tabs) t.webViewOrNull?.setBackgroundColor(palette.bg)
		homeView?.let { content.removeView(it) }
		addHomeView()
		cursor.bringToFront()
		homeView?.visibility = View.GONE
		val wasSettings = screen is SettingsScreen
		closeScreen()
		refreshChrome()
		if (wasSettings) openSettings("look")
	}

	// ── Address bar ──────────────────────────────────────────────────────────────────────────
	private fun onAddressFocus(has: Boolean) {
		addressBox.background = ui.rounded(palette.surface, 22f, ui.dp(if (has) 2 else 1), if (has) palette.accent else palette.border)
		if (has) {
			if (suggestions != null) {
				// back up from the suggestions: keep what you typed
				address.setSelection(address.text.length)
				return
			}
			val t = current
			val full = t?.let { Internal.display(it.url) ?: it.url } ?: ""
			address.setText(full)
			address.selectAll()
			if (!isTv) showKeyboard()
		} else address.post { leftAddressOrSuggestions() }
	}

	/** The selection left the address bar: unless it went down into the suggestions, they close. */
	private fun leftAddressOrSuggestions() {
		if (address.hasFocus() || suggestions?.findFocus() != null) return
		hideSuggestions()
		refreshAddress()
	}

	private fun showKeyboard() {
		address.post {
			val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
			imm.showSoftInput(address, InputMethodManager.SHOW_IMPLICIT)
		}
	}

	private fun hideKeyboard() {
		val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
		imm.hideSoftInputFromWindow(address.windowToken, 0)
	}

	fun focusAddress() {
		closePanels()
		address.requestFocus()
	}

	private fun submitAddress() {
		val text = address.text.toString()
		hideKeyboard()
		hideSuggestions()
		go(text)
		focusContent()
	}

	private fun refreshAddress() {
		if (address.hasFocus() || suggestions?.findFocus() != null) return
		val t = current ?: return
		val shown = Internal.display(t.url) ?: prettyUrl(t.url)
		address.setText(shown)
		val uri = Uri.parse(t.url)
		siteIcon.setImageResource(
			when {
				t.isInternal && Internal.pageOf(t.url) == "home" -> R.drawable.ic_search
				t.isInternal -> R.drawable.ic_info
				uri.scheme == "https" -> R.drawable.ic_lock
				t.url.isEmpty() -> R.drawable.ic_search
				else -> R.drawable.ic_info
			}
		)
	}

	private fun prettyUrl(url: String): String {
		if (!url.startsWith("http")) return url
		val u = Uri.parse(url)
		val host = (u.host ?: return url).removePrefix("www.")
		return host
	}

	private fun showSuggestions(text: String) {
		val q = text.trim()
		if (q.isEmpty() || current?.let { (Internal.display(it.url) ?: it.url) == text } == true) {
			hideSuggestions()
			return
		}
		val box = suggestions ?: LinearLayout(this).also { s ->
			s.orientation = LinearLayout.VERTICAL
			s.background = ui.rounded(palette.surface, 16f, ui.dp(1), palette.border)
			s.elevation = ui.dp(8).toFloat()
			s.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
			val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP)
			lp.topMargin = topBar.bottom + root.paddingTop - ui.dp(2)
			lp.leftMargin = ui.dp(10)
			lp.rightMargin = ui.dp(10)
			root.addView(s, lp)
			suggestions = s
		}
		box.removeAllViews()
		val first = toUrl(q)
		val isSearch = first == searchUrl(q)
		box.addView(suggestionRow(if (isSearch) R.drawable.ic_search else R.drawable.ic_globe,
			if (isSearch) getString(R.string.search_for, engineName(), q) else q, if (isSearch) null else first) {
			hideKeyboard()
			hideSuggestions()
			go(q)
			focusContent()
		})
		for ((url, title) in Store.suggest(q, 6)) {
			box.addView(suggestionRow(R.drawable.ic_history, title.ifBlank { prettyUrl(url) }, url) {
				hideKeyboard()
				hideSuggestions()
				go(url)
				focusContent()
			})
		}
		for (i in 0 until box.childCount) {
			val r = box.getChildAt(i)
			r.nextFocusLeftId = r.id
			r.nextFocusRightId = r.id
			if (i == 0) r.nextFocusUpId = address.id
			if (i == box.childCount - 1) r.nextFocusDownId = r.id
		}
	}

	private fun suggestionRow(icon: Int, title: String, url: String?, onClick: () -> Unit): View {
		val row = LinearLayout(this)
		row.orientation = LinearLayout.HORIZONTAL
		row.gravity = Gravity.CENTER_VERTICAL
		row.background = ui.focusBg(Color.TRANSPARENT, 12f)
		row.setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9))
		row.isFocusable = true
		row.isClickable = true
		row.id = View.generateViewId()
		row.setOnClickListener { onClick() }
		row.setOnFocusChangeListener { _, has -> if (!has) row.post { leftAddressOrSuggestions() } }
		val i = ImageView(this)
		i.setImageResource(icon)
		i.imageTintList = ColorStateList.valueOf(palette.text2)
		row.addView(i, LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)))
		val texts = LinearLayout(this)
		texts.orientation = LinearLayout.VERTICAL
		val t = ui.text(title, 15f)
		t.isSingleLine = true
		t.ellipsize = TextUtils.TruncateAt.END
		texts.addView(t)
		if (url != null) {
			val u = ui.text(url.removePrefix("https://").removePrefix("http://"), 12f, palette.text3)
			u.isSingleLine = true
			u.ellipsize = TextUtils.TruncateAt.END
			val up = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
			up.topMargin = ui.dp(3)
			texts.addView(u, up)
		}
		val tp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
		tp.marginStart = ui.dp(14)
		row.addView(texts, tp)
		return row
	}

	private fun hideSuggestions() {
		suggestions?.let { root.removeView(it) }
		suggestions = null
	}

	// ── Navigation ───────────────────────────────────────────────────────────────────────────
	private val searchEngines = linkedMapOf(
		"google" to Pair("Google", "https://www.google.com/search?q=%s"),
		"duckduckgo" to Pair("DuckDuckGo", "https://duckduckgo.com/?q=%s"),
		"brave" to Pair("Brave Search", "https://search.brave.com/search?q=%s"),
		"startpage" to Pair("Startpage", "https://www.startpage.com/do/search?q=%s"),
		"bing" to Pair("Bing", "https://www.bing.com/search?q=%s"),
		"ecosia" to Pair("Ecosia", "https://www.ecosia.org/search?q=%s"),
	)

	fun engineName(): String = (searchEngines[prefs.string(Prefs.KEY_SEARCH)] ?: searchEngines.getValue("google")).first

	private fun searchUrl(q: String): String {
		val template = (searchEngines[prefs.string(Prefs.KEY_SEARCH)] ?: searchEngines.getValue("google")).second
		return template.replace("%s", Uri.encode(q.trim()))
	}

	private val hostLike = Regex("^(localhost|[\\p{L}\\d-]+(\\.[\\p{L}\\d-]+)*\\.[\\p{L}]{2,}|\\d{1,3}(\\.\\d{1,3}){3}|\\[[0-9a-fA-F:]+])(:\\d{1,5})?([/?#].*)?$")
	private val localLike = Regex("^(localhost|\\d{1,3}(\\.\\d{1,3}){3}|\\[[0-9a-fA-F:]+])(:\\d{1,5})?([/?#].*)?$")

	/** What the address bar's text means: one of Loltab's pages, an address or a search. */
	fun toUrl(input: String): String? {
		val s = input.trim()
		if (s.isEmpty()) return null
		Internal.resolve(s)?.let { return it }
		val lower = s.lowercase()
		if (lower.startsWith("http://") || lower.startsWith("https://")) return s
		if (lower == "about:blank") return s
		if (!s.contains(' ') && hostLike.matches(s)) return (if (localLike.matches(s)) "http://" else "https://") + s
		return searchUrl(s)
	}

	/** The search engines for Settings: id to name. */
	fun searchEngineList(): List<Pair<String, String>> = searchEngines.map { it.key to it.value.first }

	fun go(input: String, tab: Tab? = current) {
		// Loltab's own screens open over everything, the tab stays where it is.
		Internal.screen(input)?.let { (page, hash) ->
			when (page) {
				"settings" -> {
					openSettings(hash)
					return
				}
				"history" -> {
					openHistory()
					return
				}
			}
		}
		val url = toUrl(input) ?: return
		val t = tab ?: newTab(null, foreground = true)
		closePanels()
		t.load(url)
		if (t === current) refreshChrome()
	}

	private fun goBack() {
		val t = current ?: return
		if (t.onHome) {
			t.leaveHomeToPage()
			return
		}
		when {
			t.stepBack() -> Unit
			t.backToHome() -> Unit
			t.parent != null || t.openedByPage -> closeTab(t)
		}
	}

	private fun reloadOrStop() {
		val t = current ?: return
		if (t.onHome) {
			homeView?.refresh()
			return
		}
		if (t.progress < 100) t.webViewOrNull?.stopLoading() else if (!t.isLoaded) t.ensureLoaded() else t.webView.reload()
	}

	// ── Tabs ─────────────────────────────────────────────────────────────────────────────────
	fun newTab(url: String?, foreground: Boolean, parent: Tab? = null, openedByPage: Boolean = false, incognito: Boolean = false): Tab {
		val t = Tab(this, ++nextTabId, parent, openedByPage, incognito || parent?.incognito == true)
		val at = if (parent != null) tabs.indexOf(parent) + 1 else tabs.size
		tabs.add(at.coerceIn(0, tabs.size), t)
		if (url != null) t.load(url)
		if (foreground) switchTo(t) else refreshChrome()
		// Keep it reasonable on small TV boxes.
		while (tabs.size > MAX_TABS) {
			val old = tabs.firstOrNull { it !== current && it !== t } ?: break
			closeTab(old)
		}
		return t
	}

	fun switchTo(t: Tab) {
		val old = current
		if (old === t && (t.onHome || t.webViewOrNull?.parent === content)) {
			refreshChrome()
			return
		}
		if (old != null && old !== t) {
			old.webViewOrNull?.let {
				it.onPause()
				content.removeView(it)
			}
		}
		current = t
		attachWebView(t)
		t.ensureLoaded()
		refreshChrome()
		if (!address.hasFocus()) focusContent()
	}

	/** Puts the tab's WebView on screen (under Home and the pointer). A tab on Home without one gets none yet. */
	private fun attachWebView(t: Tab) {
		val w = t.webViewOrNull ?: if (t.onHome) return else t.webView
		if (w.parent !== content) {
			(w.parent as? ViewGroup)?.removeView(w)
			content.addView(w, 0, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
		}
		pageSelectable(w, !t.onHome)
		if (!t.onHome) w.onResume()
	}

	/** A tab made its WebView (Tab.webView): on screen if it's the tab you look at. */
	fun onWebViewCreated(t: Tab) {
		if (t === current) main.post { if (t === current) attachWebView(t) }
	}

	fun closeTab(t: Tab, popupBlocked: Boolean = false) {
		val i = tabs.indexOf(t)
		if (i < 0) return
		tabs.removeAt(i)
		if (current === t) {
			t.webViewOrNull?.let { content.removeView(it) }
			current = null
			val next = t.parent?.takeIf { it in tabs } ?: tabs.getOrNull(min(i, tabs.size - 1))
			if (next != null) switchTo(next) else newTab(homeUrl(), foreground = true)
		}
		for (other in tabs) if (other.parent === t) other.parent = t.parent
		t.destroy()
		if (popupBlocked) toast(getString(R.string.popup_blocked))
		refreshChrome()
	}

	/** The page engine stopped (see Tab): the page on screen opens again, now or when you come back to Loltab. */
	fun onPageEngineGone(t: Tab) {
		if (t !== current || isDestroyed) return
		hideFullscreen() // its video went with the page
		if (resumed) reopen(t) else refreshChrome()
	}

	private fun reopen(t: Tab) {
		attachWebView(t)
		t.ensureLoaded()
		refreshChrome()
		if (screen == null && panel == null && !address.hasFocus() && !t.onHome) focusContent()
	}

	// ── Keeping the toolbar up to date ───────────────────────────────────────────────────────
	fun onTabChanged(t: Tab) {
		if (t === current) refreshChrome()
	}

	fun onProgress(t: Tab) {
		if (t !== current) return
		progressLine.value = t.progress
		reloadBtn.setImageResource(if (t.progress < 100) R.drawable.ic_close else R.drawable.ic_refresh)
	}

	/** Called from the WebView's request threads: updates the Shield count at most 4 times a second. */
	fun onBlockedCountChanged(t: Tab) {
		if (t !== current || blockedUiPending) return
		blockedUiPending = true
		main.postDelayed({
			blockedUiPending = false
			updateShield()
		}, 250)
	}

	private fun refreshChrome() {
		val t = current ?: return
		val w = t.webViewOrNull
		backBtn.isEnabled = if (t.onHome) !w?.url.isNullOrEmpty() && w?.url != "about:blank" else (t.canStepBack() || t.cameFromHome || t.parent != null || t.openedByPage)
		forwardBtn.isEnabled = !t.onHome && w?.canGoForward() == true
		showHomeIfNeeded()
		val bar = if (wantMarksBar()) View.VISIBLE else View.GONE
		if (marksBar.visibility != bar) marksBar.visibility = bar
		val web = !t.isInternal && t.url.startsWith("http")
		starBtn.visibility = if (web) View.VISIBLE else View.GONE
		val fav = web && Store.isFavorite(t.url)
		starBtn.setImageResource(if (fav) R.drawable.ic_star else R.drawable.ic_star_border)
		starBtn.imageTintList = ui.tint(if (fav) palette.accent else palette.text3, palette.accent)
		zoomBtn?.isEnabled = web
		progressLine.value = if (t.isLoaded) t.progress else 100
		reloadBtn.setImageResource(if (t.isLoaded && t.progress < 100) R.drawable.ic_close else R.drawable.ic_refresh)
		tabsCount.text = if (tabs.size > 99) ":D" else tabs.size.toString()
		refreshAddress()
		updateShield()
	}

	private fun updateShield() {
		val t = current ?: return
		val host = t.pageHost
		val on = !t.isInternal && Blocker.isOn(host)
		shieldIcon.imageTintList = ColorStateList.valueOf(if (on) palette.accent else palette.text3)
		val n = t.blocked.get()
		shieldCount.text = if (on && n > 0) (if (n > 999) "999+" else n.toString()) else ""
		shieldCount.visibility = if (shieldCount.text.isEmpty()) View.GONE else View.VISIBLE
	}

	// ── Panels: menu, tabs, Shield ───────────────────────────────────────────────────────────
	private fun openPanel(view: View, lp: FrameLayout.LayoutParams, first: View?) {
		closePanels()
		hideSuggestions()
		focusBeforePanel = currentFocus
		val scrim = PanelHolder()
		scrim.setBackgroundColor(ui.withAlpha(Color.BLACK, 0.35f))
		scrim.isClickable = true
		scrim.setOnClickListener { closePanels() }
		scrim.addView(view, lp)
		root.addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
		panel = scrim
		(first ?: view).requestFocus()
	}

	/** The arrows stay inside a menu or a question while it is open (they went on to what lies behind it). */
	private inner class PanelHolder : FrameLayout(this@MainActivity) {
		override fun focusSearch(focused: View?, direction: Int): View? = FocusFinder.getInstance().findNextFocus(this, focused, direction)
	}

	fun closePanels(): Boolean {
		val p = panel ?: return false
		root.removeView(p)
		panel = null
		val back = focusBeforePanel
		focusBeforePanel = null
		if (back != null && back.isAttachedToWindow && back.isShown && back.requestFocus()) return true
		val sc = screen
		when {
			sc is SettingsScreen -> sc.focusFirst()
			sc is HistoryScreen -> sc.focusFirst()
			sc is BookmarksScreen -> sc.focusFirst()
			current?.webViewOrNull?.hasFocus() != true && !address.hasFocus() -> focusContent()
		}
		return true
	}

	private fun dropdown(): LinearLayout {
		val box = LinearLayout(this)
		box.orientation = LinearLayout.VERTICAL
		box.background = ui.rounded(palette.surface, 18f, ui.dp(1), palette.border)
		box.elevation = ui.dp(10).toFloat()
		box.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
		box.isClickable = true
		return box
	}

	private fun dropdownParams(width: Int): FrameLayout.LayoutParams {
		val lp = FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
		lp.topMargin = topBar.bottom + root.paddingTop
		lp.rightMargin = ui.dp(8) + root.paddingRight
		return lp
	}

	private fun showMenu() {
		val t = current
		val box = dropdown()
		val rows = ArrayList<View>()
		fun add(icon: Int, label: String, value: String? = null, action: () -> Unit) {
			val r = ui.menuRow(icon, label, value) {
				closePanels()
				action()
			}
			rows.add(r)
			box.addView(r)
		}
		add(R.drawable.ic_add, getString(R.string.new_tab)) { newTab(homeUrl(), foreground = true) }
		add(R.drawable.ic_lock, getString(R.string.new_incognito_tab)) {
			newTab(homeUrl(), foreground = true, incognito = true)
			toast(getString(R.string.incognito_on))
		}
		if (narrow) add(R.drawable.ic_forward, getString(R.string.forward)) { current?.webViewOrNull?.goForward() }
		if (t != null && !t.isInternal && t.url.startsWith("http")) {
			val fav = Store.isFavorite(t.url)
			add(if (fav) R.drawable.ic_star else R.drawable.ic_star_border, if (fav) "Remove the bookmark" else "Bookmark this page") { toggleBookmark() }
			Uri.parse(t.url).host?.let { h -> add(R.drawable.ic_search, getString(R.string.zoom), "${prefs.zoomFor(h)}%") { showZoom(h) } }
			if (!isTv) add(R.drawable.ic_share, getString(R.string.share)) { share(t) }
			val desk = t.desktop ?: desktopByDefault()
			add(R.drawable.ic_desktop, getString(R.string.desktop_site), getString(if (desk) R.string.on else R.string.off)) {
				t.desktop = !desk
				t.applySettings()
				t.webViewOrNull?.reload()
			}
		}
		if (isTv || prefs.string(Prefs.KEY_CURSOR) != "auto" || !hasTouch) {
			add(R.drawable.ic_mouse, getString(R.string.pointer), getString(if (cursorActive()) R.string.on else R.string.off)) { toggleCursor() }
		}
		box.addView(ui.divider())
		if (LiSync.signedIn) add(R.drawable.ic_cloud, "Sync", if (LiSync.onServer) LiSync.user else getString(R.string.off)) { showSync() }
		else add(R.drawable.ic_cloud, "Sign in to sync") { signInToSync() }
		add(R.drawable.ic_home, getString(R.string.home)) { go(homeUrl()) }
		add(R.drawable.ic_star, "Bookmarks") { openBookmarks() }
		add(R.drawable.ic_history, getString(R.string.history)) { openHistory() }
		add(R.drawable.ic_download, getString(R.string.downloads)) { openDownloads() }
		add(R.drawable.ic_settings, getString(R.string.settings)) { openSettings(null) }
		if (isTv) add(R.drawable.ic_exit, getString(R.string.exit)) { finish() }
		val scroll = ScrollView(this)
		scroll.addView(box)
		openPanel(scroll, dropdownParams(ui.dp(300)), rows.firstOrNull())
	}

	/**
	 * Page size for this site, 50–200 %, changed on the page at once: ◀ ▶ or the buttons; it's saved for the site
	 * (Settings › Bookmarks & page size lists them).
	 */
	private fun showZoom(host: String) {
		val box = dropdown()
		val site = Prefs.siteKey(host) ?: host
		val every = prefs.int(Prefs.KEY_PAGE_ZOOM).coerceIn(50, 200)
		val head = ui.text("", 26f, palette.text, ui.sansBold)
		head.gravity = Gravity.CENTER
		head.setPadding(ui.dp(14), ui.dp(10), ui.dp(14), ui.dp(2))
		val note = ui.text("$site · ◀ ▶ change it", 12f, palette.text3)
		note.gravity = Gravity.CENTER
		note.setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(8))
		fun show() {
			head.text = "‹  ${prefs.zoomFor(host)}%  ›"
		}
		fun step(to: Int) {
			val v = to.coerceIn(50, 200)
			prefs.setSiteZoom(host, if (v == every) null else v)
			show()
		}
		fun bigger() = step(ZOOM_STEPS.firstOrNull { it > prefs.zoomFor(host) } ?: 200)
		fun smaller() = step(ZOOM_STEPS.lastOrNull { it < prefs.zoomFor(host) } ?: 50)
		show()
		box.addView(head)
		box.addView(note)
		val rows = ArrayList<View>()
		fun add(icon: Int, label: String, action: () -> Unit) {
			val r = ui.menuRow(icon, label, null) { action() }
			// ◀ ▶ on any row change the size too.
			r.setOnKeyListener { _, code, e ->
				if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return@setOnKeyListener false
				if (e.action == KeyEvent.ACTION_DOWN) if (code == KeyEvent.KEYCODE_DPAD_RIGHT) bigger() else smaller()
				true
			}
			rows.add(r)
			box.addView(r)
		}
		add(R.drawable.ic_add, getString(R.string.zoom_bigger)) { bigger() }
		add(R.drawable.ic_close, getString(R.string.zoom_smaller)) { smaller() }
		add(R.drawable.ic_refresh, getString(R.string.zoom_reset, every)) { step(every) }
		add(R.drawable.ic_check, "Done") { closePanels() }
		openPanel(box, dropdownParams(ui.dp(320)), rows.firstOrNull())
	}

	/** OK held down: the pointer comes out where it is (or in the middle), on any web page. */
	private fun bringPointer() {
		val t = current ?: return
		if (t.isInternal) return
		if (!cursorActive()) prefs.set(Prefs.KEY_CURSOR, "on")
		hideSuggestions()
		address.clearFocus()
		val w = t.webView
		w.requestFocus()
		cursor.bringOut(w)
	}

	private fun showShield() {
		val t = current ?: return
		val box = dropdown()
		box.setPadding(ui.dp(18), ui.dp(16), ui.dp(12), ui.dp(10))
		val head = LinearLayout(this)
		head.gravity = Gravity.CENTER_VERTICAL
		val icon = ImageView(this)
		icon.setImageResource(R.drawable.ic_shield)
		icon.imageTintList = ColorStateList.valueOf(palette.accent)
		head.addView(icon, LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)))
		val title = ui.text(getString(R.string.shield), 22f, palette.text, ui.display)
		val tp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
		tp.marginStart = ui.dp(10)
		head.addView(title, tp)
		box.addView(head)
		val host = t.pageHost
		val stats = Stats.toJson()
		val line1 = when {
			t.isInternal || host == null -> getString(R.string.shield_own_page)
			!prefs.bool(Prefs.KEY_ADBLOCK) -> getString(R.string.shield_all_off)
			prefs.allowlisted(host) -> getString(R.string.shield_site_off, host.removePrefix("www."))
			else -> resources.getQuantityString(R.plurals.shield_blocked_here, t.blocked.get(), t.blocked.get())
		}
		val l1 = ui.text(line1, 15f, palette.text)
		l1.setPadding(0, ui.dp(12), 0, ui.dp(4))
		box.addView(l1)
		box.addView(ui.text(getString(R.string.shield_totals, fmt(stats.optLong("blockedToday")), fmt(stats.optLong("blocked"))), 13f, palette.text2))
		val rows = ArrayList<View>()
		val sp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ui.dp(10))
		box.addView(View(this), sp)
		if (!t.isInternal && host != null && prefs.bool(Prefs.KEY_ADBLOCK)) {
			val allowed = prefs.allowlisted(host)
			val r = ui.menuRow(R.drawable.ic_shield, getString(R.string.block_on_site, host.removePrefix("www.")), getString(if (allowed) R.string.off else R.string.on)) {
				closePanels()
				prefs.setAllowlisted(host, !allowed)
				t.webViewOrNull?.reload()
				toast(getString(if (allowed) R.string.blocking_back_on else R.string.blocking_off_here))
			}
			rows.add(r)
			box.addView(r)
		}
		val r2 = ui.menuRow(R.drawable.ic_settings, getString(R.string.adblock_settings)) {
			closePanels()
			openSettings("adblock")
		}
		rows.add(r2)
		box.addView(r2)
		openPanel(box, dropdownParams(ui.dp(340)), rows.firstOrNull())
	}

	private fun fmt(n: Long): String = String.format("%,d", n).replace(',', ' ')

	private fun showTabs() {
		val page = LinearLayout(this)
		page.orientation = LinearLayout.VERTICAL
		page.setBackgroundColor(ui.withAlpha(palette.bg, 0.97f))
		page.setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(16))
		page.isClickable = true

		val head = LinearLayout(this)
		head.gravity = Gravity.CENTER_VERTICAL
		head.addView(ui.text(getString(R.string.tabs), 30f, palette.text, ui.display))
		val count = ui.text(" ${tabs.size}", 18f, palette.accent, ui.sansBold)
		head.addView(count)
		head.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
		val newBtn = ui.primaryButton("+  " + getString(R.string.new_tab)) {
			closePanels()
			newTab(homeUrl(), foreground = true)
		}
		head.addView(newBtn)
		if (tabs.size > 1) {
			val closeAll = ui.secondaryButton(getString(R.string.close_others)) {
				closePanels()
				val keep = current
				for (x in tabs.toList()) if (x !== keep) closeTab(x)
			}
			val cp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
			cp.marginStart = ui.dp(10)
			head.addView(closeAll, cp)
		}
		page.addView(head)

		val scroll = ScrollView(this)
		val list = LinearLayout(this)
		list.orientation = LinearLayout.VERTICAL
		scroll.addView(list)
		val sp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
		sp.topMargin = ui.dp(16)
		page.addView(scroll, sp)

		val widthDp = resources.configuration.screenWidthDp / ui.scale
		val cols = max(1, ((widthDp - 40) / 250).toInt())
		var row: LinearLayout? = null
		var focusFirst: View? = null
		tabs.forEachIndexed { i, t ->
			if (i % cols == 0) {
				row = LinearLayout(this).also { r ->
					val rp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
					rp.bottomMargin = ui.dp(12)
					list.addView(r, rp)
				}
			}
			val card = tabCard(t)
			val cp = LinearLayout.LayoutParams(0, ui.dp(112), 1f)
			if (i % cols != 0) cp.marginStart = ui.dp(12)
			row?.addView(card, cp)
			if (t === current) focusFirst = card
		}
		// Fill the last row so the cards keep their width.
		val rest = (cols - tabs.size % cols) % cols
		repeat(rest) { row?.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = ui.dp(12) }) }
		openPanel(page, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT), focusFirst ?: newBtn)
	}

	private fun tabCard(t: Tab): View {
		val card = FrameLayout(this)
		val s = android.graphics.drawable.StateListDrawable()
		val selectedStroke = if (t === current) palette.accent else palette.border
		s.addState(intArrayOf(android.R.attr.state_focused), ui.rounded(palette.surface2, 16f, ui.dp(3), palette.accent))
		s.addState(intArrayOf(), ui.rounded(palette.surface, 16f, ui.dp(if (t === current) 2 else 1), selectedStroke))
		card.background = s
		card.isFocusable = true
		card.isClickable = true
		card.setOnClickListener {
			closePanels()
			switchTo(t)
		}
		val inner = LinearLayout(this)
		inner.orientation = LinearLayout.VERTICAL
		inner.setPadding(ui.dp(14), ui.dp(12), ui.dp(44), ui.dp(12))
		val top = LinearLayout(this)
		top.gravity = Gravity.CENTER_VERTICAL
		val icon = ImageView(this)
		val bmp = t.icon ?: t.pageHost?.let { Store.icon(it) }
		if (bmp != null) icon.setImageBitmap(bmp) else {
			icon.setImageResource(if (t.isInternal) R.drawable.ic_launcher else R.drawable.ic_globe)
			if (!t.isInternal) icon.imageTintList = ColorStateList.valueOf(palette.text3)
		}
		top.addView(icon, LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)))
		val host = ui.text(Internal.display(t.url)?.ifEmpty { getString(R.string.app_name) } ?: prettyUrl(t.url), 12f, palette.text3)
		host.isSingleLine = true
		host.ellipsize = TextUtils.TruncateAt.END
		val hp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
		hp.marginStart = ui.dp(8)
		top.addView(host, hp)
		inner.addView(top)
		val title = ui.text((if (t.incognito) getString(R.string.incognito) + " · " else "") + t.title.ifBlank { Internal.pageOf(t.url)?.let { getString(R.string.app_name) } ?: prettyUrl(t.url) }, 15f, palette.text, ui.sansBold)
		title.maxLines = 2
		title.ellipsize = TextUtils.TruncateAt.END
		val tp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
		tp.topMargin = ui.dp(10)
		inner.addView(title, tp)
		card.addView(inner, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
		val close = ui.iconButton(R.drawable.ic_close, getString(R.string.close_tab)) {
			closePanels()
			closeTab(t)
			if (tabs.size > 1) showTabs()
		}
		card.addView(close, FrameLayout.LayoutParams(ui.dp(40), ui.dp(40), Gravity.TOP or Gravity.END).apply {
			topMargin = ui.dp(4)
			rightMargin = ui.dp(4)
		})
		return card
	}

	// ── Remote control ───────────────────────────────────────────────────────────────────────
	private fun toggleCursor() {
		prefs.set(Prefs.KEY_CURSOR, if (cursorActive()) "off" else "on")
		toast(getString(if (cursorActive()) R.string.pointer_on else R.string.pointer_off))
	}

	private fun onBack() {
		if (customView != null) {
			customCallback?.onCustomViewHidden()
			hideFullscreen()
			return
		}
		if (closePanels()) return
		val sc = screen
		if (sc != null) {
			if ((sc as? SettingsScreen)?.onBack() == true || (sc as? BookmarksScreen)?.onBack() == true) return
			closeScreen()
			return
		}
		if (marksBar.stopMoving() || homeView?.stopMoving() == true) return
		val sg = suggestions
		if (sg != null && sg.findFocus() != null) {
			address.requestFocus()
			return
		}
		if (sg != null && address.hasFocus() && keyboardUp) {
			hideKeyboard()
			return
		}
		if (suggestions != null || address.hasFocus()) {
			hideSuggestions()
			address.clearFocus()
			hideKeyboard()
			focusContent()
			return
		}
		val t = current ?: return finish()
		if (t.onHome) {
			if (t.leaveHomeToPage()) return
		} else {
			if (t.stepBack()) return
			if (t.backToHome()) return
			if ((t.parent != null || t.openedByPage) && tabs.size > 1) {
				closeTab(t)
				return
			}
		}
		val now = SystemClock.uptimeMillis()
		if (now - lastBack < 2500) finish() else {
			lastBack = now
			toast(getString(R.string.back_again_to_leave))
		}
	}

	/** Play/pause or a jump of [action] seconds on the page's video (also a player in a frame: the page script
	 *  passes it on); in full screen a bubble shows what happened and the time. */
	private fun mediaJs(action: String) {
		val w = current?.webViewOrNull ?: return
		w.evaluateJavascript(
			"(function(a){if(window.__loltabMedia)return window.__loltabMedia(a);var v=document.querySelector('video');if(!v)return '';" +
				"if(a==='toggle'){v.paused?v.play():v.pause();}else{v.currentTime=Math.max(0,v.currentTime+Number(a));}" +
				"return (v.paused?'p':'r')+'|'+Math.floor(v.currentTime)+'|'+Math.floor(isFinite(v.duration)?v.duration:0);})('$action')",
		) { r -> if (customView != null) showSeekBubble(action, r?.trim('"').orEmpty()) }
	}

	private var seekBubble: TextView? = null
	private val hideSeekBubble = Runnable { seekBubble?.animate()?.alpha(0f)?.setDuration(300)?.start() }

	private fun clock(sec: Long): String {
		val h = sec / 3600
		val m = (sec % 3600) / 60
		val s = sec % 60
		return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
	}

	/** "⏩ +10 s · 12:34 / 45:00" over full-screen video for a moment. [state]: "p|cur|dur", "r|cur|dur" or empty. */
	private fun showSeekBubble(action: String, state: String) {
		val holder = fullscreenHolder ?: return
		val b = seekBubble?.takeIf { it.parent === holder } ?: ui.text("", 18f, Color.WHITE, ui.sansBold).also { t ->
			t.background = ui.rounded(0xCC000000.toInt(), 24f)
			t.setPadding(ui.dp(20), ui.dp(10), ui.dp(20), ui.dp(10))
			t.elevation = ui.dp(8).toFloat()
			val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
			lp.topMargin = ui.dp(28)
			holder.addView(t, lp)
			seekBubble = t
		}
		val parts = state.split('|')
		val paused = parts.firstOrNull() == "p"
		val what = when (action) {
			"toggle" -> if (parts.size >= 3) (if (paused) "\u23F8 Paused" else "\u25B6 Playing") else "\u23EF"
			else -> if (action.startsWith("-")) "\u23EA ${action.removePrefix("-")} s" else "\u23E9 $action s"
		}
		val time = if (parts.size >= 3) {
			val cur = parts[1].toLongOrNull() ?: 0L
			val dur = parts[2].toLongOrNull() ?: 0L
			if (dur > 0) "  \u00B7  ${clock(cur)} / ${clock(dur)}" else "  \u00B7  ${clock(cur)}"
		} else ""
		b.text = what + time
		b.removeCallbacks(hideSeekBubble)
		b.animate().cancel()
		b.alpha = 1f
		b.bringToFront()
		b.postDelayed(hideSeekBubble, if (paused) 4000L else 1800L)
	}

	override fun dispatchKeyEvent(event: KeyEvent): Boolean {
		val code = event.keyCode
		val up = event.action == KeyEvent.ACTION_UP
		val down = event.action == KeyEvent.ACTION_DOWN
		if (up) cursor.release(code) // (whoever gets this key now: the pointer stops)
		when (code) {
			KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_PROG_RED -> {
				if (up) if (panel != null) closePanels() else showMenu()
				return true
			}
			KeyEvent.KEYCODE_PROG_GREEN -> {
				if (up) focusAddress()
				return true
			}
			KeyEvent.KEYCODE_PROG_YELLOW -> {
				if (up) showTabs()
				return true
			}
			KeyEvent.KEYCODE_PROG_BLUE -> {
				if (up) toggleCursor()
				return true
			}
			KeyEvent.KEYCODE_BOOKMARK -> {
				if (up) toggleBookmark()
				return true
			}
			KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
				if (up) mediaJs("toggle")
				return true
			}
			KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
				if (down && event.repeatCount % 3 == 0) mediaJs("10")
				return true
			}
			KeyEvent.KEYCODE_MEDIA_REWIND -> {
				if (down && event.repeatCount % 3 == 0) mediaJs("-10")
				return true
			}
		}
		// Full-screen video: OK plays and pauses, left and right jump 10 seconds.
		if (customView != null) {
			when (code) {
				KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
					if (up) mediaJs("toggle")
					return true
				}
				KeyEvent.KEYCODE_DPAD_LEFT -> {
					if (down && event.repeatCount % 3 == 0) mediaJs("-10")      // holding: about 10 s every 0.15 s
					return true
				}
				KeyEvent.KEYCODE_DPAD_RIGHT -> {
					if (down && event.repeatCount % 3 == 0) mediaJs("10")
					return true
				}
			}
			return super.dispatchKeyEvent(event)
		}
		val s = suggestions
		if (code == KeyEvent.KEYCODE_DPAD_DOWN && down && address.hasFocus() && s != null && s.childCount > 0) {
			s.getChildAt(0).requestFocus()
			return true
		}
		if (s != null && s.findFocus() != null) return super.dispatchKeyEvent(event)
		if (panel != null || screen != null) return super.dispatchKeyEvent(event)
		// Holding OK on a web page brings the pointer out; letting go then doesn't click. (On Home, holding OK on a
		// bookmark opens its menu instead.)
		val onWeb = current?.let { !it.isInternal && it.webViewOrNull?.hasFocus() == true } == true
		if ((code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) && (onWeb || okHeld)) {
			if (down && event.isLongPress && !okHeld) {
				// the pointer is on a bookmark (or the star): that one's menu
				if (cursorActive() && cursor.holdOnBar()) {
					okHeld = panel == null
					return true
				}
				okHeld = true
				bringPointer()
				return true
			}
			if (okHeld) {
				if (up) okHeld = false
				return true
			}
		}
		if (code == KeyEvent.KEYCODE_DPAD_DOWN && down && topBar.findFocus() != null && s == null) {
			if (!marksBar.focusFirst()) focusContent()
			return true
		}
		if (down && marksBar.findFocus() != null && !marksBar.isMoving) {
			if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
				focusContent()
				return true
			}
			if (code == KeyEvent.KEYCODE_DPAD_UP) {
				focusAddress()
				return true
			}
		}
		val t = current
		val w = t?.webViewOrNull
		if (t != null && w != null && !t.isInternal && cursorActive() && w.hasFocus()) {
			if (cursor.handleKey(event, w)) return true
		}
		// Up from the top row of Home: the bookmarks bar, or the address bar.
		if (code == KeyEvent.KEYCODE_DPAD_UP && down && t?.onHome == true && homeView?.isMoving != true) {
			val f = currentFocus
			val h = homeView
			if (f != null && h != null && h.findFocus() === f && f.focusSearch(View.FOCUS_UP).let { it == null || h.findFocus() == null || !isInside(it, h) }) {
				if (!marksBar.focusFirst()) focusAddress()
				return true
			}
		}
		return super.dispatchKeyEvent(event)
	}

	// ── Full-screen video ────────────────────────────────────────────────────────────────────
	fun showFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
		if (customView != null) {
			callback.onCustomViewHidden()
			return
		}
		customView = view
		customCallback = callback
		val holder = FrameLayout(this)
		holder.setBackgroundColor(Color.BLACK)
		holder.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
		root.addView(holder, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
		fullscreenHolder = holder
		root.setPadding(0, 0, 0, 0)
		enterImmersive()
		orientationBeforeFullscreen = requestedOrientation
		if (!isTv && prefs.string(Prefs.KEY_ORIENTATION) != "portrait") requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
		window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
		view.isFocusable = true
		view.requestFocus()
		watchedSince = SystemClock.elapsedRealtime()
		main.removeCallbacks(noteWatching)
		main.postDelayed(noteWatching, WATCHED_MS)
	}

	// What you watch in full screen, for the home screen's Continue watching ([ForHome]): not from private tabs.
	private var watchedSince = 0L
	private val noteWatching: Runnable = object : Runnable {
		override fun run() {
			if (customView == null) return
			noteWatched(tell = false)
			main.postDelayed(this, 30_000)
		}
	}

	private fun noteWatched(tell: Boolean) {
		val t = current ?: return
		val w = t.webViewOrNull ?: return
		if (t.incognito || t.onHome || SystemClock.elapsedRealtime() - watchedSince < WATCHED_MS) return
		val url = t.url
		val title = t.title
		w.evaluateJavascript(ForHome.STATE) { r ->
			ForHome.watched(url, title, r)
			if (tell) ForHome.tellSoon()
		}
	}

	/** Goes on with a video from the home screen: its page (or the tab that still has it), and there to where you were. */
	private fun goOn(g: ForHome.GoOn) {
		val open = tabs.firstOrNull { it.url == g.url && !it.incognito }
		val c = current
		if (open != null) switchTo(open)
		else if (c != null && c.onHome && c.webViewOrNull?.canGoBack() != true) c.load(g.url)
		else newTab(g.url, foreground = true)
		if (g.t <= 0 || g.d <= 0) return
		val tab = current ?: return
		val until = SystemClock.elapsedRealtime() + 3 * 60_000
		val js = ForHome.seek(g.t, g.d)
		main.postDelayed(object : Runnable {
			override fun run() {
				if (isDestroyed || current !== tab || SystemClock.elapsedRealtime() > until) return
				val again = this
				val w = tab.webViewOrNull
				// (only on that page: a video on the next one is another)
				if (w == null || tab.url != g.url) main.postDelayed(again, 1_500)
				else w.evaluateJavascript(js) { r -> if (r?.contains("wait") != false) main.postDelayed(again, 1_500) }
			}
		}, 1_500)
	}

	fun hideFullscreen() {
		val holder = fullscreenHolder ?: return
		noteWatched(tell = true)
		main.removeCallbacks(noteWatching)
		root.removeView(holder)
		holder.removeAllViews()
		seekBubble = null
		fullscreenHolder = null
		customView = null
		customCallback = null
		exitImmersive()
		requestedOrientation = orientationBeforeFullscreen
		window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
		root.requestApplyInsets()
		focusContent()
	}

	@Suppress("DEPRECATION")
	private fun enterImmersive() {
		try {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
				window.decorView.windowInsetsController?.let {
					it.hide(WindowInsets.Type.systemBars())
					it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
				}
			} else {
				window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
					View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
			}
		} catch (e: Exception) {
			// full screen is nice to have
		}
	}

	@Suppress("DEPRECATION")
	private fun exitImmersive() {
		try {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
				window.decorView.windowInsetsController?.show(WindowInsets.Type.systemBars())
			} else {
				window.decorView.systemUiVisibility = 0
			}
		} catch (e: Exception) {
			// nothing to undo
		}
	}

	fun applyOrientation() {
		requestedOrientation = when (prefs.string(Prefs.KEY_ORIENTATION)) {
			"landscape" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
			"portrait" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
			else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
		}
	}

	// ── Files, downloads, other apps ─────────────────────────────────────────────────────────
	fun openFileChooser(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean {
		fileCallback?.onReceiveValue(null)
		fileCallback = callback
		return try {
			pickFiles.launch(params.createIntent())
			true
		} catch (e: ActivityNotFoundException) {
			fileCallback = null
			toast(getString(R.string.no_file_picker))
			false
		}
	}

	fun download(url: String, userAgent: String, contentDisposition: String?, mimeType: String?, contentLength: Long) {
		if (!url.startsWith("http")) {
			toast(getString(R.string.download_unsupported))
			return
		}
		val start = { startDownload(url, userAgent, contentDisposition, mimeType) }
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
			checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
		) {
			pendingDownload = start
			storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
			return
		}
		start()
	}

	private fun startDownload(url: String, userAgent: String, contentDisposition: String?, mimeType: String?) {
		try {
			val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
			val r = DownloadManager.Request(Uri.parse(url))
			if (mimeType != null) r.setMimeType(mimeType)
			CookieManager.getInstance().getCookie(url)?.let { r.addRequestHeader("Cookie", it) }
			r.addRequestHeader("User-Agent", userAgent)
			r.setTitle(name)
			r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
			r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
			(getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(r)
			toast(getString(R.string.downloading, name))
		} catch (e: Exception) {
			toast(getString(R.string.download_failed, e.message ?: ""))
		}
	}

	private fun openDownloads() {
		try {
			startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
		} catch (e: Exception) {
			toast(getString(R.string.no_downloads_app))
		}
	}

	private fun share(t: Tab) {
		try {
			val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t.url).putExtra(Intent.EXTRA_SUBJECT, t.title)
			startActivity(Intent.createChooser(i, getString(R.string.share)))
		} catch (e: Exception) {
			toast(getString(R.string.no_app_for_link))
		}
	}

	/** intent:, market:, mailto:… links: the app that handles them, or the page's fallback. */
	fun openExternal(url: String, tab: Tab) {
		if (url.startsWith("intent:")) {
			// "Open in the app" links: the site's own web page when it gives one (you stay in Loltab); else the app
			// if it is on this device - never a trip to the Play Store to install it.
			val intent = try {
				Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
			} catch (e: Exception) {
				null
			}
			val fallback = intent?.getStringExtra("browser_fallback_url")
			if (fallback != null && (fallback.startsWith("https://") || fallback.startsWith("http://"))) {
				tab.load(fallback)
				return
			}
			val data = intent?.dataString
			if (intent?.`package` == null && data != null && (data.startsWith("https://") || data.startsWith("http://"))) {
				tab.load(data)
				return
			}
			if (Tab.openExternalIntent(this, url)) return
			toast("That link only opens in an app \u2013 you stay on the site")
			return
		}
		if (Tab.openExternalIntent(this, url)) return
		toast(getString(R.string.no_app_for_link))
	}

	private fun handleIntent(intent: Intent?): Boolean {
		intent ?: return false
		ForHome.goOn(intent.data)?.let {
			goOn(it)
			return true
		}
		val url: String? = when (intent.action) {
			Intent.ACTION_VIEW -> intent.dataString?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
			Intent.ACTION_WEB_SEARCH, Intent.ACTION_SEARCH -> intent.getStringExtra(SearchManager.QUERY)?.let { toUrl(it) }
			Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { text ->
				Regex("https?://\\S+").find(text)?.value ?: toUrl(text)
			}
			else -> null
		}
		if (url == null) return false
		// Reuse a fresh Home tab instead of piling up empty ones.
		val c = current
		if (c != null && c.onHome && c.webViewOrNull?.canGoBack() != true) c.load(url) else newTab(url, foreground = true)
		return true
	}

	// ── Settings and data ────────────────────────────────────────────────────────────────────
	private fun onPrefChanged(key: String) {
		when (key) {
			Prefs.KEY_THEME, Prefs.KEY_UI_SCALE -> restyle()
			Prefs.KEY_CLOCK, Prefs.KEY_SEARCH -> homeView?.refresh()
			Prefs.KEY_TEXT_ZOOM, Prefs.KEY_THIRD_PARTY_COOKIES -> tabs.forEach { it.applySettings() }
			Prefs.KEY_PAGE_ZOOM, Prefs.KEY_SITE_ZOOM -> tabs.forEach { it.sizeChanged() }
			Prefs.KEY_DESKTOP -> {
				tabs.forEach { it.applySettings() }
				current?.let { if (!it.isInternal) it.webViewOrNull?.reload() }
			}
			Prefs.KEY_LISTS -> Blocker.rebuild(downloadMissing = true)
			Prefs.KEY_ORIENTATION -> applyOrientation()
			Prefs.KEY_CURSOR -> {
				if (!cursorActive()) cursor.alpha = 0f else cursor.poke()
			}
			Prefs.KEY_CURSOR_SPEED -> cursor.speed = prefs.int(Prefs.KEY_CURSOR_SPEED).coerceIn(40, 250) / 100f
			Prefs.KEY_ADBLOCK -> updateShield()
			Prefs.KEY_ALLOW -> {
				updateShield()
				tabs.forEach { it.consentChanged() }
			}
			Prefs.KEY_COOKIES -> tabs.forEach { it.consentChanged() }
			Prefs.KEY_MARKS_BAR -> refreshChrome()
			Prefs.KEY_SHINE, Prefs.KEY_SHINE_STYLE, Prefs.KEY_SHINE_SPEED -> applyShine()
		}
	}

	/** How the chosen tile on Home moves. */
	private fun applyShine() = Shine.set(
		this,
		prefs.bool(Prefs.KEY_SHINE),
		prefs.int(Prefs.KEY_SHINE_STYLE).coerceIn(0, Shine.STYLES.lastIndex),
		prefs.int(Prefs.KEY_SHINE_SPEED).coerceIn(0, Shine.SPEEDS.lastIndex),
	)

	fun clearData(what: String) {
		val all = what == "all"
		if (all || what == "cache") (current?.webViewOrNull ?: tabs.firstNotNullOfOrNull { it.webViewOrNull })?.clearCache(true)
		if (all || what == "cookies") {
			CookieManager.getInstance().removeAllCookies(null)
			CookieManager.getInstance().flush()
			WebStorage.getInstance().deleteAllData()
		}
		if (all || what == "history") {
			Store.clearHistory()
			tabs.forEach { it.webViewOrNull?.clearHistory() }
		}
		if (all) Store.clearIcons()
		toast(getString(R.string.cleared))
	}

	/** Everything Loltab's own pages show (Home, Settings). */
	fun stateJson(): JSONObject {
		val engines = JSONArray()
		for ((id, v) in searchEngines) engines.put(JSONObject().put("id", id).put("name", v.first))
		val themes = JSONArray()
		for (p in Palette.ALL) themes.put(JSONObject().put("id", p.id).put("name", p.name))
		return JSONObject()
			.put("version", BuildConfig.VERSION_NAME)
			.put("prefs", prefs.toJson())
			.put("stats", Stats.toJson())
			.put("lists", FilterLists.status(this, prefs))
			.put("blocker", Blocker.info())
			.put("update", updateInfo ?: JSONObject.NULL)
			.put("tv", isTv)
			.put("touch", hasTouch)
			.put("engines", engines)
			.put("themes", themes)
			.put("tabs", tabs.size)
	}

	/** Update download progress, to Home's banner and Settings. */
	private fun onDownloadProgress(percent: Int, installing: Boolean) {
		runOnUiThread {
			homeView?.onDownload(percent, installing)
			(screen as? SettingsScreen)?.onDownload(percent, installing)
		}
	}

	// ── Updates: from Li'Server (it builds and publishes Loltab), GitHub as its backup ────────
	/** Where updates come from, for Settings: {own, host, fromLolflix}. */
	fun updateServerStatus(): JSONObject = UpdateServer.status(this, prefs.string(Prefs.KEY_UPDATE_SERVER))

	fun checkForUpdate(force: Boolean): JSONObject {
		val currentVersion = BuildConfig.VERSION_NAME
		UpdateServer.refresh(this, prefs.string(Prefs.KEY_UPDATE_SERVER))
		val r = Net.latestRelease(UPDATE_REPO)
		val apk = r?.assets?.firstOrNull { it.name.endsWith(".apk") && it.name.startsWith("loltab") }
		val out = JSONObject().put("current", currentVersion)
		if (r == null || apk == null) out.put("newer", false) else {
			out.put("latest", r.version).put("newer", Net.isNewer(r.tag, currentVersion)).put("notes", r.notes).put("size", apk.size).put("from", r.from)
		}
		prefs.set(Prefs.KEY_LAST_UPDATE_CHECK, System.currentTimeMillis())
		updateInfo = out
		if (out.optBoolean("newer")) runOnUiThread { homeView?.showUpdate(out) }
		return out
	}

	fun installUpdate() {
		if (!Installer.canInstall(this)) throw IllegalStateException("permission")
		UpdateServer.refresh(this, prefs.string(Prefs.KEY_UPDATE_SERVER))
		val r = Net.latestRelease(UPDATE_REPO) ?: throw IllegalStateException(getString(R.string.no_release))
		val apk = r.assets.firstOrNull { it.name.endsWith(".apk") && it.name.startsWith("loltab") }
			?: throw IllegalStateException(getString(R.string.no_release))
		val file: File = Installer.download(this, "loltab", apk.url, apk.size) { percent, _, _ ->
			onDownloadProgress(percent, false)
		}
		onDownloadProgress(100, true)
		Installer.install(this, file, ownPackage = true)
	}

	fun openInstallPermission() {
		try {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
				startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
			} else {
				startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
			}
		} catch (e: ActivityNotFoundException) {
			toast(getString(R.string.no_settings_page))
		}
	}

	fun openDefaultBrowserSettings() {
		try {
			startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
		} catch (e: Exception) {
			try {
				startActivity(Intent(Settings.ACTION_SETTINGS))
			} catch (e2: Exception) {
				toast(getString(R.string.no_settings_page))
			}
		}
	}

	// ── Saved tabs ───────────────────────────────────────────────────────────────────────────
	private fun saveSession() {
		val list = JSONArray()
		var active = 0
		for (t in tabs) {
			if (t.url.isEmpty() || t.incognito) continue
			if (t === current) active = list.length()
			// A page that didn't load: its own address, so the next start tries it again (not "Can't open this page").
			val failed = if (Internal.pageOf(t.url) in Internal.PAGES) Uri.parse(t.url).getQueryParameter("u") else null
			list.put(JSONObject().put("url", failed ?: t.url).put("title", if (failed == null) t.title else ""))
		}
		prefs.set(Prefs.KEY_SESSION, JSONObject().put("tabs", list).put("active", active))
	}

	private fun restoreSession(): Boolean {
		if (!prefs.bool(Prefs.KEY_RESTORE_TABS)) return false
		val s = prefs.obj(Prefs.KEY_SESSION)
		val list = s.optJSONArray("tabs") ?: return false
		for (i in 0 until list.length()) {
			val o = list.optJSONObject(i) ?: continue
			var url = o.optString("url")
			if (Internal.pageOf(url) in Internal.PAGES) url = Uri.parse(url).getQueryParameter("u").orEmpty()
			if (url.isEmpty()) continue
			val t = Tab(this, ++nextTabId)
			t.loadLater(url, o.optString("title"))
			tabs.add(t)
		}
		if (tabs.isEmpty()) return false
		switchTo(tabs[s.optInt("active").coerceIn(0, tabs.size - 1)])
		return true
	}

	// ── Loltab's own screens: Settings, History ──────────────────────────────────────────────
	private fun showScreen(v: View) {
		closePanels()
		hideSuggestions()
		screen?.let { root.removeView(it) }
		root.addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
		screen = v
	}

	/** Settings and bookmarks came from Li'Server: Home and an open Settings screen show them. */
	private fun onSettingsLoaded(message: String) {
		marksChanged()
		if (screen is SettingsScreen) openSettings("liserver")
		// not over another app when a sync asked by Lolflix or LolTube loaded them in the background
		if (hasWindowFocus()) toast(message)
	}

	fun openSettings(section: String?) {
		val s = SettingsScreen(this, ui, section)
		showScreen(s)
		s.post { s.focusFirst() }
	}

	fun openHistory() {
		val h = HistoryScreen(this, ui)
		showScreen(h)
		h.post { h.focusFirst() }
	}

	/** All your bookmarks in their folders; [move]: that one is being moved. */
	fun openBookmarks(folder: String = "", move: String? = null) {
		val b = BookmarksScreen(this, ui, folder, move)
		showScreen(b)
		b.post { b.focusFirst() }
	}

	fun closeScreen() {
		val v = screen ?: return
		root.removeView(v)
		screen = null
		if (current?.onHome == true) homeView?.refresh()
		refreshChrome()
		focusContent()
	}

	private fun isInside(v: View, parent: View): Boolean {
		var x: Any? = v
		while (x is View) {
			if (x === parent) return true
			x = x.parent
		}
		return false
	}

	// ── Bookmarks ────────────────────────────────────────────────────────────────────────────
	/** The star in the address bar (and the bookmark key): this page in or out of your bookmarks, at once. */
	fun toggleBookmark() {
		val t = current
		if (t == null || t.isInternal || !t.url.startsWith("http")) {
			toast("Open a website to bookmark it")
			return
		}
		val mark = Store.markOf(t.url)
		if (mark != null) {
			Store.removeMark(mark.id)
			toast("Bookmark removed")
		} else {
			toast("Bookmarked: ${Store.addFavorite(t.title, t.url).name} · hold the star to change it")
		}
		marksChanged()
	}

	private fun editThisBookmark() {
		val t = current
		if (t == null || t.isInternal || !t.url.startsWith("http")) return
		val mark = Store.addFavorite(t.title, t.url)
		marksChanged()
		markMenu(mark) { openBookmarks(mark.folder, mark.id) }
	}

	/** The bookmarks changed: everything that shows them, with the selection where it was. */
	fun marksChanged() {
		homeView?.let { if (it.visibility == View.VISIBLE) it.refresh() }
		marksBar.refresh()
		(screen as? BookmarksScreen)?.refresh()
		refreshChrome()
	}

	private val showNewIcons = Runnable {
		// not under your fingers
		if (panel == null && !marksBar.isMoving && homeView?.isMoving != true) {
			marksBar.refresh()
			if (current?.onHome == true && screen == null) homeView?.refresh()
		}
	}
	private val newIcon: () -> Unit = {
		main.removeCallbacks(showNewIcons)
		main.postDelayed(showNewIcons, 1200)
	}

	/** Opens a bookmark in this tab; a folder drops down. */
	fun openMark(m: Mark) {
		if (m.isFolder) {
			showFolder(m.id, ui.dp(10))
			return
		}
		if (screen != null) closeScreen()
		go(m.url)
		main.post { if (panel == null && screen == null) focusContent() }
	}

	/** What's in a folder, dropped down from the bookmarks bar at [x] (in the bar itself, "", the ones from place [skip] on). */
	fun showFolder(folder: String, x: Int, skip: Int = 0) {
		val here = Store.mark(folder)
		val marks = Store.marks(folder).drop(skip)
		val box = dropdown()
		val rows = ArrayList<View>()
		fun row(icon: View, label: String, value: String?, action: () -> Unit): View {
			val r = LinearLayout(this)
			r.gravity = Gravity.CENTER_VERTICAL
			r.background = ui.focusBg(Color.TRANSPARENT, 12f)
			r.setPadding(ui.dp(12), ui.dp(9), ui.dp(14), ui.dp(9))
			r.isFocusable = true
			r.isClickable = true
			r.addView(icon, LinearLayout.LayoutParams(ui.dp(20), ui.dp(20)))
			val t = ui.text(label, 14.5f, palette.text)
			t.isSingleLine = true
			t.ellipsize = TextUtils.TruncateAt.END
			r.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(12) })
			if (value != null) r.addView(ui.text(value, 13f, palette.text3))
			r.setOnClickListener {
				closePanels()
				action()
			}
			rows.add(r)
			box.addView(r)
			return r
		}
		if (here != null) {
			val head = ui.text(here.title, 13f, palette.accent, ui.sansBold)
			head.isSingleLine = true
			head.ellipsize = TextUtils.TruncateAt.END
			head.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(6))
			box.addView(head)
		}
		for (m in marks.take(MAX_DROPPED)) {
			row(MarkIcon.of(this, ui, m), m.name, if (m.isFolder) "›" else null) { if (m.isFolder) showFolder(m.id, x) else openMark(m) }.setOnLongClickListener {
				closePanels()
				markMenu(m) { openBookmarks(m.folder, m.id) }
				true
			}
		}
		if (marks.isEmpty()) box.addView(ui.text("Nothing in this folder yet", 13f, palette.text3).apply { setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(10)) })
		box.addView(ui.divider())
		val edit = ImageView(this)
		edit.setImageResource(R.drawable.ic_edit)
		edit.imageTintList = ColorStateList.valueOf(palette.text2)
		row(edit, if (marks.size > MAX_DROPPED) "All ${marks.size}: open, move, rename" else "Move, rename, add", null) { openBookmarks(folder) }
		val scroll = ScrollView(this)
		scroll.addView(box)
		val wide = ui.dp(320)
		val lp = FrameLayout.LayoutParams(wide, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
		lp.topMargin = (if (marksBar.isShown) marksBar.bottom else topBar.bottom) + root.paddingTop - ui.dp(3)
		lp.leftMargin = root.paddingLeft + min(x, root.width - root.paddingLeft - root.paddingRight - wide - ui.dp(8)).coerceAtLeast(ui.dp(8))
		lp.bottomMargin = ui.dp(8)
		openPanel(scroll, lp, rows.firstOrNull())
	}

	/** Holding OK on a bookmark or a folder, wherever it shows; [move] lets the arrows move it there. [tile]: its tile on Home. */
	fun markMenu(m: Mark, tile: View? = null, move: () -> Unit) {
		val items = ArrayList<Pair<String, () -> Unit>>()
		if (m.isFolder) items.add("Open" to { if (screen is BookmarksScreen) openBookmarks(m.id) else openMark(m) })
		else {
			items.add("Open" to { openMark(m) })
			items.add("Open in a new tab" to {
				if (screen != null) closeScreen()
				newTab(m.url, foreground = true)
				Unit
			})
		}
		items.add("Rename" to {
			askText(if (m.isFolder) "Rename the folder" else "Rename the bookmark", if (m.isFolder) "Name" else "No name: only its icon on the bar", m.title) { typed ->
				if (Store.renameMark(m.id, typed)) marksChanged()
			}
		})
		if (!m.isFolder) items.add("Change the address" to {
			askText("Change the address", "Address, like svtplay.se", m.url) { typed ->
				val u = webAddress(typed)
				if (u == null) toast("That isn't a web address") else if (Store.setMarkUrl(m.id, u)) marksChanged()
			}
		})
		if (root.isInTouchMode) {
			// no arrows on a touch screen: a place at a time, and the menu stays
			for ((label, by) in listOf("Move forward a place" to -1, "Move back a place" to 1)) items.add(label to {
				if (Store.moveMark(m.id, by)) marksChanged()
				markMenu(m, tile, move)
			})
		} else items.add("Move" to move)
		items.add("Put in a folder" to {
			chooseFolder(m) { to ->
				if (Store.putMark(m.id, to)) {
					toast("“${m.name}” is in ${Store.mark(to)?.title?.let { "“$it”" } ?: "the bookmarks bar"} now")
					marksChanged()
				}
			}
		})
		items.add("Remove" to {
			val remove = {
				Store.removeMark(m.id)
				toast(if (m.isFolder) "Folder removed" else "Bookmark removed")
				marksChanged()
			}
			val n = if (m.isFolder) Store.markCount(m.id) else 0
			if (n > 0) confirm("Remove “${m.title}”?", if (n == 1) "The bookmark in it goes too." else "The $n bookmarks in it go too.", "Remove") { remove() } else remove()
		})
		if (tile != null) items.add("Animation…" to { animationMenu(tile) })
		choices(m.name, items)
	}

	/** A panel with a QR code and what to do with it. onGone is told when it closes, however that happens. */
	private inner class QrPanel(title: String, first: String, then: List<String>, note: String, buttons: List<Pair<String, () -> Unit>>, onGone: () -> Unit) {
		private val picture = ImageView(this@MainActivity)
		private val address: TextView

		/** Something to compare, large (the code of a sign-in). */
		val big: TextView

		@Volatile
		var gone = false
			private set

		init {
			val box = dropdown()
			box.setPadding(ui.dp(26), ui.dp(22), ui.dp(26), ui.dp(20))
			box.addView(ui.text(title, 23f, palette.text, ui.display))
			val both = LinearLayout(this@MainActivity)
			both.gravity = Gravity.CENTER_VERTICAL
			val frame = FrameLayout(this@MainActivity)
			frame.background = ui.rounded(Color.WHITE, 14f)
			frame.setPadding(ui.dp(8), ui.dp(8), ui.dp(8), ui.dp(8))
			frame.addView(picture, FrameLayout.LayoutParams(ui.dp(QR_SIZE), ui.dp(QR_SIZE)))
			both.addView(frame)
			val steps = LinearLayout(this@MainActivity)
			steps.orientation = LinearLayout.VERTICAL
			fun line(text: String, size: Float, color: Int, bold: Boolean = false): TextView {
				val t = ui.text(text, size, color, if (bold) ui.sansBold else ui.sans)
				t.setLineSpacing(0f, 1.2f)
				steps.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) })
				return t
			}
			line("1.  $first", 15f, palette.text)
			address = line("…", 18f, palette.accent, true)
			var code: TextView? = null
			then.forEachIndexed { i, t ->
				line("${i + 2}.  $t", 15f, palette.text)
				if (i == 0) code = line("", 24f, palette.accent, true).also { it.visibility = View.GONE }
			}
			big = code ?: address
			line(note, 12.5f, palette.text3)
			both.addView(steps, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(24) })
			box.addView(both, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(14) })
			box.addView(object : View(this@MainActivity) {
				override fun onDetachedFromWindow() {
					super.onDetachedFromWindow()
					gone = true
					onGone()
				}
			}, LinearLayout.LayoutParams(1, 1))
			val row = LinearLayout(this@MainActivity)
			for ((label, action) in buttons) row.addView(ui.secondaryButton(label) {
				closePanels()
				action()
			}, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(10) })
			val cancel = ui.secondaryButton("Close") { closePanels() }
			row.addView(cancel)
			box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
				gravity = Gravity.END
				topMargin = ui.dp(6)
			})
			val scroll = ScrollView(this@MainActivity)
			scroll.addView(box)
			openPanel(scroll, centered(min(ui.dp(740), root.width - ui.dp(24))), cancel)
		}

		/** The page to open (null: [why] not). */
		fun show(link: String?, why: String = "") {
			if (gone) return
			if (link == null) address.text = why else {
				address.text = link.substringAfter("://").substringBefore("?c=")
				picture.setImageBitmap(qrCode(link, ui.dp(QR_SIZE)))
			}
		}
	}

	// ── Sign in to sync ──────────────────────────────────────────────────────────────────────
	/**
	 * The three dots › Sign in to sync: a QR code; you say yes on your phone, and this TV is signed in to your Li'Server with
	 * nothing typed here. [done] once it is and you chose which settings count.
	 */
	fun signInToSync(done: () -> Unit = {}) {
		background({
			LiSync.refreshServer()
			LiSync.base()
		}, null) { base ->
			if (base == null) {
				askText("Your Li’Server’s address", "https://your-server:5000", LiSync.address) { typed ->
					if (typed.isBlank()) return@askText
					if (UpdateServer.httpsBase(typed) == null) toast("Use an https address, like https://example.com:5000") else {
						LiSync.setAddress(typed)
						signInToSync(done)
					}
				}
				return@background
			}
			val p = QrPanel(
				"Sign in to sync",
				"Scan the code with your phone, or open this address on any phone or computer:",
				listOf("Say yes there. It has to show the same code as here:"),
				"Your settings and bookmarks are then the same on all your TVs, and your bookmarks from Chrome (with “Continue with Google”) and Edge come here too.",
				listOf("Type my password instead" to { signInWithPassword(done) }),
			) {}
			Thread { waitForPhone(p, done) }.start()
		}
	}

	/** Shows a code, asks every few seconds, and shows a new one when it is too old. (Off the main thread.) */
	private fun waitForPhone(p: QrPanel, done: () -> Unit) {
		fun onScreen(what: () -> Unit) = runOnUiThread { if (!p.gone && !isDestroyed) what() }
		repeat(6) {
			val pair = try {
				LiSync.pairStart()
			} catch (e: Exception) {
				onScreen { p.show(null, e.message ?: "Li’Server couldn’t be reached") }
				return
			}
			onScreen {
				p.show(pair.link)
				p.big.text = pair.code
				p.big.visibility = View.VISIBLE
			}
			while (true) {
				Thread.sleep(2_500)
				if (p.gone) return
				val state = try {
					LiSync.pairWait(pair)
				} catch (e: Exception) {
					"waiting" // the network was away for a moment
				}
				when (state) {
					"ok" -> {
						runOnUiThread {
							if (isDestroyed) return@runOnUiThread
							if (!p.gone) closePanels()
							toast("Signed in as ${LiSync.user}")
							chooseCopy(done)
						}
						return
					}
					"no" -> {
						onScreen {
							closePanels()
							toast("You said no on the phone")
						}
						return
					}
					"gone" -> break
				}
			}
		}
		onScreen { closePanels() }
	}

	/** User name and password typed here, for those who'd rather. */
	private fun signInWithPassword(done: () -> Unit) {
		val host = LiSync.base()?.removePrefix("https://") ?: return signInToSync(done)
		askText("Li’Server user name", "Your user on $host", LiSync.user) { name ->
			val who = name.trim()
			if (who.isEmpty()) return@askText
			askText("Password for $who", "Password (only sent to your Li’Server)", "", password = true) { pass ->
				if (pass.isEmpty()) return@askText
				toast("Signing in…")
				background({ LiSync.signIn(who, pass) }, { e -> toast(e.message ?: "Couldn’t sign in") }) { user ->
					toast("Signed in as $user")
					chooseCopy(done)
				}
			}
		}
	}

	/** Signed in: from now on the settings are kept there. When there are some already (from another TV), you choose which count. */
	fun chooseCopy(done: () -> Unit) {
		fun after() {
			done()
			background({ LiSync.syncBrowsers(now = true) }, { e -> Reports.log("bookmarks of the browsers: ${e.message}") }) {
				if (LiSync.googlePacking) googleIsPacking()
				else if (LiSync.onServer && Store.browserNames().isEmpty() && panel == null) computerBookmarks()
			}
		}
		background({ LiSync.fetch() }, { e -> toast(e.message ?: "Li’Server couldn’t be reached") }) { remote ->
			if (remote.settings == null) {
				background({
					LiSync.keepOnServer()
					LiSync.upload()
				}, null) { after() }
				return@background
			}
			val from = listOf(remote.device, LiSync.formatTime(remote.saved * 1000)).filter { it.isNotBlank() }.joinToString(", ")
			choices("There are settings and bookmarks of yours already ($from)", listOf(
				"Use those here" to {
					background({
						LiSync.keepOnServer()
						LiSync.apply(remote)
					}, null) { after() }
				},
				"Keep this TV’s, for all my TVs" to {
					background({
						LiSync.keepOnServer()
						LiSync.upload()
					}, null) { after() }
				},
				"Not now" to { done() },
			))
		}
	}

	/** The three dots › Sync, when signed in. */
	private fun showSync() {
		val from = Store.browserNames()
		val google = LiSync.google
		val marks = when {
			google?.state == "packing" && "Google" !in from -> "\nGoogle is packing your bookmarks"
			google?.state == "problem" && google.code == "sign_in" -> "\nGoogle wants you to sign in again"
			from.isEmpty() -> ""
			else -> "\nBookmarks from ${from.joinToString(" and ")}"
		}
		choices("Signed in as ${LiSync.user}$marks", listOf(
			(if (LiSync.onServer) "Sync now" else "Turn sync on") to {
				if (!LiSync.onServer) chooseCopy {} else background({
					val what = LiSync.smartSync()
					LiSync.syncBrowsers(now = true)
					what
				}, { e -> toast(e.message ?: "Li’Server couldn’t be reached") }) { what -> if (!what.startsWith("Loaded")) toast(if (what == "Saved") "Synced" else what) }
			},
			"My bookmarks from Chrome and Edge" to { computerBookmarks() },
			"All sync settings" to { openSettings("liserver") },
			"Sign out" to {
				confirm("Sign out?", "Your settings and bookmarks stay on this TV; they are no longer synced.", "Sign out") {
					background({ LiSync.signOut() }, null) { toast("Signed out") }
				}
			},
		))
	}

	/** Allowed on the phone: Google gets them ready, and they come by themselves. */
	private fun googleIsPacking() {
		toast("Google is packing your bookmarks. They come here by themselves, usually in some minutes.")
		lookAgain(lookAtBrowsers, LiSync.lookAgainIn())
	}

	/**
	 * Your bookmarks from Chrome and Edge: a page on your Li'Server where you sign in with Google on your phone, or (Edge, or
	 * without Google) get an add-on for the browser on your computer. While this shows it looks for them, and closes when
	 * they come or when Google starts packing them.
	 */
	fun computerBookmarks() {
		if (!LiSync.onServer) return if (LiSync.signedIn) chooseCopy {} else signInToSync()
		val names = Store.browserNames()
		val google = LiSync.google
		val packing = LiSync.googlePacking
		val now = if (names.isEmpty()) "" else "Now from: ${names.joinToString(", ")}."
		val p = if (google != null && (packing || google.state == "ok")) QrPanel(
			"Your bookmarks from Chrome and Edge",
			"How it is with them shows on this page, on your phone or computer:",
			listOf("Chrome: " + if (packing) "Google is packing them now. They come here by themselves." else "Google hands them out once a day, and changes come here by themselves.",
				"Edge: open the page in Edge on your computer. It gives that browser a small add-on."),
			now,
			listOf("From a file instead" to { importBookmarks() }),
		) {} else if (google != null) QrPanel(
			"Your bookmarks from Chrome",
			"On your phone, press “Continue with Google”. If you don’t see it, scan the code or open this address:",
			listOf("Allow your Chrome bookmarks. When Google asks for how long, choose 180 days.", "They show up here by themselves after some minutes. You don’t have to wait here."),
			listOf(now, "Bookmarks in Edge: open the page in Edge on your computer.").filter { it.isNotEmpty() }.joinToString(" "),
			listOf("From a file instead" to { importBookmarks() }),
		) {} else QrPanel(
			"Bookmarks from your computer",
			"Open this address in Edge or Chrome on your computer:",
			listOf("It gives that browser a small add-on. Follow the steps there.", "Your bookmarks show up here, and later changes follow by themselves."),
			now.ifEmpty { "Bookmarks that Edge or Chrome keeps in your Microsoft or Google account are in there too." },
			listOf("From a file instead" to { importBookmarks() }),
		) {}
		p.show(LiSync.base()?.plus("/bookmarks"), "Your Li’Server isn’t known")
		Thread {
			while (!p.gone) {
				Thread.sleep(4_000)
				if (p.gone) return@Thread
				val new = try {
					LiSync.syncBrowsers(now = true)
				} catch (e: Exception) {
					if (e.message?.contains("update first") == true) runOnUiThread { p.show(null, e.message.orEmpty()) }
					emptyList()
				}
				if (new.isNotEmpty()) runOnUiThread { if (!p.gone) closePanels() }
				else if (!packing && LiSync.googlePacking) runOnUiThread {
					if (!p.gone) {
						closePanels()
						googleIsPacking()
					}
				}
			}
		}.start()
	}

	/**
	 * Your bookmarks from a file, without Li'Server: the TV shows a QR code to a page of its own on the home network
	 * ([PhonePage]); the file chosen there comes here. The page is open as long as this shows.
	 */
	fun importBookmarks() {
		var phone: PhonePage? = null
		val p = QrPanel(
			"Bookmarks from a file",
			"Scan the code with your phone, or type this address in the browser on your computer:",
			listOf("Choose your bookmarks file on that page. It also shows how to get the file from Edge, from Chrome and from your Google account.", "Your bookmarks show up here."),
			"The phone or computer has to be on the same home network as this TV. The page closes when you leave this.",
			emptyList(),
		) { phone?.stop() }
		background({
			val page = PhonePage(cacheDir, assets.open("pages/import.html").bufferedReader().use { it.readText() }) { file ->
				val found = try {
					BookmarkFile.read(file)
				} catch (e: Exception) {
					null
				}
				if (found == null) "There are no bookmarks in that file. It has to be the HTML file that the browser exports, or the ZIP file from Google."
				else {
					runOnUiThread {
						if (!p.gone) {
							closePanels()
							bookmarksArrived(found)
						}
					}
					""
				}
			}
			page to page.start()
		}, null) { (page, link) ->
			phone = page
			if (p.gone) page.stop() else p.show(link, "This TV is not on a home network")
		}
	}

	private fun bookmarksArrived(found: BookmarkFile.Found) {
		fun take(instead: Boolean) {
			val n = Store.takeMarks(found, instead)
			toast(if (n == 0) "You had them all already" else if (n == 1) "1 bookmark came in" else "$n bookmarks came in")
			marksChanged()
		}
		val mine = Store.markCount()
		if (mine == 0) return take(false)
		choices(if (found.count == 1) "1 bookmark has arrived" else "${found.count} bookmarks have arrived", listOf(
			"Add them to mine" to { take(false) },
			(if (mine == 1) "Put them in place of the one I have" else "Put them in place of my $mine") to { take(true) },
			"Forget them" to {},
		))
	}

	/** A black-on-white QR code of [text], [size] pixels wide. */
	private fun qrCode(text: String, size: Int): Bitmap {
		val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 0))
		val pixels = IntArray(size * size) { i -> if (m.get(i % size, i / size)) Color.BLACK else Color.WHITE }
		return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
	}

	/** The bookmarks bar, one of the folders, or a new one. */
	private fun chooseFolder(m: Mark, onChosen: (String) -> Unit) {
		val items = ArrayList<Pair<String, () -> Unit>>()
		if (m.folder.isNotEmpty()) items.add("The bookmarks bar" to { onChosen("") })
		for ((f, depth) in Store.folders()) {
			// not where it is, and a folder not into itself
			if (f.id == m.folder || Store.folderPath(f.id).any { it.id == m.id }) continue
			items.add("\u2003".repeat(depth) + f.title to { onChosen(f.id) })
		}
		items.add("New folder…" to {
			askText("New folder", "Its name", "") { name -> if (name.isNotBlank()) onChosen(Store.addFolder(name).id) }
		})
		choices("Put “${m.name}” in", items)
	}

	/** "svtplay.se" → "https://svtplay.se", or null when it can't be an address. */
	private fun webAddress(typed: String): String? {
		var u = typed.trim()
		if (u.isEmpty()) return null
		if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
		return u.takeIf { !Uri.parse(it).host.isNullOrEmpty() && ' ' !in it }
	}

	/** Hold OK on a recently visited site (Home): open it, bookmark it or take it off the list. */
	fun recentMenu(name: String, title: String, url: String, tile: View) {
		fun after() {
			homeView?.refresh()
			main.post { focusContent() }
		}
		choices(title.ifBlank { name }, listOf(
			"Open" to { go(url) },
			"Open in a new tab" to {
				newTab(url, foreground = true)
				Unit
			},
			"Add to bookmarks" to {
				val label = name.substringBefore('.').replaceFirstChar { it.uppercase() }
				Store.addFavorite(label, url)
				toast("Bookmarked: $label")
				marksChanged()
				main.post { focusContent() }
			},
			"Take it off the list" to {
				val host = Uri.parse(url).host?.lowercase()?.removePrefix("www.")?.removePrefix("m.").orEmpty()
				Store.removeHistoryWhere { Uri.parse(it).host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") == host }
				after()
			},
			"Animation…" to { animationMenu(tile) },
		))
	}

	/** How the chosen tile on Home moves: each choice plays on [tile] at once, and the list stays until Back. */
	fun animationMenu(tile: View) {
		val box = dropdown()
		box.setPadding(ui.dp(8), ui.dp(12), ui.dp(8), ui.dp(8))
		val head = ui.text("Animation", 18f, palette.text, ui.sansBold)
		head.setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(2))
		box.addView(head)
		val hint = ui.text("OK plays it on the tile · Back when it’s right", 12f, palette.text3)
		hint.setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(6))
		box.addView(hint)
		val marks = ArrayList<Pair<View, () -> Boolean>>()
		fun mark() {
			for ((v, on) in marks) v.visibility = if (on()) View.VISIBLE else View.INVISIBLE
		}
		fun play() {
			homeView?.tileNow(tile)?.let { Shine.show(it, palette.accent) }
		}
		fun row(name: String, about: String, end: View, click: () -> Unit): View {
			val r = LinearLayout(this)
			r.gravity = Gravity.CENTER_VERTICAL
			r.background = ui.focusBg(Color.TRANSPARENT, 12f)
			r.setPadding(ui.dp(14), ui.dp(6), ui.dp(12), ui.dp(6))
			r.isFocusable = true
			r.isClickable = true
			r.setOnClickListener { click() }
			val texts = LinearLayout(this)
			texts.orientation = LinearLayout.VERTICAL
			texts.addView(ui.text(name, 15f, palette.text, ui.sansBold))
			texts.addView(ui.text(about, 12f, palette.text2).apply {
				isSingleLine = true
				ellipsize = TextUtils.TruncateAt.END
			}, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(2) })
			r.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
			r.addView(end, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(10) })
			box.addView(r, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
			return r
		}
		fun choice(name: String, about: String, chosen: () -> Boolean, choose: () -> Unit): View {
			val check = ui.text("✓", 16f, palette.accent, ui.sansBold)
			marks.add(check to chosen)
			return row(name, about, check) {
				choose()
				mark()
			}
		}
		val styles = Shine.STYLES.mapIndexed { i, s ->
			choice(s.name, s.about, { prefs.bool(Prefs.KEY_SHINE) && prefs.int(Prefs.KEY_SHINE_STYLE).coerceIn(0, Shine.STYLES.lastIndex) == i }) {
				prefs.set(Prefs.KEY_SHINE_STYLE, i)
				prefs.set(Prefs.KEY_SHINE, true)
				play()
			}
		}
		box.addView(ui.divider())
		val speed = ui.text("", 14f, palette.accent, ui.sansBold)
		fun showSpeed() {
			speed.text = "‹  ${Shine.SPEEDS[prefs.int(Prefs.KEY_SHINE_SPEED).coerceIn(0, Shine.SPEEDS.lastIndex)]}  ›"
		}
		fun step(by: Int) {
			val n = Shine.SPEEDS.size
			prefs.set(Prefs.KEY_SHINE_SPEED, (prefs.int(Prefs.KEY_SHINE_SPEED).coerceIn(0, n - 1) + by + n) % n)
			showSpeed()
			play()
		}
		showSpeed()
		row("Speed", "◀ ▶ change it", speed) { step(1) }.setOnKeyListener { _, code, e ->
			if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return@setOnKeyListener false
			if (e.action == KeyEvent.ACTION_DOWN) step(if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1)
			true
		}
		val off = choice("Off", "The tile only grows a little", { !prefs.bool(Prefs.KEY_SHINE) }) { prefs.set(Prefs.KEY_SHINE, false) }
		mark()
		// Beside the tile, not over it (on a narrow screen: under or over it), and the page behind isn't darkened as much.
		val at = IntArray(2)
		(homeView?.tileNow(tile) ?: tile).let {
			it.getLocationInWindow(at)
			at[0] += it.width / 2
			at[1] += it.height / 2
		}
		val lp = if (narrow) FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, root.height / 2, if (at[1] > root.height / 2) Gravity.TOP else Gravity.BOTTOM)
		else FrameLayout.LayoutParams(ui.dp(330), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL or (if (at[0] > root.width / 2) Gravity.LEFT else Gravity.RIGHT))
		lp.setMargins(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12))
		val scroll = ScrollView(this)
		scroll.isVerticalScrollBarEnabled = false
		scroll.addView(box)
		openPanel(scroll, lp, if (prefs.bool(Prefs.KEY_SHINE)) styles[prefs.int(Prefs.KEY_SHINE_STYLE).coerceIn(0, styles.lastIndex)] else off)
		panel?.setBackgroundColor(ui.withAlpha(Color.BLACK, 0.12f))
	}

	/** "Add a bookmark" on Home, in the list and in Settings: its address, then its name. */
	fun addBookmarkByHand(folder: String = "", onDone: (() -> Unit)? = null) {
		askText("Add a bookmark", "Address, like svtplay.se", "") { typed ->
			if (typed.isBlank()) return@askText
			val u = webAddress(typed)
			if (u == null) {
				toast("That isn't a web address")
				return@askText
			}
			val suggested = Uri.parse(u).host.orEmpty().removePrefix("www.").substringBefore('.').replaceFirstChar { it.uppercase() }
			askText("Its name", "No name: only its icon on the bar", suggested) { name ->
				val there = Store.isFavorite(u)
				val m = Store.addFavorite(name, u, folder)
				toast(if (there) "You have that one already: ${m.name}" else "Bookmarked: ${m.name}")
				marksChanged()
				onDone?.invoke()
			}
		}
	}

	// ── Questions ────────────────────────────────────────────────────────────────────────────
	private fun centered(width: Int): FrameLayout.LayoutParams = FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER)

	/** A line of text to type (an address, a name). */
	fun askText(title: String, hint: String, initial: String, password: Boolean = false, onDone: (String) -> Unit) {
		val box = dropdown()
		box.setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(16))
		box.addView(ui.text(title, 22f, palette.text, ui.display))
		val edit = EditText(this)
		edit.setText(initial)
		edit.setSelection(edit.text.length)
		edit.hint = hint
		edit.setHintTextColor(palette.text3)
		edit.setTextColor(palette.text)
		edit.typeface = ui.sans
		edit.textSize = ui.sp(17f)
		edit.isSingleLine = true
		edit.inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
		else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
		edit.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
		edit.background = ui.focusBg(palette.surface2, 14f)
		edit.setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
		val finish = {
			val text = edit.text.toString()
			(getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(edit.windowToken, 0)
			closePanels()
			onDone(text)
		}
		edit.setOnEditorActionListener { _, action, _ ->
			if (action == EditorInfo.IME_ACTION_DONE || action == EditorInfo.IME_ACTION_GO) {
				finish()
				true
			} else false
		}
		box.addView(edit, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(14) })
		val buttons = LinearLayout(this)
		buttons.gravity = Gravity.END
		buttons.addView(ui.secondaryButton("Cancel") { closePanels() })
		buttons.addView(ui.primaryButton("OK") { finish() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(10) })
		box.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(14) })
		openPanel(box, centered(ui.dp(480)), edit)
		if (!isTv) edit.post {
			(getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
		}
	}

	/** Yes or no (Cancel is selected first). */
	fun confirm(title: String, message: String, yes: String, onYes: () -> Unit) {
		val box = dropdown()
		box.setPadding(ui.dp(20), ui.dp(18), ui.dp(20), ui.dp(16))
		box.addView(ui.text(title, 22f, palette.text, ui.display))
		box.addView(ui.text(message, 15f, palette.text2), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) })
		val buttons = LinearLayout(this)
		buttons.gravity = Gravity.END
		val cancel = ui.secondaryButton("Cancel") { closePanels() }
		buttons.addView(cancel)
		buttons.addView(ui.primaryButton(yes) {
			closePanels()
			onYes()
		}, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(10) })
		box.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(18) })
		openPanel(box, centered(ui.dp(440)), cancel)
	}

	/** A short list of things to do. */
	fun choices(title: String, items: List<Pair<String, () -> Unit>>) {
		val box = dropdown()
		box.setPadding(ui.dp(8), ui.dp(14), ui.dp(8), ui.dp(8))
		val head = ui.text(title, 18f, palette.text, ui.sansBold)
		head.maxLines = 2
		head.setPadding(ui.dp(14), 0, ui.dp(14), ui.dp(8))
		box.addView(head)
		var first: View? = null
		for ((label, action) in items) {
			val r = ui.text(label, 16f, palette.text)
			r.background = ui.focusBg(Color.TRANSPARENT, 12f)
			r.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
			r.isFocusable = true
			r.isClickable = true
			r.setOnClickListener {
				closePanels()
				action()
			}
			box.addView(r, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
			if (first == null) first = r
		}
		val scroll = ScrollView(this)
		scroll.addView(box)
		openPanel(scroll, centered(ui.dp(380)).apply {
			topMargin = ui.dp(12)
			bottomMargin = ui.dp(12)
		}, first)
	}

	/** Work off the main thread, the result back on it. */
	fun <T> background(work: () -> T, fail: ((Exception) -> Unit)?, done: (T) -> Unit) {
		Thread {
			try {
				val r = work()
				runOnUiThread { done(r) }
			} catch (e: Exception) {
				runOnUiThread { if (fail != null) fail(e) else toast(e.message ?: "Something went wrong") }
			}
		}.start()
	}

	// ── Updates from the screens ─────────────────────────────────────────────────────────────
	fun updateInfoNow(): JSONObject? = updateInfo

	private val installing = AtomicBoolean()

	/** Downloads and installs one of our other apps; [say] gets what to write on its row, or null when it is over. */
	fun installOther(app: OurApp, release: Release, say: (String?) -> Unit) {
		val file = app.files(release, OurApps.installed(this, app)?.first).firstOrNull() ?: return toast("${app.name} has no file to install")
		if (!Installer.canInstall(this)) {
			toast("Allow Loltab to install apps, then press Install again")
			openInstallPermission()
			return
		}
		if (!installing.compareAndSet(false, true)) return
		Thread {
			try {
				val apk = Installer.download(this, app.name.lowercase(), file.url, file.size) { percent, _, _ -> runOnUiThread { say("$percent%") } }
				Installer.install(this, apk, ownPackage = false)
			} catch (e: Exception) {
				toast("${app.name}: ${e.message}")
				Reports.problem("install failed", "${app.name}: ${e.message}")
			}
			installing.set(false)
			runOnUiThread { say(null) }
		}.start()
	}

	fun installUpdateFromUi() {
		// OK pressed twice: two downloads wrote the same file at once, and Android refused it.
		if (!installing.compareAndSet(false, true)) return
		Thread {
			try {
				installUpdate()
				installing.set(false)
			} catch (e: Exception) {
				installing.set(false)
				runOnUiThread {
					if (e.message == "permission") {
						toast("Allow Loltab to install apps, then press Install again")
						openInstallPermission()
					} else {
						toast(e.message ?: "The update didn't download")
						Reports.problem("update failed", e.message ?: e.toString())
					}
					homeView?.showUpdate(updateInfo)
					homeView?.downloadEnded()
					(screen as? SettingsScreen)?.downloadEnded()
				}
			}
		}.start()
	}

	// ── Messages ─────────────────────────────────────────────────────────────────────────────
	@SuppressLint("SetTextI18n")
	fun toast(text: String) {
		runOnUiThread {
			val v = toastView ?: ui.text("", 15f, palette.text).also { t ->
				t.background = ui.rounded(palette.surface2, 22f, ui.dp(1), palette.border)
				t.setPadding(ui.dp(20), ui.dp(12), ui.dp(20), ui.dp(12))
				t.elevation = ui.dp(12).toFloat()
				t.gravity = Gravity.CENTER
				val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
				lp.bottomMargin = ui.dp(28)
				lp.leftMargin = ui.dp(24)
				lp.rightMargin = ui.dp(24)
				root.addView(t, lp)
				toastView = t
			}
			v.text = text
			v.bringToFront()
			v.animate().cancel()
			v.alpha = 0f
			v.animate().alpha(1f).setStartDelay(0).setDuration(150).withEndAction {
				v.animate().alpha(0f).setStartDelay(2200).setDuration(300).start()
			}.start()
		}
	}

	companion object {
		/** Watched at least this long in full screen: something to go on with. */
		private const val WATCHED_MS = 45_000L
		/** Menu › Page size: Bigger / Smaller go through these. */
		private val ZOOM_STEPS = listOf(50, 60, 70, 80, 90, 100, 110, 125, 150, 175, 200)

		const val UPDATE_REPO = "specula-news/Loltab"
		private const val MAX_TABS = 40

		/** Rows in a dropped-down folder (more: in the list of all bookmarks). */
		private const val MAX_DROPPED = 60

		/** The QR code for bookmarks from a phone or computer (dp). */
		private const val QR_SIZE = 190
	}
}
