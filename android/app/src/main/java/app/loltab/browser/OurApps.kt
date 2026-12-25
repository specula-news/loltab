package app.loltab.browser

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** One of our other apps, as Settings › Updates & about shows it. */
class OurApp(
	val name: String,
	val about: String,
	/** "owner/repo" whose newest release has the APK (Li'Server answers for it first); "liserver/…": only there. */
	val repo: String,
	/** Its packages; Lolflix comes as two apps. */
	val packages: List<String>,
	/** The APK of that package in a release, by its file name (null: every one that can be installed). */
	private val apk: (String?) -> Regex,
) {
	/** The files of [r] for the app that is on this TV ([pkg]), or all to choose from. */
	fun files(r: Release?, pkg: String?): List<Asset> = r?.assets?.filter { it.name.endsWith(".apk") && apk(pkg).containsMatchIn(it.name) }.orEmpty()
}

object OurApps {
	val ALL = listOf(
		OurApp("LolHome", "Home screen for the TV, without ads", "liserver/lolhome", listOf("app.lolhome.tv")) { Regex("^lolhome.*\\.apk$", RegexOption.IGNORE_CASE) },
		OurApp("Lolflix", "Jellyfin for Android TV", "specula-news/Lolishs_Project", listOf("is.xyz.mpv", "app.lumen.player")) { pkg ->
			val kind = when (pkg) {
				"is.xyz.mpv" -> "jellyfin"
				"app.lumen.player" -> "standalone"
				else -> "jellyfin|standalone"
			}
			Regex("-($kind)-release\\.apk$", RegexOption.IGNORE_CASE)
		},
		OurApp("LolTube", "YouTube for the TV, without ads", "specula-news/loltube", listOf("app.loltube.tv")) { Regex("^loltube.*\\.apk$", RegexOption.IGNORE_CASE) },
	)

	/** Package and version of [app] on this TV, or null. */
	fun installed(context: Context, app: OurApp): Pair<String, String>? {
		val pm = context.packageManager
		for (pkg in app.packages) {
			try {
				val info = pm.getPackageInfo(pkg, 0)
				// (mpv itself has the package name of Lolflix for Jellyfin)
				val label = info.applicationInfo?.let { pm.getApplicationLabel(it).toString() }.orEmpty()
				if (pkg == "is.xyz.mpv" && !label.contains("Lol", ignoreCase = true)) continue
				return pkg to (info.versionName ?: "?")
			} catch (e: PackageManager.NameNotFoundException) {
				// not here
			}
		}
		return null
	}

	/** Opens it; false when it can't be. */
	fun open(context: Context, pkg: String): Boolean {
		val pm = context.packageManager
		val intent = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg) ?: return false
		return try {
			context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
			true
		} catch (e: Exception) {
			false
		}
	}

	private val newest = HashMap<String, Pair<Long, Release>>()

	/** The newest release (asked again after five minutes), or null. Off the main thread. */
	fun latest(app: OurApp): Release? {
		synchronized(newest) { newest[app.repo]?.let { (at, r) -> if (System.currentTimeMillis() - at < 5 * 60_000L) return r } }
		val r = Net.latestRelease(app.repo) ?: return null
		synchronized(newest) { newest[app.repo] = System.currentTimeMillis() to r }
		return r
	}

	/** What the row says: the state, and what OK does. */
	fun state(have: String?, newest: String?, checked: Boolean): Pair<String, String> {
		val newer = newest != null && (have == null || Net.isNewer(newest, have))
		val about = when {
			!checked -> if (have == null) "not on this TV · looking…" else "you have $have · looking for a newer one…"
			have == null && newest != null -> "not on this TV · newest is $newest"
			have == null -> "not on this TV · the newest couldn't be looked up"
			newer -> "you have $have · $newest is ready"
			newest == null -> "you have $have · the newest couldn't be looked up"
			else -> "you have $have · up to date"
		}
		return about to if (have == null) "Install" else if (newer) "Update" else "Open"
	}
}
