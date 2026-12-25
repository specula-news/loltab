package app.loltab.browser

/**
 * A bookmark, or a folder of them ([url] is empty then). [folder]: the id of the folder it lies in, "" = the bookmarks bar
 * itself. [title] is "" for a bookmark without a name: only its icon shows on the bar, as in Chrome and Edge.
 */
class Mark(val id: String, val title: String, val url: String, val folder: String) {
	val isFolder: Boolean get() = url.isEmpty()

	/** What to call it where there has to be a text: its name, else the site's address. */
	val name: String get() = title.ifEmpty { Marks.nameOf(url) }

	fun with(title: String = this.title, url: String = this.url, folder: String = this.folder) = Mark(id, title, url, folder)
}

/**
 * Your bookmarks and their folders, as one list: those in the same folder are in the order they have here. Nothing of
 * Android in it (the unit tests run it); [Store] keeps it in a file and lets one thread in at a time.
 */
class Marks {
	private val list = ArrayList<Mark>()
	private var next = 1

	val all: List<Mark> get() = ArrayList(list)

	/** Bookmarks, folders not counted. */
	val count: Int get() = list.count { !it.isFolder }

	/** Everything at once. Whatever is wrong in it is put right: no id, the same id twice, a folder that isn't there or lies in itself. */
	fun load(items: List<Mark>) {
		list.clear()
		next = 1
		for (m in items) number(m.id)?.let { if (it >= next) next = it + 1 }
		val ids = HashSet<String>()
		for (m in items) {
			val id = if (m.id.isEmpty() || !ids.add(m.id)) newId().also { ids.add(it) } else m.id
			list.add(Mark(id, named(m.title, m.url), m.url.trim(), m.folder))
		}
		val folders = HashMap<String, Mark>()
		for (m in list) if (m.isFolder) folders[m.id] = m
		for (i in list.indices) {
			val m = list[i]
			if (m.folder.isEmpty()) continue
			if (m.folder in folders && !goesRound(m, folders)) continue
			list[i] = m.with(folder = "")
			if (m.isFolder) folders[m.id] = list[i]
		}
	}

	private fun goesRound(m: Mark, folders: Map<String, Mark>): Boolean {
		val seen = hashSetOf(m.id)
		var at = m.folder
		while (at.isNotEmpty()) {
			if (!seen.add(at)) return m.isFolder && at == m.id // (what lies in a circle of folders is right as soon as the circle is open)
			at = folders[at]?.folder ?: return false
		}
		return false
	}

	private fun newId() = "b" + next++

	/** No new bookmark gets one of these ids: they belong to ones that were taken away ([Follow]). */
	fun reserve(ids: Collection<String>) {
		for (id in ids) number(id)?.let { if (it >= next) next = it + 1 }
	}

	private fun number(id: String): Int? = if (id.startsWith("b")) id.substring(1).toIntOrNull() else null

	fun byId(id: String): Mark? = if (id.isEmpty()) null else list.firstOrNull { it.id == id }

	fun byUrl(url: String): Mark? = if (url.isEmpty()) null else list.firstOrNull { it.url == url }

	/** What lies in [folder] ("" = the bookmarks bar), in order. */
	fun inside(folder: String): List<Mark> = list.filter { it.folder == folder }

	/** Every folder with how deep it lies, in the order they show. */
	fun folders(): List<Pair<Mark, Int>> {
		val out = ArrayList<Pair<Mark, Int>>()
		fun walk(folder: String, depth: Int) {
			for (m in list) if (m.isFolder && m.folder == folder) {
				out.add(m to depth)
				walk(m.id, depth + 1)
			}
		}
		walk("", 0)
		return out
	}

	/** The folders from the bar down to [folder], itself last. */
	fun path(folder: String): List<Mark> {
		val out = ArrayList<Mark>()
		var m = byId(folder)
		while (m != null) {
			out.add(0, m)
			m = byId(m.folder)
		}
		return out
	}

	/** Bookmarks in [folder] and in the folders in it. */
	fun countIn(folder: String): Int = inside(folder).sumOf { m -> if (m.isFolder) countIn(m.id) else 1 }

	fun add(title: String, url: String, folder: String = ""): Mark {
		val m = Mark(newId(), named(title, url), url.trim(), if (byId(folder)?.isFolder == true) folder else "")
		list.add(m)
		return m
	}

	fun addFolder(title: String, folder: String = ""): Mark = add(title.trim().ifEmpty { "New folder" }, "", folder)

	/** "" takes a bookmark's name away (only its icon then); a folder keeps one. */
	fun rename(id: String, title: String): Boolean = (title.isNotBlank() || byId(id)?.isFolder == false) && change(id) { it.with(title = title.trim()) }

