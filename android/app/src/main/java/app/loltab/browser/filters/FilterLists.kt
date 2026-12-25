package app.loltab.browser.filters

import android.content.Context
import app.loltab.browser.BuildConfig
import app.loltab.browser.Net
import app.loltab.browser.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One filter list Loltab can use. */
class FilterList(
	val id: String,
	val name: String,
	val about: String,
	/** Where to download it: the list's own address first, then mirrors. */
	val urls: List<String>,
	/** A hosts file / list of domains rather than an Adblock Plus list. */
	val domains: Boolean,
	/** On for new installs. */
	val on: Boolean,
	/** Only its lines about whole sites, not those about single files on a site. */
	val hostsOnly: Boolean = false,
)

/**
 * The filter lists: the copies built into the app (downloaded when the APK is built) and the
 * newer ones Loltab downloads itself every week.
 */
object FilterLists {
	val ALL = listOf(
		FilterList(
			"easylist", "EasyList", "The main list of ads, used by uBlock Origin and Adblock Plus",
			listOf("https://easylist.to/easylist/easylist.txt", "https://raw.githubusercontent.com/easylist/easylist/gh-pages/easylist.txt"),
			domains = false, on = true,
		),
		FilterList(
			"easyprivacy", "EasyPrivacy", "Trackers, analytics and other spying",
			listOf("https://easylist.to/easylist/easyprivacy.txt", "https://raw.githubusercontent.com/easylist/easylist/gh-pages/easyprivacy.txt"),
			domains = false, on = true,
		),
		FilterList(
			"peterlowe", "Peter Lowe's list", "Ad and tracking servers",
			listOf("https://pgl.yoyo.org/adservers/serverlist.php?hostformat=adblockplus&showintro=1&mimetype=plaintext"),
			domains = false, on = true,
		),
		FilterList(
			"swedish", "Frellwit's Swedish filter", "Ads on Swedish sites (Aftonbladet, Expressen, Blocket…)",
			listOf("https://raw.githubusercontent.com/lassekongo83/Frellwits-filter-lists/master/Frellwits-Swedish-Filter.txt"),
			domains = false, on = true,
		),
		FilterList(
			"urlhaus", "Malicious URL blocklist", "Sites that spread malware (URLhaus)",
			listOf(
				// The list of sites (2,500). The one with every file on them has 265,000 lines and 28 MB.
				"https://malware-filter.gitlab.io/malware-filter/urlhaus-filter-domains-online.txt",
				"https://curbengh.github.io/urlhaus-filter/urlhaus-filter-domains-online.txt",
			),
			domains = true, on = true, hostsOnly = true,
		),
		FilterList(
			"cookies", "EasyList Cookie", "Hides cookie banners (may hide a site's own consent box)",
			listOf(
				"https://secure.fanboy.co.nz/fanboy-cookiemonster.txt",
				"https://raw.githubusercontent.com/uBlockOrigin/uAssets/gh-pages/thirdparties/easylist-cookies.txt",
			),
			domains = false, on = false,
		),
		FilterList(
			"annoyances", "Fanboy's Annoyances", "Pop-ups, social buttons, \"subscribe\" boxes and chat widgets",
			listOf(
				"https://secure.fanboy.co.nz/fanboy-annoyance.txt",
				"https://raw.githubusercontent.com/easylist/easylist/gh-pages/fanboy-annoyance.txt",
			),
			domains = false, on = false,
		),
		FilterList(
			"adguarddns", "AdGuard DNS filter", "A big list of ad and tracking domains (stricter)",
			listOf("https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt"),
			domains = false, on = false,
		),
	)

	private const val WEEK_MS = 7L * 24 * 3600 * 1000

	private fun dir(context: Context) = File(context.filesDir, "filters").apply { mkdirs() }

	private fun file(context: Context, id: String) = File(dir(context), "$id.txt")

	fun enabled(prefs: Prefs): List<FilterList> {
		val on = prefs.obj(Prefs.KEY_LISTS)
		return ALL.filter { on.optBoolean(it.id, it.on) }
	}

	/** The list's text: the downloaded copy, else the one built into the app, else null. */
	fun text(context: Context, list: FilterList): String? {
		val f = file(context, list.id)
		// readBytes, not readText: that one goes through a growing buffer several times the list's size.
		if (f.isFile && f.length() > 0) return try {
			String(f.readBytes())
		} catch (e: Exception) {
			null
		}
		return try {
			String(context.assets.open("filters/${list.id}.txt").use { it.readBytes() })
		} catch (e: Exception) {
			null
		}
	}

	private fun builtIn(context: Context, id: String): Boolean = try {
		context.assets.open("filters/$id.txt").close()
		true
	} catch (e: Exception) {
		false
	}

	/** Builds a blocker from every list that's switched on, and puts it away for the next start. */
	fun build(context: Context, prefs: Prefs): FilterEngine {
		val lists = enabled(prefs)
		val key = key(context, lists)
		val e = engineOf(lists) { text(context, it) }
		try {
			val target = File(dir(context), ENGINE_FILE)
			val tmp = File(target.parentFile, "$ENGINE_FILE.new")
			tmp.outputStream().use { e.save(it, key) }
			if (!tmp.renameTo(target)) {
				target.delete()
				tmp.renameTo(target)
			}
		} catch (x: Exception) {
			// storage full: the lists are read again at the next start
		}
		return e
	}

