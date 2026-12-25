package app.loltab.browser

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A GitHub release asset (an APK). */
data class Asset(val name: String, val url: String, val size: Long)

/** The newest GitHub release of a repository. */
data class Release(val tag: String, val version: String, val notes: String, val assets: List<Asset>, val from: String = "GitHub")

/**
 * Loltab's own requests (not the pages'): SponsorBlock, filter list updates and GitHub release
 * lookups. Only the hosts Loltab needs are allowed (and the sites of your bookmarks, for their icon).
 */
object Net {
	private const val USER_AGENT = "Loltab"
	private val ALLOWED_HOSTS = setOf(
		"sponsor.ajay.app",
		"api.github.com",
		"github.com",
		"objects.githubusercontent.com",
		"release-assets.githubusercontent.com",
		"raw.githubusercontent.com",
		// filter lists
		"easylist.to",
		"easylist-downloads.adblockplus.org",
		"secure.fanboy.co.nz",
		"pgl.yoyo.org",
		"malware-filter.gitlab.io",
		"curbengh.github.io",
		"adguardteam.github.io",
		"ublockorigin.github.io",
		"ublockorigin.pages.dev",
	)

	/** Release files and release info: the hosts above, or the Li'Server that updates come from. */
	fun isUpdateAllowed(url: String): Boolean = isAllowed(url) || UpdateServer.isServerUrl(url)

	fun isAllowed(url: String): Boolean {
		return try {
			val u = URL(url)
			u.protocol == "https" && ALLOWED_HOSTS.contains(u.host.lowercase())
		} catch (e: Exception) {
			false
		}
	}

	private fun open(url: String, accept: String?, update: Boolean = false): HttpURLConnection {
		if (!(if (update) isUpdateAllowed(url) else isAllowed(url))) throw IOException("Address not allowed: $url")
		val c = URL(url).openConnection() as HttpURLConnection
		c.connectTimeout = 10_000
		c.readTimeout = 20_000
		c.instanceFollowRedirects = true
		c.setRequestProperty("User-Agent", USER_AGENT)
		if (accept != null) c.setRequestProperty("Accept", accept)
		return c
	}

	/** GET as text: returns (status, body). Bodies are capped at [maxBytes]. [update]: release info, Li'Server allowed too. */
	fun get(url: String, accept: String? = null, maxBytes: Int = 4 * 1024 * 1024, update: Boolean = false): Pair<Int, String> {
		val c = open(url, accept, update)
		try {
			val code = c.responseCode
			val stream = if (code in 200..299) c.inputStream else c.errorStream
			val body = stream?.use { input ->
				val out = ByteArrayOutputStream()
				val buf = ByteArray(16 * 1024)
				var total = 0
				while (true) {
					val n = input.read(buf)
					if (n < 0) break
					total += n
					if (total > maxBytes) throw IOException("Too big")
					out.write(buf, 0, n)
				}
				out.toString("UTF-8")
			} ?: ""
			return Pair(code, body)
		} finally {
			c.disconnect()
		}
	}

	/**
	 * Something small of a site (its icon, the top of its page), with the address it came from in the end; null when it has none.
	 * Longer than [most]: cut there with [cut], else null. No cookies, nothing about you.
	 */
	fun small(url: String, most: Int, cut: Boolean): Pair<String, ByteArray>? {
		val c = URL(url).openConnection() as HttpURLConnection
		c.connectTimeout = 6_000
		c.readTimeout = 6_000
		c.setRequestProperty("User-Agent", USER_AGENT)
		try {
			val code = c.responseCode
			if (code in 500..599) throw IOException("HTTP $code")
			if (code !in 200..299) return null
			return c.inputStream.use { input ->
				val out = ByteArrayOutputStream()
				val buf = ByteArray(8 * 1024)
				while (true) {
					val n = input.read(buf)
					if (n < 0) break
					out.write(buf, 0, n)
					if (out.size() > most) if (cut) break else return null
				}
				c.url.toString() to out.toByteArray()
			}
		} finally {
			c.disconnect()
		}
	}

