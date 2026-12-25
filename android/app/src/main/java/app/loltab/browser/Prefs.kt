package app.loltab.browser

import android.content.Context
import android.content.SharedPreferences
import app.loltab.browser.filters.FilterLists
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Loltab's settings, kept as one JSON object. The Settings page reads them all at once
 * ([toJson]) and changes them one by one ([set]).
 */
class Prefs(context: Context) {
	private val sp: SharedPreferences = context.getSharedPreferences("loltab", Context.MODE_PRIVATE)
	private val data: JSONObject = load()
	private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

	/** [KEY_ALLOW] ready to use: it is asked for every request of every page, so it isn't read out of the JSON each time. */
	@Volatile
	private var allowHosts: List<String> = readAllow()

	private fun readAllow(): List<String> {
		val a = data.optJSONArray(KEY_ALLOW) ?: return emptyList()
		return (0 until a.length()).map { a.optString(it) }
	}

	private fun load(): JSONObject {
		val saved = try {
			sp.getString(KEY_SETTINGS, null)?.let { JSONObject(it) }
		} catch (e: Exception) {
			null
		}
		return merge(defaults(), saved)
	}

	private fun merge(defaults: JSONObject, saved: JSONObject?): JSONObject {
		if (saved == null) return defaults
		val keys = saved.keys()
		while (keys.hasNext()) {
			val k = keys.next()
			val d = defaults.opt(k)
			val s = saved.opt(k)
			if (d is JSONObject && s is JSONObject) defaults.put(k, merge(d, s)) else defaults.put(k, s)
		}
		return defaults
	}

	@Synchronized
	fun toJson(): JSONObject = JSONObject(data.toString())

	@Synchronized
	fun string(key: String): String = data.optString(key)

	@Synchronized
	fun bool(key: String): Boolean = data.optBoolean(key)

	@Synchronized
	fun int(key: String): Int = data.optInt(key)

	@Synchronized
	fun long(key: String): Long = data.optLong(key)

	/** The stored value as it is (a number or a text), for Settings' choices. */
	@Synchronized
	fun raw(key: String): Any = data.opt(key) ?: ""

	@Synchronized
	fun obj(key: String): JSONObject = JSONObject((data.optJSONObject(key) ?: JSONObject()).toString())

	@Synchronized
	fun array(key: String): JSONArray = JSONArray((data.optJSONArray(key) ?: JSONArray()).toString())

	/** Changes one setting; false when the key or value isn't one Loltab knows. */
	fun set(key: String, value: Any?): Boolean {
		synchronized(this) {
			val d = defaults().opt(key) ?: return false
			val v: Any = when (d) {
				is Boolean -> value == true || value?.toString() == "true"
				is Int -> (value as? Number)?.toInt() ?: value?.toString()?.toIntOrNull() ?: return false
				is Long -> (value as? Number)?.toLong() ?: value?.toString()?.toLongOrNull() ?: return false
				is JSONObject -> value as? JSONObject ?: (value?.toString()?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return false)
				is JSONArray -> value as? JSONArray ?: (value?.toString()?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return false)
				else -> value?.toString() ?: return false
			}
			data.put(key, v)
			if (key == KEY_ALLOW) allowHosts = readAllow()
			sp.edit().putString(KEY_SETTINGS, data.toString()).apply()
		}
		for (l in listeners) l(key)
		return true
	}

	fun onChange(listener: (String) -> Unit) {
		listeners.add(listener)
	}

	/** A closed window stops listening (else it stays in memory, and acts on every change once more). */
	fun offChange(listener: (String) -> Unit) {
		listeners.remove(listener)
	}