	fun setUrl(id: String, url: String): Boolean = url.isNotBlank() && byId(id)?.isFolder == false && change(id) { it.with(url = url.trim()) }

	private fun change(id: String, how: (Mark) -> Mark): Boolean {
		val i = list.indexOfFirst { it.id == id }
		if (i < 0) return false
		list[i] = how(list[i])
		return true
	}

	/** [by] places on among its neighbours (as far as there are any); false = it stays where it is. */
	fun move(id: String, by: Int): Boolean {
		val m = byId(id) ?: return false
		val near = inside(m.folder)
		val from = near.indexOfFirst { it.id == id }
		val to = (from + by).coerceIn(0, near.size - 1)
		if (to == from) return false
		val other = near[to]
		list.remove(m)
		list.add(list.indexOf(other) + if (to > from) 1 else 0, m)
		return true
	}

	/** Right after (or before) [other], when both lie in the same folder. */
	fun placeBeside(id: String, other: String, after: Boolean) {
		val m = byId(id) ?: return
		val o = byId(other) ?: return
		if (m === o || m.folder != o.folder) return
		list.remove(m)
		list.add(list.indexOf(o) + if (after) 1 else 0, m)
	}

	/** Puts [ids] in this order, in the places that they have now; false = they were already. */
	fun reorder(ids: List<String>): Boolean {
		val set = ids.toHashSet()
		val at = list.indices.filter { list[it].id in set }
		if (at.size != ids.size || at.map { list[it].id } == ids) return false
		val byId = list.filter { it.id in set }.associateBy { it.id }
		for ((n, i) in at.withIndex()) list[i] = byId.getValue(ids[n])
		return true
	}

	/** Into another folder, last there. Not into itself or a folder in it. */
	fun put(id: String, folder: String): Boolean {
		val m = byId(id) ?: return false
		if (m.folder == folder || folder.isNotEmpty() && byId(folder)?.isFolder != true) return false
		if (path(folder).any { it.id == id }) return false
		list.remove(m)
		list.add(m.with(folder = folder))
		return true
	}

	/** Takes away a bookmark, or a folder with all that's in it. */
	fun remove(id: String): Boolean {
		val m = byId(id) ?: return false
		val gone = hashSetOf(id)
		if (m.isFolder) {
			var more = true
			while (more) more = list.any { it.folder in gone && gone.add(it.id) }
		}
		return list.removeAll { it.id in gone }
	}

	/**
	 * A plain list without folders, from a Loltab that didn't have them yet: bookmarks it doesn't have go, new ones come
	 * last, names follow it, and what lies in a folder here stays there.
	 */
	fun takePlain(items: List<Pair<String, String>>) {
		val names = LinkedHashMap<String, String>()
		for ((title, url) in items) if (url.isNotBlank() && url !in names) names[url] = if (title == nameOf(url)) "" else title
		if (list.none { it.isFolder }) {
			load(names.map { (url, title) -> Mark(byUrl(url)?.id.orEmpty(), title, url, "") })
			return
		}
		list.removeAll { !it.isFolder && it.url !in names }
		for (i in list.indices) names[list[i].url]?.takeIf { it.isNotBlank() }?.let { list[i] = list[i].with(title = it) }
		for ((url, title) in names) if (byUrl(url) == null) add(title, url)
	}

	/**
	 * Bookmarks from a file ([BookmarkFile]): last on the bar, into the folders you have by the same name, and none twice.
	 * [instead]: in place of everything there is. Returns how many came in.
	 */
	fun take(items: List<BookmarkFile.Item>, instead: Boolean): Int {
		if (instead) list.clear()
		val urls = HashSet<String>()
		for (m in list) if (!m.isFolder) urls.add(m.url)
		var n = 0
		fun into(folder: String, l: List<BookmarkFile.Item>) {
			for (x in l) {
				if (x.inside != null) {
					val there = list.firstOrNull { it.isFolder && it.folder == folder && it.title.equals(x.title, ignoreCase = true) }
					val new = there ?: addFolder(x.title, folder)
					val before = n
					into(new.id, x.inside)
					if (there == null && n == before) remove(new.id) // (you had all that's in it)
				} else if (urls.add(x.url)) {
					list.add(Mark(newId(), named(x.title, x.url), x.url, folder))
					n++
				}
			}
		}
		into("", items)
		return n
	}

	companion object {
		/** A folder always has a name, a bookmark may be without. */
		private fun named(title: String, url: String): String = title.trim().ifEmpty { if (url.isBlank()) nameOf(url) else "" }

		/** "www.svtplay.se/…" → "svtplay.se" */
		fun nameOf(url: String): String =
			if (url.isBlank()) "Folder" else url.substringAfter("://").substringBefore('/').substringBefore('?').removePrefix("www.").ifEmpty { url }
	}
}
