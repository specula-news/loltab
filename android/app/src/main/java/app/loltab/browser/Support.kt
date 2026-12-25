package app.loltab.browser

import android.content.Context
import android.net.Uri
import android.webkit.WebSettings

/**
 * Loltab's own screens. Home, Settings and History are native screens (loltab://home, loltab://settings,
 * loltab://history); only the small "blocked" and "error" pages are web pages, served from the app's assets.
 */
object Internal {
	private const val BASE = "https://${Blocker.ASSET_HOST}/assets/pages/"
	const val HOME = "loltab://home"
	val PAGES = listOf("blocked", "error")
	val SCREENS = listOf("home", "settings", "history")

	fun url(page: String): String = if (page == "home") HOME else "$BASE$page.html"

	fun isHome(url: String?): Boolean {
		if (url == null) return false
		val u = url.trim().lowercase()
		return u == HOME || u == "loltab:home" || u == "loltab://" || u == "loltab:" || u == "${BASE}home.html"
	}

	/** "loltab://settings#adblock" → ("settings", "adblock"); null for anything else. */
	fun screen(input: String): Pair<String, String?>? {
		val s = input.trim()
		if (!s.startsWith("loltab:", ignoreCase = true)) return null
		val rest = s.substringAfter(':').trimStart('/')
		val page = rest.substringBefore('#').substringBefore('?').lowercase().ifEmpty { "home" }
		val hash = if (rest.contains('#')) rest.substringAfter('#') else null
		return Pair(if (page in SCREENS || page in PAGES) page else "home", hash)
	}

	/** "loltab://blocked?…" → the real address of that page; Home stays loltab://home; null for anything else. */
	fun resolve(input: String): String? {
		val (page, hash) = screen(input) ?: return null
		if (page !in PAGES) return HOME
		return url(page) + (hash?.let { "#$it" } ?: "")
	}

	/** The page name ("blocked", "home") for one of Loltab's own addresses, else null. */
	fun pageOf(url: String?): String? {
		if (isHome(url)) return "home"
		if (url == null || !url.startsWith(BASE)) return null
		return url.removePrefix(BASE).substringBefore('.').substringBefore('?')
	}

	/** What the address bar shows for Loltab's pages. */
	fun display(url: String): String? {
		val page = pageOf(url) ?: return null
		return when (page) {
			"home" -> ""
			"blocked" -> Uri.parse(url).getQueryParameter("u") ?: "loltab://blocked"
			"error" -> Uri.parse(url).getQueryParameter("u") ?: "loltab://error"
			else -> "loltab://$page"
		}
	}
}

/** The browser's identity: Chrome on Android, or Chrome on a desktop for "desktop sites". */
object UserAgents {
	@Volatile
	private var base: String? = null

	private fun base(context: Context): String {
		base?.let { return it }
		val ua = try {
			WebSettings.getDefaultUserAgent(context)
		} catch (e: Exception) {
			"Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
		}
		base = ua
		return ua
	}

	/** Chrome's own phone identity: without "; wv" and "Version/4.0", which mark an app's WebView. */
	fun mobile(context: Context): String = base(context)
		.replace("; wv)", ")")
		.replace(Regex(" Build/[^;)]+"), "")
		.replace(Regex("Version/\\d+(\\.\\d+)* "), "")

	fun desktop(context: Context): String {
		val chrome = Regex("Chrome/([\\d.]+)").find(base(context))?.groupValues?.get(1) ?: "120.0.0.0"
		val major = chrome.substringBefore('.')
		return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
	}
}

/** The scripts Loltab adds to pages before their own scripts run (assets/content/). */
object Scripts {
	val YOUTUBE_ORIGINS = setOf(
		"https://www.youtube.com",
		"https://youtube.com",
		"https://m.youtube.com",
		"https://music.youtube.com",
		"https://www.youtube-nocookie.com",
	)

	private var pageSource: String? = null
	private var youtubeSource: String? = null
	private var pageBuilt: Pair<Int, String>? = null

	private fun asset(context: Context, name: String): String =
		context.assets.open("content/$name").bufferedReader().use { it.readText() }

	private var sizeSource: String? = null

	/**
	 * Page size (Settings › Sites & size): before the page lays itself out, it gets a wider or narrower area, which the
	 * WebView then fits to the screen (CSS zoom is undone by that fitting). [cfg]: {"all": 100, "sites": {"svt.se": 125}}.
	 */
	@Synchronized
	fun size(context: Context, cfg: String): String {
		val src = sizeSource ?: asset(context, "size.js").also { sizeSource = it }
		return src.replace("/*CFG*/{}", cfg)
	}

	/** For every page and frame: element hiding and the link to Loltab. */
	@Synchronized
	fun page(context: Context): String {
		val gen = Blocker.generation
		pageBuilt?.let { (g, s) -> if (g == gen) return s }
		val src = pageSource ?: asset(context, "loltab.js").also { pageSource = it }
		// TV: double OK on a video makes it full screen (on phones a double tap is the site's own business)
		val tv = (context as? MainActivity)?.isTvDevice == true
		val s = src.replace("/*GENERIC*/[]", Blocker.genericJson).replace("/*TV*/false", tv.toString())
		pageBuilt = Pair(gen, s)
		return s
	}

	/** For YouTube: ad removal and SponsorBlock. */
	@Synchronized
	fun youtube(context: Context): String = youtubeSource ?: asset(context, "youtube.js").also { youtubeSource = it }

	private var consentSource: String? = null

	/** How consent.js is to work now, "" = not at all: the answer it gives, and the sites where the Shield is off. */
	fun consentConfig(prefs: Prefs): String {
		val answer = prefs.string(Prefs.KEY_COOKIES)
		if (answer != "reject" && answer != "accept") return ""
		val off = prefs.array(Prefs.KEY_ALLOW)
		return answer + "|" + (0 until off.length()).map { off.optString(it) }.filter { HOST.matches(it) }.joinToString(" ")
	}

	private val HOST = Regex("[A-Za-z0-9.-]+")

	/** Answers cookie pop-ups, on every site. */
	@Synchronized
	fun consent(context: Context, config: String): String {
		val src = consentSource ?: asset(context, "consent.js").also { consentSource = it }
		return src.replace("/*MODE*/reject", config.substringBefore('|')).replace("/*OFF*/", config.substringAfter('|'))
	}

	fun isYouTube(url: String): Boolean {
		val host = Uri.parse(url).host ?: return false
		return host == "youtube.com" || host.endsWith(".youtube.com") || host == "www.youtube-nocookie.com"
	}
}
