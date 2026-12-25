package app.loltab.browser

import java.net.URI

/** Where a site has its icon: /favicon.ico, or what its first page says. Nothing of Android in it (the unit tests run it). */
object SiteIcon {
	private const val MOST = 300 * 1024
	private val LINK = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
	private val ATTRIBUTE = Regex("([a-zA-Z-]+)\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s>]+)")

	/**
	 * Gets the icons of [host], best guess first, and gives each to [good] until that says it is good enough.
	 * [get]: address, most bytes, whether the rest may be cut off.
	 */
	fun look(host: String, get: (String, Int, Boolean) -> Pair<String, ByteArray>?, good: (ByteArray) -> Boolean) {
		var trouble: Exception? = null
		fun small(url: String, cut: Boolean): Pair<String, ByteArray>? = try {
			get(url, MOST, cut)
		} catch (e: Exception) {
			trouble = e
			null
		}
		small("https://$host/favicon.ico", false)?.let { if (good(it.second)) return }
		val page = small("https://$host/", true)
		if (page != null) for (url in links(String(page.second, Charsets.UTF_8), page.first).take(4)) {
			small(url, false)?.let { if (good(it.second)) return }
		}
		trouble?.let { throw it }
	}

	/** The icons that a page names, the ones that fit a small picture best first. */
	fun links(html: String, page: String): List<String> {
		val found = ArrayList<Pair<Int, String>>()
		for (tag in LINK.findAll(html)) {
			val a = HashMap<String, String>()
			for (m in ATTRIBUTE.findAll(tag.value)) a.getOrPut(m.groupValues[1].lowercase()) { m.groupValues[2].trim('"', '\'').replace("&amp;", "&").trim() }
			val rel = a["rel"].orEmpty().lowercase().split(' ')
			val touch = rel.any { it.startsWith("apple-touch-icon") }
			if ("icon" !in rel && !touch) continue
			val href = a["href"].orEmpty()
			// (Android can't draw SVG, and a "mask" is only a shape)
			if (href.isEmpty() || href.startsWith("data:") || a["type"].orEmpty().contains("svg") || href.substringBefore('?').endsWith(".svg", ignoreCase = true)) continue
			val url = try {
				URI(page).resolve(href.replace(" ", "%20")).toString()
			} catch (e: Exception) {
				continue
			}
			if (!url.startsWith("https://")) continue
			val size = a["sizes"].orEmpty().lowercase().split(' ').mapNotNull { it.substringBefore('x').toIntOrNull() }.maxOrNull() ?: if (touch) 180 else 0
			// 64 is how large they are kept: that or a little more is best, then what is larger, then what is smaller
			found.add((if (size == 0) 1500 else if (size >= 64) size else 2000 - size) to url)
		}
		return found.sortedBy { it.first }.map { it.second }.distinct()
	}
}
