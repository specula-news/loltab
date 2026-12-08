package app.loltab.browser

import android.content.Context
import app.loltab.browser.filters.FilterEngine
import app.loltab.browser.filters.FilterLists
import app.loltab.browser.filters.Verdict
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The ad blocker as the rest of Loltab sees it: holds the current [FilterEngine], rebuilds it
 * when lists change and answers the WebViews' questions.
 */
object Blocker {
	@Volatile
	var engine: FilterEngine? = null
		private set

	private val ready = CountDownLatch(1)

	/** Generic hiding selectors as a JSON array, built into every page's script. */
	@Volatile
	var genericJson: String = "[]"
		private set

	/** Bumped each time the engine is rebuilt (tabs then refresh their page scripts). */
	@Volatile
	var generation = 0
		private set

	private val worker = Executors.newSingleThreadExecutor()
	private val listeners = ArrayList<() -> Unit>()
	private lateinit var app: Context
	private lateinit var prefs: Prefs

	fun start(context: Context, p: Prefs) {
		app = context.applicationContext
		prefs = p
		rebuild(firstTime = true)
	}

	fun onRebuilt(l: () -> Unit) {
		synchronized(listeners) { listeners.add(l) }
	}

	/** Loads the lists again (after an update or a change in Settings) in the background. */
	fun rebuild(firstTime: Boolean = false, downloadMissing: Boolean = false) {
		worker.execute {
			try {
				if (downloadMissing) FilterLists.update(app, prefs, missingOnly = true)
				val e = FilterLists.build(app, prefs)
				engine = e
				genericJson = JSONArray(e.genericSelectors()).toString()
				generation++
			} catch (t: Throwable) {
				if (engine == null) engine = FilterEngine().also { it.finish() }
			} finally {
				ready.countDown()
			}
			if (!firstTime) synchronized(listeners) { listeners.toList() }.forEach { it() }
			if (firstTime && prefs.bool(Prefs.KEY_LISTS_AUTO) && FilterLists.dueForUpdate(prefs)) updateLists(null)
		}
	}

	/** Downloads new copies of the lists, then rebuilds. [done] gets (lists updated, errors). */
	fun updateLists(done: ((Int, List<String>) -> Unit)?) {
		worker.execute {
			val (ok, errors) = try {
				FilterLists.update(app, prefs)
			} catch (t: Throwable) {
				Pair(0, listOf(t.message ?: "failed"))
			}
			if (ok > 0) rebuild()
			done?.invoke(ok, errors)
		}
	}

	private fun waitReady(): FilterEngine? {
		engine?.let { return it }
		ready.await(4, TimeUnit.SECONDS)
		return engine
	}

	fun isOn(pageHost: String?): Boolean = prefs.bool(Prefs.KEY_ADBLOCK) && !prefs.allowlisted(pageHost)

	/**
	 * Should a WebView load this? Never blocks Loltab's own pages. On the main thread pass
	 * [wait] = false: while the lists are still loading, everything is let through.
	 */
	fun decide(url: String, host: String, pageHost: String?, type: Int, wait: Boolean = true): Verdict {
		if (host == ASSET_HOST) return Verdict.NONE
		if (!isOn(pageHost)) return Verdict.NONE
		val e = (if (wait) waitReady() else engine) ?: return Verdict.NONE
		return e.match(url, host, pageHost, type)
	}

	/** What the page script needs to hide things on [host]. */
	fun cosmeticJson(host: String): JSONObject {
		val out = JSONObject()
		if (!isOn(host)) return out.put("off", true)
		val e = waitReady() ?: return out.put("off", true)
		val c = e.cosmetic(host)
		return out
			.put("off", false)
			.put("hide", JSONArray(c.hide))
			.put("unhide", JSONArray(c.unhide))
			.put("generic", c.generic)
	}

	fun genericFor(host: String, keys: List<String>): JSONArray {
		if (!isOn(host)) return JSONArray()
		val e = engine ?: return JSONArray()
		return JSONArray(e.genericFor(host, keys))
	}

	fun info(): JSONObject {
		val e = engine
		return JSONObject()
			.put("ready", e != null)
			.put("networkRules", e?.networkRules ?: 0)
			.put("cosmeticRules", e?.cosmeticRules ?: 0)
	}

	const val ASSET_HOST = "appassets.androidplatform.net"
}