	/**
	 * Settings from elsewhere (Li'Server): every known key in [from] except [skip], checked like [set], written at
	 * once; the listeners hear only about the keys that changed. Returns those keys.
	 */
	fun applyFrom(from: JSONObject, skip: Set<String>): List<String> {
		val changed = ArrayList<String>()
		synchronized(this) {
			val d = defaults()
			val keys = from.keys()
			while (keys.hasNext()) {
				val key = keys.next()
				if (key in skip) continue
				val def = d.opt(key) ?: continue
				val value = from.opt(key)
				val v: Any = when (def) {
					is Boolean -> value == true || value?.toString() == "true"
					is Int -> (value as? Number)?.toInt() ?: value?.toString()?.toIntOrNull() ?: continue
					is Long -> (value as? Number)?.toLong() ?: value?.toString()?.toLongOrNull() ?: continue
					is JSONObject -> value as? JSONObject ?: continue
					is JSONArray -> value as? JSONArray ?: continue
					else -> value?.toString() ?: continue
				}
				if (data.opt(key)?.toString() == v.toString()) continue
				data.put(key, v)
				changed.add(key)
			}
			if (KEY_ALLOW in changed) allowHosts = readAllow()
			if (changed.isNotEmpty()) sp.edit().putString(KEY_SETTINGS, data.toString()).apply()
		}
		for (key in changed) for (l in listeners) l(key)
		return changed
	}

	/** The page size for [host]: its own, or the one for every site (50–200 %). */
	fun zoomFor(host: String?): Int {
		val own = siteKey(host)?.let { obj(KEY_SITE_ZOOM).optInt(it, 0) } ?: 0
		return (if (own > 0) own else int(KEY_PAGE_ZOOM)).coerceIn(50, 200)
	}

	/** Gives [host] its own page size (null = back to the size for every site). */
	fun setSiteZoom(host: String, percent: Int?) {
		val key = siteKey(host) ?: return
		val all = obj(KEY_SITE_ZOOM)
		if (percent == null) all.remove(key) else all.put(key, percent.coerceIn(50, 200))
		set(KEY_SITE_ZOOM, all)
	}

	/** Hosts where ad blocking is switched off ("Ad blocking on this site"). */
	fun allowlisted(host: String?): Boolean {
		if (host.isNullOrEmpty()) return false
		for (h in allowHosts) if (host == h || host.endsWith(".$h")) return true
		return false
	}

	fun setAllowlisted(host: String, on: Boolean) {
		val site = host.removePrefix("www.")
		val list = array(KEY_ALLOW)
		val out = JSONArray()
		for (i in 0 until list.length()) {
			val h = list.optString(i)
			if (h != site && h != host) out.put(h)
		}
		if (on) out.put(site)
		set(KEY_ALLOW, out)
	}