	/** (Also used when Loltab is built, see EngineFileTest.) */
	fun engineOf(lists: List<FilterList>, text: (FilterList) -> String?): FilterEngine {
		val e = FilterEngine()
		for (l in lists) e.addList(text(l) ?: continue, l.domains, l.hostsOnly)
		e.addList(LOLTAB_RULES)
		e.finish()
		return e
	}

	/** A blocker that is ready to use; [fresh]: made of exactly the lists there are now. */
	class Ready(val engine: FilterEngine, val fresh: Boolean)

	/**
	 * The blocker from last time, or the one built into the app, without reading the lists: a TV needs many seconds for
	 * those, and until then pages had their ads. Null when there is none for the lists that are switched on.
	 */
	fun ready(context: Context, prefs: Prefs): Ready? {
		val lists = enabled(prefs)
		val want = key(context, lists)
		val own = File(dir(context), ENGINE_FILE)
		val builtIn = { context.assets.open("filters/$ENGINE_FILE").use { it.readBytes() } }
		val untouched = lists.none { file(context, it.id).length() > 0 }
		for (source in if (untouched) listOf(builtIn, { own.readBytes() }) else listOf({ own.readBytes() }, builtIn)) {
			try {
				val bytes = source()
				val key = FilterEngine.keyOf(bytes) ?: continue
				if (idsOf(key) != idsOf(want)) continue
				val e = FilterEngine.load(bytes) ?: continue
				return Ready(e, key == want || untouched && source === builtIn)
			} catch (e: Exception) {
				// not there
			}
		}
		return null
	}

	/** "easylist:d123-456 swedish:b1016": each list, and which copy of it (downloaded, or built into which version). */
	private fun key(context: Context, lists: List<FilterList>): String = lists.joinToString(" ") { l ->
		val f = file(context, l.id)
		l.id + ":" + if (f.length() > 0) "d${f.length()}-${f.lastModified()}" else "b${BuildConfig.VERSION_CODE}"
	}

	fun builtInKey(lists: List<FilterList>): String = lists.joinToString(" ") { it.id + ":b" }

	private fun idsOf(key: String): Set<String> = key.split(' ').map { it.substringBefore(':') }.toSet()

	/** See [FilterEngine.save]. */
	const val ENGINE_FILE = "engine.bin"

	/** True when the lists haven't been downloaded for a week (or ever). */
	fun dueForUpdate(prefs: Prefs): Boolean =
		System.currentTimeMillis() - prefs.long(Prefs.KEY_LISTS_UPDATED) > WEEK_MS

	/**
	 * Downloads every list that's on (or only those with no copy yet, when [missingOnly]).
	 * Returns how many lists were updated and the errors.
	 */
	fun update(context: Context, prefs: Prefs, missingOnly: Boolean = false): Pair<Int, List<String>> {
		var ok = 0
		val errors = ArrayList<String>()
		for (l in enabled(prefs)) {
			if (missingOnly && (file(context, l.id).length() > 0 || builtIn(context, l.id))) continue
			var done = false
			var last: String? = null
			for (url in l.urls) {
				try {
					val target = file(context, l.id)
					val tmp = File(target.parentFile, l.id + ".new")
					Net.download(url, tmp)
					if (!looksLikeList(tmp)) {
						tmp.delete()
						throw IllegalStateException("not a filter list")
					}
					if (!tmp.renameTo(target)) {
						target.delete()
						tmp.renameTo(target)
					}
					done = true
					ok++
					break
				} catch (e: Exception) {
					last = e.message ?: e.javaClass.simpleName
				}
			}
			if (!done) errors.add("${l.name}: ${last ?: "failed"}")
		}
		if (!missingOnly && errors.size < enabled(prefs).size) prefs.set(Prefs.KEY_LISTS_UPDATED, System.currentTimeMillis())
		return Pair(ok, errors)
	}

	private fun looksLikeList(f: File): Boolean {
		if (f.length() < 200) return false
		val head = f.bufferedReader().use { r -> CharArray(4096).let { buf -> String(buf, 0, maxOf(0, r.read(buf))) } }
		if (head.contains("<html", ignoreCase = true) || head.contains("<!doctype", ignoreCase = true)) return false
		return head.contains("!") || head.contains("||") || head.contains("##") || head.contains("0.0.0.0")
	}

	/** For the Settings page: each list, whether it's on and where its copy comes from. */
	fun status(context: Context, prefs: Prefs): JSONArray {
		val on = prefs.obj(Prefs.KEY_LISTS)
		val out = JSONArray()
		for (l in ALL) {
			val f = file(context, l.id)
			out.put(
				JSONObject()
					.put("id", l.id)
					.put("name", l.name)
					.put("about", l.about)
					.put("on", on.optBoolean(l.id, l.on))
					.put("downloaded", if (f.isFile) f.lastModified() else 0L)
					.put("builtIn", builtIn(context, l.id))
			)
		}
		return out
	}

	/** Loltab's own rules, always on: YouTube's ad requests, in case a list leaves one out. */
	private const val LOLTAB_RULES = """
||youtube.com/pagead/
||youtube.com/api/stats/ads
||youtube.com/get_midroll_
||youtube-nocookie.com/pagead/
||googleads.g.doubleclick.net^
"""
}
