package app.loltab.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** History, Home's tiles (favorites) and site icons, kept as small files in Loltab's storage. */
object Store {
	private const val MAX_HISTORY = 2000
	private val io = Executors.newSingleThreadExecutor()
	private lateinit var dir: File
	private val history = ArrayList<JSONObject>() // newest first: {url, title, time}
	private var favorites = JSONArray()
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
		favorites = try {
			JSONArray(File(dir, "favorites.json").readText())
		} catch (e: Exception) {
			defaultFavorites()
		}
	}

	private fun defaultFavorites(): JSONArray = JSONArray().apply {
		for ((t, u) in listOf(
			"YouTube" to "https://www.youtube.com/",
			"Google" to "https://www.google.com/",
			"Wikipedia" to "https://www.wikipedia.org/",
			"Reddit" to "https://www.reddit.com/",
			"SVT Play" to "https://www.svtplay.se/",
			"GitHub" to "https://github.com/",
		)) put(JSONObject().put("title", t).put("url", u))
	}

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
		saveHistorySoon()
	}

	fun clearHistory() {
		synchronized(history) { history.clear() }
		saveHistorySoon()
	}

	/** Address bar suggestions: favorites and history entries that contain [text]. */
	fun suggest(text: String, limit: Int): List<Pair<String, String>> {
		val q = text.trim().lowercase()
		if (q.isEmpty()) return emptyList()
		val out = LinkedHashMap<String, String>()
		val favs = favoritesJson()
		for (i in 0 until favs.length()) {
			val f = favs.optJSONObject(i) ?: continue
			val u = f.optString("url")
			if (u.lowercase().contains(q) || f.optString("title").lowercase().contains(q)) out[u] = f.optString("title")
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

	// ── Favorites (Home's tiles) ─────────────────────────────────────────────────────────────
	fun favoritesJson(): JSONArray = synchronized(this) { JSONArray(favorites.toString()) }

	fun isFavorite(url: String): Boolean = synchronized(this) {
		(0 until favorites.length()).any { favorites.optJSONObject(it)?.optString("url") == url }
	}

	fun addFavorite(title: String, url: String) {
		synchronized(this) {
			for (i in 0 until favorites.length()) if (favorites.optJSONObject(i)?.optString("url") == url) return
			favorites.put(JSONObject().put("title", title.ifBlank { url.substringAfter("://").substringBefore('/') }).put("url", url))
			saveFavorites()
		}
	}

	fun removeFavorite(url: String) {
		synchronized(this) {
			val out = JSONArray()
			for (i in 0 until favorites.length()) {
				val f = favorites.optJSONObject(i) ?: continue
				if (f.optString("url") != url) out.put(f)
			}
			favorites = out
			saveFavorites()
		}
	}

	fun renameFavorite(url: String, title: String) {
		synchronized(this) {
			for (i in 0 until favorites.length()) {
				val f = favorites.optJSONObject(i) ?: continue
				if (f.optString("url") == url && title.isNotBlank()) f.put("title", title.trim())
			}
			saveFavorites()
		}
	}

	/** Moves a tile one place left (-1) or right (+1). */
	fun moveFavorite(url: String, by: Int) {
		synchronized(this) {
			val list = ArrayList<JSONObject>()
			for (i in 0 until favorites.length()) favorites.optJSONObject(i)?.let { list.add(it) }
			val i = list.indexOfFirst { it.optString("url") == url }
			val j = i + by
			if (i < 0 || j < 0 || j >= list.size) return
			val t = list[i]
			list[i] = list[j]
			list[j] = t
			favorites = JSONArray(list)
			saveFavorites()
		}
	}

	/** All bookmarks at once (from Li'Server): name and address, in this order. */
	fun replaceFavorites(list: List<Pair<String, String>>) {
		synchronized(this) {
			val out = JSONArray()
			val seen = HashSet<String>()
			for ((title, url) in list) {
				if (!seen.add(url)) continue
				out.put(JSONObject().put("title", title.ifBlank { url.substringAfter("://").substringBefore('/') }).put("url", url))
			}
			favorites = out
			saveFavorites()
		}
	}

	private fun saveFavorites() {
		val text = favorites.toString()
		io.execute { writeFile("favorites.json", text) }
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
				iconFile(host).outputStream().use { copy.compress(Bitmap.CompressFormat.PNG, 100, it) }
			} catch (e: Exception) {
				// not important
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