	companion object {
		private const val KEY_SETTINGS = "settings"
		const val KEY_THEME = "theme"
		const val KEY_SEARCH = "search"
		const val KEY_HOME_PAGE = "homePage"
		const val KEY_ADBLOCK = "adblock"
		const val KEY_POPUPS = "blockPopups"
		const val KEY_COOKIES = "cookiePopups"
		const val KEY_LISTS = "lists"
		const val KEY_LISTS_AUTO = "listsAuto"
		const val KEY_LISTS_UPDATED = "listsUpdated"
		const val KEY_ALLOW = "allow"
		const val KEY_YT_ADS = "ytAds"
		const val KEY_SPONSORBLOCK = "sponsorBlock"
		const val KEY_SB_TOAST = "sbToast"
		const val KEY_SB_MARKERS = "sbMarkers"
		const val KEY_SB_CATEGORIES = "sbCategories"
		const val KEY_HIDE_SHORTS = "hideShorts"
		const val KEY_DESKTOP = "desktop"
		const val KEY_TEXT_ZOOM = "textZoom"
		const val KEY_UI_SCALE = "uiScale"
		const val KEY_CURSOR = "cursor"
		const val KEY_CURSOR_SPEED = "cursorSpeed"
		const val KEY_ORIENTATION = "orientation"
		const val KEY_THIRD_PARTY_COOKIES = "thirdPartyCookies"
		const val KEY_RESTORE_TABS = "restoreTabs"
		const val KEY_AUTO_UPDATE = "autoUpdate"
		const val KEY_LAST_UPDATE_CHECK = "lastUpdateCheck"

		/** Your Li'Server's address for updates ("" = the one Lolflix uses, see [UpdateServer]). */
		const val KEY_UPDATE_SERVER = "updateServer"
		const val KEY_SESSION = "session"
		const val KEY_CLOCK = "clock"
		const val KEY_PAGE_ZOOM = "pageZoom"
		const val KEY_SITE_ZOOM = "siteZoom"
		const val KEY_MARKS_BAR = "marksBar"

		/** The chosen tile on Home: animated or not, how ([Shine.STYLES]) and how fast ([Shine.SPEEDS]). */
		const val KEY_SHINE = "shine"
		const val KEY_SHINE_STYLE = "shineStyle"
		const val KEY_SHINE_SPEED = "shineSpeed"

		/** "www.example.com" and "example.com" share one size. */
		fun siteKey(host: String?): String? = host?.lowercase()?.removePrefix("www.")?.takeIf { it.isNotBlank() }

		/** Every setting and its default. */
		fun defaults(): JSONObject = JSONObject()
			// Look
			.put(KEY_THEME, "amber") // amber | glass | purple | youtube
			.put(KEY_UI_SCALE, 100) // % for the toolbar, menus and tabs
			.put(KEY_CLOCK, true)
			.put(KEY_MARKS_BAR, "all") // the bookmarks bar: all | web (not on Home) | off
			.put(KEY_SHINE, true)
			.put(KEY_SHINE_STYLE, 0)
			.put(KEY_SHINE_SPEED, Shine.NORMAL)
			// Browsing
			.put(KEY_SEARCH, "google")
			.put(KEY_HOME_PAGE, "") // "" = Loltab Home
			.put(KEY_DESKTOP, "auto") // auto (TVs: desktop sites, phones: mobile) | on | off
			.put(KEY_TEXT_ZOOM, 100)
			.put(KEY_PAGE_ZOOM, 100) // % page size on every site (50–200)
			.put(KEY_SITE_ZOOM, JSONObject()) // site -> its own page size %
			.put(KEY_RESTORE_TABS, true)
			// Ad blocking
			.put(KEY_ADBLOCK, true)
			.put(KEY_POPUPS, true)
			.put(KEY_COOKIES, "reject") // cookie pop-ups: reject (yes where there is no "no") | accept | off
			.put(KEY_LISTS, JSONObject().apply { for (l in FilterLists.ALL) put(l.id, l.on) })
			.put(KEY_LISTS_AUTO, true)
			.put(KEY_LISTS_UPDATED, 0L)
			.put(KEY_ALLOW, JSONArray())
			// YouTube (like Loltube)
			.put(KEY_YT_ADS, true)
			.put(KEY_HIDE_SHORTS, false)
			.put(KEY_SPONSORBLOCK, true)
			.put(KEY_SB_TOAST, true)
			.put(KEY_SB_MARKERS, true)
			.put(
				KEY_SB_CATEGORIES,
				// skip = jump over it, show = only mark it on the timeline, off = ignore
				JSONObject()
					.put("sponsor", "skip")
					.put("selfpromo", "skip")
					.put("interaction", "skip")
					.put("intro", "skip")
					.put("outro", "show")
					.put("preview", "show")
					.put("music_offtopic", "skip")
					.put("filler", "off")
			)
			// Privacy
			.put(KEY_THIRD_PARTY_COOKIES, true)
			// Remote control & screen
			.put(KEY_CURSOR, "auto") // auto (on TVs without a touch screen) | on | off
			.put(KEY_CURSOR_SPEED, 100) // %
			.put(KEY_ORIENTATION, "auto")
			// Updates
			.put(KEY_AUTO_UPDATE, true)
			.put(KEY_LAST_UPDATE_CHECK, 0L)
			.put(KEY_UPDATE_SERVER, "")
			// Open tabs, saved when Loltab goes to the background
			.put(KEY_SESSION, JSONObject())
	}
}
