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

	private val worker = Executors.newSingleThreadScheduledExecutor()
	private val listeners = ArrayList<() -> Unit>()
	private lateinit var app: Context
	private lateinit var prefs: Prefs

	/** Loads the lists in the background. Once per process: calling it again does nothing. */
	@Synchronized
	fun start(context: Context, p: Prefs) {
		if (::app.isInitialized) return
		prefs = p
		app = context.applicationContext
		rebuild(firstTime = true)
	}

	fun onRebuilt(l: () -> Unit) {
		synchronized(listeners) { listeners.add(l) }
	}

	/** Takes away what [onRebuilt] added (a closed screen would stay in memory through it). */
	fun offRebuilt(l: () -> Unit) {
		synchronized(listeners) { listeners.remove(l) }
	}

	/** Loads the lists again (after an update or a change in Settings) in the background. */
	fun rebuild(firstTime: Boolean = false, downloadMissing: Boolean = false) {
		worker.execute {
			if (!firstTime) {
				load(downloadMissing)
				return@execute
			}
			// The blocker from last time is ready at once. What there is to renew waits until you have your first page.
			val ready = try {
				FilterLists.ready(app, prefs)
			} catch (t: Throwable) {
				null
			}
			if (ready != null) use(ready.engine) else load()
			val due = prefs.bool(Prefs.KEY_LISTS_AUTO) && FilterLists.dueForUpdate(prefs)
			if (due) worker.schedule({ updateLists(null) }, 90, TimeUnit.SECONDS)
			else if (ready != null && !ready.fresh) worker.schedule({ load() }, 45, TimeUnit.SECONDS)
		}
	}

	private fun use(e: FilterEngine) {
		engine = e
		genericJson = JSONArray(e.genericSelectors()).toString()
		generation++
		ready.countDown()
		synchronized(listeners) { listeners.toList() }.forEach { it() }
	}

	/** Work that nobody waits for: the page you look at goes first. */
	private inline fun <T> quietly(work: () -> T): T {
		val quiet = engine != null
		if (quiet) android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
		try {
			return work()
		} finally {
			if (quiet) android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT)
		}
	}

	/** On the worker: builds the engine, then tells the tabs (also the first time: a tab opened before has a script without the lists). */
	private fun load(downloadMissing: Boolean = false) {
		val e = try {
			quietly {
				if (downloadMissing) FilterLists.update(app, prefs, missingOnly = true)
				FilterLists.build(app, prefs)
			}
		} catch (t: Throwable) {
			engine ?: FilterEngine().also { it.finish() }
		}
		use(e)
	}

	/** Downloads new copies of the lists, then rebuilds. [done] gets (lists updated, errors) when the new lists are in use. */
	fun updateLists(done: ((Int, List<String>) -> Unit)?) {
		worker.execute {
			val (ok, errors) = try {
				quietly { FilterLists.update(app, prefs) }
			} catch (t: Throwable) {
				Pair(0, listOf(t.message ?: "failed"))
			}
			if (ok > 0) load()
			done?.invoke(ok, errors)
		}
	}

	/** Until when requests wait for the lists (System.nanoTime); set by the first one that has to wait. */
	private var waitUntil: Long? = null

	/** While the lists load: requests wait 4 seconds together, not each. A page asks for its files one after the other. */
	private fun waitReady(): FilterEngine? {
		engine?.let { return it }
		val until = synchronized(ready) { waitUntil ?: (System.nanoTime() + 4_000_000_000L).also { waitUntil = it } }
		ready.await(until - System.nanoTime(), TimeUnit.NANOSECONDS)
		return engine
	}

	fun isOn(pageHost: String?): Boolean = ::prefs.isInitialized && prefs.bool(Prefs.KEY_ADBLOCK) && !prefs.allowlisted(pageHost)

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

	/**
	 * What the page script needs to hide things on [host]. [path]: the rest of the page's address. [all]: also the
	 * selectors for every site, for a script that was made before the lists were ready.
	 */
	fun cosmeticJson(host: String, path: String = "/", all: Boolean = false): JSONObject {
		val out = JSONObject()
		if (!isOn(host)) return out.put("off", true)
		// The page doesn't wait for this answer, and "off" would be for as long as it is open: rather late than off.
		if (engine == null) ready.await(20, TimeUnit.SECONDS)
		val e = engine ?: return out.put("off", true)
		val c = e.cosmetic(host, path)
		if (all) out.put("all", JSONArray(e.genericSelectors()))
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
