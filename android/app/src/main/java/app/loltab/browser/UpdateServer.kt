package app.loltab.browser

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.net.URL

/**
 * Where updates come from. Li'Server builds and publishes Loltab, LolTube and Lolflix and answers in GitHub's
 * format at <server>/gh/repos/<owner>/<repo>/releases/latest; GitHub keeps the same releases as its backup.
 * The address is your own (Settings › Update server) or the Li'Server that Lolflix uses, which Lolflix shares
 * with our other apps; it is never written in the code.
 */
object UpdateServer {
	/** Lolflix's two builds (Jellyfin and standalone): each shares its Li'Server address at <package>.updateserver. */
	private val LOLFLIX_PACKAGES = listOf("is.xyz.mpv", "app.lumen.player")

	/** "https://host[:port]" of the Li'Server to ask first, or null for GitHub only (set by [refresh]). */
	@Volatile
	var base: String? = null
		private set

	/** [base] came from Lolflix (not typed in Settings). */
	@Volatile
	var fromLolflix = false
		private set

	/** Looks the address up again: [own] (typed in Settings) or Lolflix's. Off the main thread. */
	fun refresh(context: Context, own: String?): String? {
		val mine = httpsBase(own)
		val found = mine ?: lolflix(context)
		fromLolflix = mine == null && found != null
		base = found
		return found
	}

	/** For Settings: {own, host, fromLolflix}; host is null when updates come from GitHub only. */
	fun status(context: Context, own: String?): JSONObject {
		val b = refresh(context, own)
		return JSONObject()
			.put("own", own?.trim().orEmpty())
			.put("host", b?.removePrefix("https://") ?: JSONObject.NULL)
			.put("fromLolflix", fromLolflix)
	}

	/** Lolflix's Li'Server address when Lolflix is installed and has one; only taken from Lolflix's own package. */
	private fun lolflix(context: Context): String? {
		for (pkg in LOLFLIX_PACKAGES) {
			try {
				val authority = "$pkg.updateserver"
				val info = context.packageManager.resolveContentProvider(authority, 0) ?: continue
				if (info.packageName != pkg) continue
				val answer = context.contentResolver.call(Uri.parse("content://$authority"), "address", null, null) ?: continue
				httpsBase(answer.getString("address"))?.let { return it }
			} catch (e: Exception) {
				// An older Lolflix that doesn't share it, or not answering: the other build, then GitHub
			}
		}
		return null
	}

	/** "https://host[:port]" from an address as typed ("host:5000", "https://host:5000/"), or null: https only. */
	fun httpsBase(address: String?): String? {
		val s = address?.trim().orEmpty()
		if (s.isEmpty()) return null
		return try {
			val u = URL(if (s.contains("://")) s else "https://$s")
			val host = u.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
			if (!u.protocol.equals("https", ignoreCase = true)) return null
			"https://" + host + (if (u.port > 0 && u.port != 443) ":${u.port}" else "")
		} catch (e: Exception) {
			null
		}
	}

	/**
	 * True for an https address on the Li'Server found last: its release files. Only the name counts, as
	 * Li'Server links its files without :port once the standard port works.
	 */
	fun isServerUrl(url: String): Boolean {
		val b = base ?: return false
		return try {
			val u = URL(url)
			u.protocol == "https" && u.host.equals(URL(b).host, ignoreCase = true)
		} catch (e: Exception) {
			false
		}
	}
}
