package app.loltab.browser

import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * The bookmarks file that Edge, Chrome, Firefox and Safari export (all the same old format), or the download from Google
 * (a ZIP with that file in it). Nothing of Android in it: the unit tests run it.
 */
object BookmarkFile {
	/** A bookmark, or a folder ([inside] is not null then). [icon]: the picture the file has for it, as it stands there. */
	class Item(val title: String, val url: String, val icon: String, val inside: MutableList<Item>?, val bar: Boolean = false)

	/** What came in: how it should lie in Loltab. */
	class Found(val items: List<Item>) {
		val count: Int = count(items)

		private fun count(l: List<Item>): Int = l.sumOf { if (it.inside != null) count(it.inside) else 1 }
	}

	private const val MAX_TEXT = 40 * 1024 * 1024
	const val MAX_ITEMS = 20_000

	/** Reads [f]; null when there are no bookmarks in it. */
	fun read(f: File): Found? {
		val head = ByteArray(4)
		f.inputStream().use { it.read(head) }
		val text = if (head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()) fromZip(f) else f.inputStream().use { textOf(it) }
		return text?.let { parse(it) }
	}

	/** The bookmarks file in Google's ZIP, whatever it is called in your language. */
	private fun fromZip(f: File): String? = ZipFile(f).use { zip ->
		for (e in zip.entries()) {
			if (e.isDirectory || !e.name.endsWith(".html", ignoreCase = true)) continue
			val text = zip.getInputStream(e).use { textOf(it) }
			if (text != null && looksRight(text)) return@use text
		}
		null
	}

	private fun textOf(input: InputStream): String? {
		val out = java.io.ByteArrayOutputStream()
		val buf = ByteArray(32 * 1024)
		while (true) {
			val n = input.read(buf)
			if (n < 0) break
			out.write(buf, 0, n)
			if (out.size() > MAX_TEXT) return null
		}
		return out.toString("UTF-8")
	}

	private fun looksRight(text: String): Boolean = text.take(4000).contains("NETSCAPE-Bookmark-file", ignoreCase = true)

	fun parse(text: String): Found? {
		if (!looksRight(text)) return null
		val top = ArrayList<Item>()
		val open = ArrayList<MutableList<Item>>()
		open.add(top)
		var waiting: Item? = null // a folder's name was read; its list comes next
		var lists = 0
		var n = 0
		var i = 0
		while (true) {
			i = text.indexOf('<', i)
			if (i < 0 || i + 1 >= text.length) break
			val end = text.indexOf('>', i)
			if (end < 0) break
			val tag = text.substring(i + 1, minOf(end, i + 12)).trimStart().lowercase()
			when {
				tag == "dl" || tag.startsWith("dl ") -> {
					lists++
					val w = waiting
					waiting = null
					// the first list is the file itself
					if (lists > 1) open.add(w?.inside ?: open.last())
				}
				tag.startsWith("/dl") -> if (open.size > 1) open.removeAt(open.size - 1)
				tag.startsWith("h3") || tag.startsWith("a ") -> {
					val folder = tag.startsWith("h3")
					val close = text.indexOf(if (folder) "</h3" else "</a", end, ignoreCase = true)
					if (close < 0) break
					val a = text.substring(i, end)
					val title = plain(text.substring(end + 1, close).replace(TAG, "")).trim().replace(SPACE, " ").take(200)
					if (folder) {
						val f = Item(title.ifEmpty { "Folder" }, "", "", ArrayList(), attribute(a, "PERSONAL_TOOLBAR_FOLDER").equals("true", ignoreCase = true))
						open.last().add(f)
						waiting = f
					} else {
						val url = plain(attribute(a, "HREF")).trim()
						// (javascript: and the browser's own pages don't work here)
						if ((url.startsWith("http://", true) || url.startsWith("https://", true)) && url.length < 4000 && n < MAX_ITEMS) {
							n++
							open.last().add(Item(title, url, attribute(a, "ICON").takeIf { it.startsWith("data:image/") && it.length < 60_000 }.orEmpty(), null))
						}
					}
					i = close
					continue
				}
			}
			i = end + 1
		}
		if (n == 0) return null
		return Found(arrange(top.mapNotNull { trim(it) }))
	}

	/** Without the folders that have nothing in them. */
	private fun trim(x: Item): Item? {
		val l = x.inside ?: return x
		val kept = l.mapNotNull { trim(it) }
		return if (kept.isEmpty()) null else Item(x.title, "", "", ArrayList(kept), x.bar)
	}

	/** What was on the bookmarks bar comes on Loltab's; the rest into the folder it has in those browsers. */
	private fun arrange(top: List<Item>): List<Item> {
		val bar = top.firstOrNull { it.bar } ?: return top
		val rest = top.filter { it !== bar }
		val out = ArrayList(bar.inside.orEmpty())
		if (rest.isNotEmpty()) out.add(rest.singleOrNull()?.takeIf { it.inside != null } ?: Item("Other bookmarks", "", "", ArrayList(rest)))
		return out
	}

	private fun attribute(tag: String, name: String): String {
		var i = 0
		while (true) {
			i = tag.indexOf(name, i, ignoreCase = true)
			if (i < 0) return ""
			val v = i + name.length
			if (tag[i - 1].isWhitespace() && tag.startsWith("=\"", v)) {
				val e = tag.indexOf('"', v + 2)
				return if (e < 0) "" else tag.substring(v + 2, e)
			}
			i = v
		}
	}

	private val TAG = Regex("<[^>]*>")
	private val SPACE = Regex("\\s+")
	private val ENTITY = Regex("&(#x[0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z]{2,6});")

	private fun plain(s: String): String = if ('&' !in s) s else ENTITY.replace(s) { m ->
		val e = m.groupValues[1]
		when {
			e.startsWith("#x") || e.startsWith("#X") -> char(e.substring(2).toInt(16))
			e.startsWith("#") -> char(e.substring(1).toInt())
			else -> when (e.lowercase()) {
				"amp" -> "&"
				"lt" -> "<"
				"gt" -> ">"
				"quot" -> "\""
				"apos" -> "'"
				"nbsp" -> " "
				else -> m.value
			}
		}
	}

	private fun char(code: Int): String = if (code in 1..0x10FFFF && code !in 0xD800..0xDFFF) String(Character.toChars(code)) else ""
}
