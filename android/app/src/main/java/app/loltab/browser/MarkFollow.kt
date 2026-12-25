package app.loltab.browser

/** A bookmark or folder in one of your browsers, as its add-on sent it. [id] is the browser's own and stays the same. */
class Node(val id: String, val title: String, val url: String, val inside: List<Node>?)

/** What Loltab knows of one browser since the last time: which of ours each of its bookmarks is, and how it looked then. */
class Follow(val id: String, var name: String) {
	/** [mark]: ours ("" or one that is gone: taken away here, so it stays away). [title] and [url] as numbers, to see changes. */
	class Link(val mark: String, val title: Int, val url: Int, val parent: String, val at: Int)

	/** The version (the server's time) that was taken in last. */
	var saved = 0L
	val links = LinkedHashMap<String, Link>()
}

/**
 * Takes a browser's changes into your bookmarks. Only what changed in the browser since the last time is changed here: a
 * name, a place or a folder you gave a bookmark in Loltab stays, and what you took away here doesn't come back.
 */
class MarkFollower(private val marks: Marks, private val f: Follow, private val others: Collection<Follow>) {
	private val old = HashMap(f.links)
	private val now = HashSet<String>()
	private val linked = HashSet<String>()
	private var changed = false

	/** True when your bookmarks changed. [other]: what the browser has beside its bookmarks bar. */
	fun take(bar: List<Node>, other: List<Node>): Boolean {
		for (l in old.values) linked.add(l.mark)
		level(BAR, if (other.isEmpty()) bar else bar + Node(OTHER, "Other bookmarks", "", other))
		leave()
		return changed
	}

	/** Our folder for one of the browser's; null: it is gone here. */
	private fun folderOf(parent: String): String? = if (parent == BAR) "" else f.links[parent]?.mark?.takeIf { marks.byId(it)?.isFolder == true }

	private fun level(parent: String, nodes: List<Node>) {
		val here = folderOf(parent)
		for (n in nodes) now.add(n.id)
		// What you have already at the same place is that bookmark (the first time, or after a file brought them).
		if (here != null) {
			val free = marks.inside(here).filter { it.id !in linked }.toMutableList()
			if (free.isNotEmpty()) for ((i, n) in nodes.withIndex()) {
				if (n.id in f.links) continue
				val m = free.firstOrNull { if (n.inside != null) it.isFolder && it.title.equals(n.title, ignoreCase = true) else it.url == n.url } ?: continue
				free.remove(m)
				link(n, m.id, parent, i)
			}
			order(parent, here, nodes)
		}
		for ((i, n) in nodes.withIndex()) {
			val was = old[n.id]
			if (was == null) {
				if (n.id in f.links) continue
				if (here == null) {
					link(n, "", parent, i) // new, in a folder that you took away here
					continue
				}
				val m = if (n.inside != null) marks.addFolder(n.title, here) else marks.add(n.title, n.url, here)
				link(n, m.id, parent, i)
				if (n.id != OTHER) place(m.id, here, nodes, i) // (that one is last on the bar, as in the browser)
				changed = true
				continue
			}
			val m = marks.byId(was.mark)
			if (m != null) {
				// (Loltab 1.0.20 and older noted the site's address for one without a name: nothing changed in the browser then)
				val same = was.title == n.title.hashCode() || n.title.isEmpty() && was.title == Marks.nameOf(n.url).hashCode()
				if (!same && marks.rename(m.id, n.title)) changed = true
				if (n.inside == null && was.url != n.url.hashCode() && marks.setUrl(m.id, n.url)) changed = true
			}
			link(n, was.mark, parent, i)
			if (m != null && was.parent != parent && here != null) {
				if (m.folder == here || marks.put(m.id, here)) {
					place(m.id, here, nodes, i)
					changed = true
				}
			}
		}
		for (n in nodes) if (n.inside != null) level(n.id, n.inside)
	}

	private fun link(n: Node, mark: String, parent: String, at: Int) {
		f.links[n.id] = Follow.Link(mark, n.title.hashCode(), n.url.hashCode(), parent, at)
		linked.add(mark)
	}

	/** Beside its neighbour in the browser: after the nearest one before it, else before the nearest one after it. */
	private fun place(id: String, here: String, nodes: List<Node>, at: Int) {
		fun ours(i: Int): String? = f.links[nodes[i].id]?.mark?.takeIf { it != id && marks.byId(it)?.folder == here }
		for (i in at - 1 downTo 0) ours(i)?.let { return marks.placeBeside(id, it, after = true) }
		for (i in at + 1 until nodes.size) ours(i)?.let { return marks.placeBeside(id, it, after = false) }
	}

	/** The browser put them in another order: ours take that order, in the places they have among the rest. */
	private fun order(parent: String, here: String, nodes: List<Node>) {
		val same = nodes.filter { n -> old[n.id]?.let { it.parent == parent && marks.byId(it.mark)?.folder == here } == true }
		if (same.size < 2 || same.map { old.getValue(it.id).at }.zipWithNext().all { (a, b) -> a < b }) return
		if (marks.reorder(same.map { old.getValue(it.id).mark })) changed = true
	}

	/** What the browser doesn't have any more goes here too, unless another of your browsers has it. */
	private fun leave() {
		val gone = old.keys.filter { it !in now }
		// Nearly all of them at once: rather a browser that was reset than you. They stay.
		if (gone.size > 20 && gone.size * 2 > old.size) return
		val folders = ArrayList<String>()
		for (id in gone) {
			f.links.remove(id)
			val m = marks.byId(old.getValue(id).mark) ?: continue
			if (others.any { o -> o !== f && o.links.values.any { it.mark == m.id } }) continue
			if (m.isFolder) folders.add(m.id) else {
				marks.remove(m.id)
				changed = true
			}
		}
		// A folder goes when nothing of yours is left in it; the inner ones first.
		for (id in folders.sortedByDescending { marks.path(it).size }) if (marks.inside(id).isEmpty() && marks.remove(id)) changed = true
	}

	companion object {
		private const val BAR = ""
		private const val OTHER = "+"
	}
}
