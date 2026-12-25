package app.loltab.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** History, your bookmarks ([Marks]: the bookmarks bar, Home's tiles) and site icons, kept as small files in Loltab's storage. */
object Store {
	private const val MAX_HISTORY = 2000
	private val io = Executors.newSingleThreadExecutor()
	private lateinit var dir: File
	private val history = ArrayList<JSONObject>() // newest first: {url, title, time}
	private val marks = Marks()
	@Volatile
	private var historySavePending = false

	/** Told after any change to the bookmarks (Li'Server keeps them when your settings are kept there). */
	@Volatile
	var onFavoritesChanged: (() -> Unit)? = null

	fun init(context: Context) {
		dir = context.filesDir
		File(dir, "icons").mkdirs()
		synchronized(history) {
			try {
				val a = JSONArray(File(dir, "history.json").readText())
				for (i in 0 until a.length()) a.optJSONObject(i)?.let { history.add(it) }
			} catch (e: Exception) {
				// no history yet
			}
		}
		marks.load(
			try {
				marksOf(JSONArray(File(dir, "favorites.json").readText()))
			} catch (e: Exception) {
				defaultFavorites()
			}
		)
		try {
			follows = followsOf(JSONObject(File(dir, "browsers.json").readText()))
		} catch (e: Exception) {
			// no browser yet
		}
		for (f in follows.values) marks.reserve(f.links.values.map { it.mark })
	}

	private fun defaultFavorites(): List<Mark> = listOf(
		"YouTube" to "https://www.youtube.com/",
		"Google" to "https://www.google.com/",
		"Wikipedia" to "https://www.wikipedia.org/",
		"Reddit" to "https://www.reddit.com/",
		"SVT Play" to "https://www.svtplay.se/",
		"GitHub" to "https://github.com/",
	).map { (t, u) -> Mark("", t, u, "") }

	// ── History ──────────────────────────────────────────────────────────────────────────────
	fun addHistory(url: String, title: String?) {
		if (!url.startsWith("http")) return
		synchronized(history) {
			val now = System.currentTimeMillis()
			val first = history.firstOrNull()
			if (first != null && first.optString("url") == url) {
				first.put("time", now)
				if (!title.isNullOrBlank()) first.put("title", title)
			} else {
				history.add(0, JSONObject().put("url", url).put("title", title ?: "").put("time", now))
				while (history.size > MAX_HISTORY) history.removeAt(history.size - 1)
			}
		}
		saveHistorySoon()
	}

	fun updateTitle(url: String, title: String) {
		synchronized(history) {
			history.firstOrNull { it.optString("url") == url }?.put("title", title)
		}
		saveHistorySoon()
	}

	fun historyJson(query: String?, limit: Int = 300): JSONArray {
		val q = query?.trim()?.lowercase().orEmpty()
		val out = JSONArray()
		synchronized(history) {
			for (h in history) {
				if (q.isNotEmpty() && !h.optString("url").lowercase().contains(q) && !h.optString("title").lowercase().contains(q)) continue
				out.put(JSONObject(h.toString()))
				if (out.length() >= limit) break
			}
		}
		return out
	}

	/** The newest entries, title and address, for Home (it asks each time it shows; [historyJson] copies every entry). */
	fun recent(limit: Int): List<Pair<String, String>> = synchronized(history) {
		history.take(limit).map { it.optString("title") to it.optString("url") }
	}

	fun removeHistory(url: String) {
		removeHistoryWhere { it == url }
	}

	/** Takes away every entry whose address [match] says yes to. */
	fun removeHistoryWhere(match: (String) -> Boolean) {
		synchronized(history) { history.removeAll { match(it.optString("url")) } }
		ForHome.forget(match)
		saveHistorySoon()
	}

	fun clearHistory() {
		synchronized(history) { history.clear() }
		ForHome.forget { true }
		saveHistorySoon()
	}

	/** Address bar suggestions: favorites and history entries that contain [text]. */
	fun suggest(text: String, limit: Int): List<Pair<String, String>> {
		val q = text.trim().lowercase()
		if (q.isEmpty()) return emptyList()
		val out = LinkedHashMap<String, String>()
		synchronized(this) {
			for (m in marks.all) {
				if (out.size >= limit) break
				if (!m.isFolder && (m.url.lowercase().contains(q) || m.title.lowercase().contains(q))) out[m.url] = m.name
			}
		}
		synchronized(history) {
			for (h in history) {
				if (out.size >= limit) break
				val u = h.optString("url")
				val bare = u.substringAfter("://").removePrefix("www.").lowercase()
				if (bare.startsWith(q) || h.optString("title").lowercase().contains(q) || u.lowercase().contains(q)) {
					if (!out.containsKey(u)) out[u] = h.optString("title")
				}
			}
		}
		return out.entries.take(limit).map { it.key to it.value }
	}

	private fun saveHistorySoon() {
		if (historySavePending) return
		historySavePending = true
		io.execute {
			try {
				Thread.sleep(1500)
			} catch (e: InterruptedException) {
				// save now
			}
			historySavePending = false
			val text = synchronized(history) { JSONArray(history).toString() }
			writeFile("history.json", text)
		}
	}

	// ── Bookmarks ────────────────────────────────────────────────────────────────────────────
	/** What lies in [folder] ("" = the bookmarks bar), in order. */
	fun marks(folder: String = ""): List<Mark> = synchronized(this) { marks.inside(folder) }

	fun mark(id: String): Mark? = synchronized(this) { marks.byId(id) }

	fun markOf(url: String): Mark? = synchronized(this) { marks.byUrl(url) }

	/** Every folder with how deep it lies. */
	fun folders(): List<Pair<Mark, Int>> = synchronized(this) { marks.folders() }

	/** The folders from the bar down to [folder]. */
	fun folderPath(folder: String): List<Mark> = synchronized(this) { marks.path(folder) }

	/** Bookmarks in all, or in [folder] and the folders in it. */
	fun markCount(folder: String? = null): Int = synchronized(this) { if (folder == null) marks.count else marks.countIn(folder) }

	fun isFavorite(url: String): Boolean = markOf(url) != null

	/** The bookmark with this address, made when there is none yet. */
	fun addFavorite(title: String, url: String, folder: String = ""): Mark = synchronized(this) {
		marks.byUrl(url) ?: marks.add(title, url, folder).also { saveMarks() }
	}

	fun addFolder(title: String, folder: String = ""): Mark = synchronized(this) { marks.addFolder(title, folder).also { saveMarks() } }

	fun removeMark(id: String) = change { marks.remove(id) }

	fun renameMark(id: String, title: String) = change { marks.rename(id, title) }

	fun setMarkUrl(id: String, url: String) = change { marks.setUrl(id, url) }

	/** [by] places on among its neighbours; false = there was no room that way. */
	fun moveMark(id: String, by: Int): Boolean = change { marks.move(id, by) }

	/** Into another folder ("" = the bookmarks bar); false = that can't be. */
	fun putMark(id: String, folder: String): Boolean = change { marks.put(id, folder) }

	private fun change(what: () -> Boolean): Boolean = synchronized(this) { what().also { if (it) saveMarks() } }

	private fun marksOf(a: JSONArray): List<Mark> {
		val out = ArrayList<Mark>()
		for (i in 0 until a.length()) {
			val o = a.optJSONObject(i) ?: continue
			val url = o.optString("url")
			if (url.isNotEmpty() && !url.startsWith("http://") && !url.startsWith("https://")) continue
			if (url.isEmpty() && o.optString("title").isBlank()) continue
			// Loltab 1.0.20 and older put the site's address where a bookmark has no name ("named": it really is called that)
			val title = o.optString("title").let { if (url.isNotEmpty() && it == Marks.nameOf(url) && !o.optBoolean("named")) "" else it }
			out.add(Mark(o.optString("id"), title, url, o.optString("folder")))
		}
		return out
	}

	/** All of them with their folders and order, for Li'Server and the file. */
	fun marksJson(): JSONArray = synchronized(this) {
		val out = JSONArray()
		for (m in marks.all) {
			val o = JSONObject().put("id", m.id).put("title", m.title)
			if (!m.isFolder) {
				o.put("url", m.url)
				if (m.title == Marks.nameOf(m.url)) o.put("named", true)
			}
			if (m.folder.isNotEmpty()) o.put("folder", m.folder)
			out.put(o)
		}
		out
	}

	/** Name and address only, no folders: what Loltab 1.0.16 and older understand. */
	fun plainMarksJson(): JSONArray = synchronized(this) {
		val out = JSONArray()
		for (m in marks.all) if (!m.isFolder) out.put(JSONObject().put("title", m.title).put("url", m.url))
		out
	}

	/** All bookmarks at once (from Li'Server), with their folders, and which is which in your browsers ([browsers]; null: an older Loltab saved them). */
	fun replaceMarks(a: JSONArray, browsers: JSONObject?) {
		val items = marksOf(a)
		synchronized(this) {
			marks.load(items)
			if (browsers != null) follows = followsOf(browsers)
			for (f in follows.values) marks.reserve(f.links.values.map { it.mark })
			saveMarks()
		}
	}

	/** All bookmarks at once from an older Loltab: name and address, without folders. */
	fun takePlainMarks(list: List<Pair<String, String>>) {
		synchronized(this) {
			marks.takePlain(list)
			saveMarks()
		}
	}

	// ── Your browsers' bookmarks (Li'Server's add-on for Edge and Chrome) ─────────────────────
	private var follows = LinkedHashMap<String, Follow>()

	/** Names of the browsers whose bookmarks come here. */
	fun browserNames(): List<String> = synchronized(this) { follows.values.map { it.name } }

	/** "id:version,...": what is here already, so that only newer ones are sent. */
	fun browsersHave(): String = synchronized(this) { follows.values.joinToString(",") { it.id + ":" + it.saved } }

	/** What Li'Server has of your browsers: their changes into your bookmarks. Returns the browsers that are new here, with how many bookmarks. */
	fun takeBrowsers(a: JSONArray): List<Pair<String, Int>> {
		val new = ArrayList<Pair<String, Int>>()
		var changed = false
		synchronized(this) {
			val there = HashSet<String>()
			for (i in 0 until a.length()) {
				val b = a.optJSONObject(i) ?: continue
				val id = b.optString("id")
				if (id.isEmpty()) continue
				there.add(id)
				val bar = b.optJSONArray("bar") ?: continue
				val f = follows[id] ?: Follow(id, b.optString("name")).also { new.add(it.name to b.optInt("count")) }
				follows[id] = f
				f.name = b.optString("name")
				if (MarkFollower(marks, f, follows.values).take(nodesOf(bar), nodesOf(b.optJSONArray("other") ?: JSONArray()))) changed = true
				f.saved = b.optLong("saved")
				changed = true
			}
			// Removed on the page: its bookmarks stay, as yours.
			if (follows.keys.retainAll(there)) changed = true
			if (changed) saveMarks()
		}
		return new
	}

	private fun nodesOf(a: JSONArray): List<Node> {
		val out = ArrayList<Node>()
		for (i in 0 until a.length()) {
			val o = a.optJSONObject(i) ?: continue
			val url = o.optString("u")
			val inside = o.optJSONArray("c")?.let { nodesOf(it) }
			if (inside == null && url.isEmpty()) continue
			out.add(Node(o.optString("i"), o.optString("t").ifBlank { if (inside == null) "" else "Folder" }, url, inside))
		}
		return out
	}

	/** Which of your bookmarks is which in each browser: goes with them to your other TVs. */
	fun followsJson(): JSONObject = synchronized(this) {
		val out = JSONObject()
		for (f in follows.values) {
			val links = JSONObject()
			for ((n, l) in f.links) links.put(n, JSONArray().put(l.mark).put(l.title).put(l.url).put(l.parent).put(l.at))
			out.put(f.id, JSONObject().put("name", f.name).put("saved", f.saved).put("links", links))
		}
		out
	}

	private fun followsOf(o: JSONObject): LinkedHashMap<String, Follow> {
		val out = LinkedHashMap<String, Follow>()
		for (id in o.keys()) {
			val b = o.optJSONObject(id) ?: continue
			val links = b.optJSONObject("links") ?: continue
			val f = Follow(id, b.optString("name"))
			f.saved = b.optLong("saved")
			for (n in links.keys()) {
				val l = links.optJSONArray(n) ?: continue
				f.links[n] = Follow.Link(l.optString(0), l.optInt(1), l.optInt(2), l.optString(3), l.optInt(4))
			}
			out[id] = f
		}
		return out
	}

	/** Bookmarks from a file: with yours, or [instead] of them. Their pictures come along. Returns how many came in. */
	fun takeMarks(found: BookmarkFile.Found, instead: Boolean): Int {
		val n = synchronized(this) { marks.take(found.items, instead).also { if (it > 0 || instead) saveMarks() } }
		iconPool.execute {
			var left = 1500
			fun pictures(l: List<BookmarkFile.Item>) {
				for (x in l) {
					if (x.inside != null) pictures(x.inside)
					if (x.icon.isEmpty() || left <= 0) continue
					val host = Uri.parse(x.url).host.orEmpty()
					if (host.isEmpty() || iconFile(host).exists()) continue
					left--
					try {
						val bytes = Base64.decode(x.icon.substringAfter(','), Base64.DEFAULT)
						BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { saveIcon(host, it) }
					} catch (e: Exception) {
						// a letter then
					}
				}
			}
			pictures(found.items)
		}
		return n
	}

	private fun saveMarks() {
		val text = marksJson().toString()
		val browsers = followsJson().toString()
		io.execute {
			writeFile("favorites.json", text)
			writeFile("browsers.json", browsers)
		}
		onFavoritesChanged?.invoke()
	}

	// ── Site icons ───────────────────────────────────────────────────────────────────────────
	fun iconFile(host: String): File = File(File(dir, "icons"), safe(host) + ".png")

	private val icons = object : LinkedHashMap<String, Pair<Long, Bitmap>>(64, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, Bitmap>>?): Boolean = size > 60
	}

	/** The saved icon of [host], or null; read from the disk once, not each time Home shows. */
	fun icon(host: String): Bitmap? {
		if (host.isEmpty()) return null
		val f = iconFile(host)
		val time = f.lastModified()
		if (time == 0L) return null
		synchronized(icons) { icons[f.name]?.let { (t, b) -> if (t == time) return b } }
		val b = try {
			BitmapFactory.decodeFile(f.path)
		} catch (e: Exception) {
			null
		} ?: return null
		synchronized(icons) { icons[f.name] = Pair(time, b) }
		return b
	}

	fun saveIcon(host: String, icon: Bitmap) {
		if (host.isEmpty()) return
		val copy = try {
			Bitmap.createScaledBitmap(icon, 64, 64, true)
		} catch (e: Exception) {
			return
		}
		io.execute {
			try {
				val f = iconFile(host)
				val new = !f.exists()
				f.outputStream().use { copy.compress(Bitmap.CompressFormat.PNG, 100, it) }
				if (new) onNewIcon?.invoke()
			} catch (e: Exception) {
				// not important
			}
		}
	}

	/** Told (off the main thread) when a site has its first icon: the bookmarks bar shows it instead of a letter. */
	@Volatile
	var onNewIcon: (() -> Unit)? = null

	/** Sites asked for their icon since Loltab started. */
	private val asked = HashSet<String>()
	private val iconPool by lazy { Executors.newFixedThreadPool(2) }

	/**
	 * A bookmark of a site you haven't been to in Loltab has no icon yet: the site is asked for it once ([SiteIcon]), and
	 * again after a month when it had none.
	 */
	fun wantIcon(host: String) {
		if (host.isEmpty() || iconFile(host).exists()) return
		synchronized(asked) { if (!asked.add(host)) return }
		iconPool.execute {
			val none = File(iconFile(host).path.removeSuffix(".png") + ".none2")
			if (none.exists() && System.currentTimeMillis() - none.lastModified() < 30 * 86_400_000L) return@execute
			var best: Bitmap? = null
			try {
				SiteIcon.look(host, Net::small) { bytes ->
					val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
					if (b != null && b.width >= 8 && b.width > (best?.width ?: 0)) best = b
					(best?.width ?: 0) >= 32 // sharp enough: no need to look on
				}
			} catch (e: Exception) {
				if (best == null) return@execute // offline, or the site doesn't answer: next time
			}
			val b = best
			if (b != null) saveIcon(host, b) else try {
				none.writeText("")
			} catch (e: Exception) {
				// asked again next time
			}
		}
	}

	fun safe(host: String): String = host.lowercase().replace(Regex("[^a-z0-9.-]"), "_")

	private fun writeFile(name: String, text: String) {
		try {
			val tmp = File(dir, "$name.tmp")
			tmp.writeText(text)
			val f = File(dir, name)
			if (!tmp.renameTo(f)) {
				f.delete()
				tmp.renameTo(f)
			}
		} catch (e: Exception) {
			// storage full: keep it in memory
		}
	}

	fun clearIcons() {
		io.execute { File(dir, "icons").listFiles()?.forEach { it.delete() } }
	}
}