	/** Downloads [url] into [target] (written next to it first, then moved into place). */
	fun download(url: String, target: File, maxBytes: Long = 20L * 1024 * 1024) {
		val c = open(url, null)
		val tmp = File(target.parentFile, target.name + ".part")
		try {
			val code = c.responseCode
			if (code !in 200..299) throw IOException("HTTP $code")
			var total = 0L
			c.inputStream.use { input ->
				tmp.outputStream().use { output ->
					val buf = ByteArray(32 * 1024)
					while (true) {
						val n = input.read(buf)
						if (n < 0) break
						total += n
						if (total > maxBytes) throw IOException("Too big")
						output.write(buf, 0, n)
					}
				}
			}
			if (!tmp.renameTo(target)) {
				target.delete()
				if (!tmp.renameTo(target)) throw IOException("Couldn't save ${target.name}")
			}
		} finally {
			tmp.delete()
			c.disconnect()
		}
	}

	/**
	 * The newest release of [repo] ("owner/name"), or null when there is none yet: from Li'Server first
	 * ([UpdateServer]), from GitHub (its backup) when Li'Server has none or can't be reached. "liserver/<project>" is
	 * only on Li'Server.
	 */
	fun latestRelease(repo: String): Release? {
		if (repo.startsWith("liserver/")) {
			val server = UpdateServer.base ?: throw IOException("Only your Li'Server has it, and no Li'Server is known here")
			val (code, body) = get("$server/releases/${repo.substringAfter('/')}/latest.json", update = true)
			return if (code in 200..299) parseRelease(body, "Li'Server") else null
		}
		UpdateServer.base?.let { server ->
			try {
				val (code, body) = get("$server/gh/repos/$repo/releases/latest", "application/vnd.github+json", update = true)
				if (code in 200..299) parseRelease(body, "Li'Server").takeIf { it.assets.isNotEmpty() }?.let { return it }
			} catch (e: Exception) {
				// Li'Server not reachable from here: GitHub has the same releases
			}
		}
		val (code, body) = get("https://api.github.com/repos/$repo/releases/latest", "application/vnd.github+json")
		if (code == 404) return null
		if (code !in 200..299) throw IOException("GitHub answered HTTP $code")
		return parseRelease(body, "GitHub")
	}

	private fun parseRelease(body: String, from: String): Release {
		val json = JSONObject(body)
		val tag = json.optString("tag_name")
		val list = ArrayList<Asset>()
		val assets = json.optJSONArray("assets")
		if (assets != null) {
			for (i in 0 until assets.length()) {
				val a = assets.optJSONObject(i) ?: continue
				list.add(Asset(a.optString("name"), a.optString("browser_download_url"), a.optLong("size", -1L)))
			}
		}
		val notes = json.optString("body").takeIf { it != "null" }.orEmpty()
		return Release(tag, tag.trimStart('v', 'V'), cleanNotes(notes), list, from)
	}

	/** Release notes without commit trailer lines. */
	private fun cleanNotes(body: String): String = body.lines()
		.filterNot { Regex("(?i)^\\s*(co-authored-by|claude-session):").containsMatchIn(it) }
		.joinToString("\n")
		.trim()

	/** True when [candidate] ("v1.0.12") is newer than [current] ("1.0.11"). */
	fun isNewer(candidate: String, current: String): Boolean {
		val a = parts(candidate)
		val b = parts(current)
		for (i in 0 until maxOf(a.size, b.size)) {
			val x = a.getOrElse(i) { 0 }
			val y = b.getOrElse(i) { 0 }
			if (x != y) return x > y
		}
		return false
	}

	private fun parts(v: String): List<Int> =
		v.trim().trimStart('v', 'V').split('.', '-', '+').mapNotNull { p -> p.takeWhile { it.isDigit() }.toIntOrNull() }
}
