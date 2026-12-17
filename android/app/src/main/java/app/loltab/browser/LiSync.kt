package app.loltab.browser

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Your Li'Server account in Loltab, and where Loltab's settings are kept: on this TV only, or on Li'Server under
 * your Li'Server user (then they and your bookmarks follow you to every TV with Loltab). Never cookies, history,
 * passwords or anything secret. The Li'Server password is kept in this app's private storage (left out of
 * Android's backups) only to sign in again when the session ends; it is sent to nothing but your Li'Server.
 *
 * Li'Server: POST /api/auth/login (cookie li_session + csrf), GET / PUT /api/appsettings/loltab.
 * Calls that reach the network block: call them off the main thread.
 */
object LiSync {
	private const val FILE = "loltab_liserver"
	private const val APP = "loltab"
	private const val COOKIE = "li_session"
	private const val MAX_BYTES = 512 * 1024

	/** Settings that stay on each TV: when it last looked for updates, its update server, its open tabs. */
	val LOCAL_ONLY = setOf(Prefs.KEY_LAST_UPDATE_CHECK, Prefs.KEY_UPDATE_SERVER, Prefs.KEY_SESSION, Prefs.KEY_LISTS_UPDATED)

	private lateinit var appContext: Context
	private lateinit var sp: SharedPreferences
	private val main = Handler(Looper.getMainLooper())
	private val io = Executors.newSingleThreadExecutor()
	@Volatile private var applying = false
	@Volatile private var startupDone = false
	@Volatile private var lastSmartSync = 0L

	/** The other apps that keep their settings in the same cloud ("Sync all my apps now"). */
	const val ACTION_SYNC = "app.lolish.action.CLOUD_SYNC"
	private val OTHER_APPS = listOf("app.lumen.player", "app.loltube.tv")

	/** What Li'Server last said it has (fetched when Settings opens), or null. */
	@Volatile var lastRemote: Remote? = null

	/** On the main thread after settings came from Li'Server. */
	var onApplied: (() -> Unit)? = null

	/** Something to tell you (on the main thread), e.g. that Li'Server wants you to sign in again. */
	var onMessage: ((String) -> Unit)? = null

	class Remote(val settings: JSONObject?, val saved: Long, val device: String)

	class NeedSignIn(message: String) : IOException(message)

	fun init(context: Context, prefs: Prefs) {
		appContext = context.applicationContext
		sp = appContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
		prefs.onChange { key -> if (key !in LOCAL_ONLY) changed() }
		Store.onFavoritesChanged = { changed() }
	}

	private fun changed() {
		if (applying || !::sp.isInitialized) return
		sp.edit().putLong("localChanged", System.currentTimeMillis()).apply()
		if (onServer) scheduleUpload()
	}

	// ── State ────────────────────────────────────────────────────────────────────
	/** The address typed in Settings ("" = the Li'Server updates come from). */
	val address: String get() = sp.getString("address", "").orEmpty()

	val user: String get() = sp.getString("user", "").orEmpty()

	val signedIn: Boolean get() = !sp.getString("cookie", null).isNullOrEmpty() && user.isNotEmpty()

	/** Settings are kept on Li'Server (and you are signed in). */
	val onServer: Boolean get() = signedIn && sp.getString("where", "local") == "server"

	/** "https://host[:port]" of your Li'Server, or null when none is known. */
	fun base(): String? = UpdateServer.httpsBase(address) ?: UpdateServer.base

	/** Looks up the update server again when no address is typed here (Lolflix's). Off the main thread. */
	fun refreshServer() {
		if (UpdateServer.httpsBase(address) == null) UpdateServer.refresh(appContext, LoltabApp.prefs.string(Prefs.KEY_UPDATE_SERVER))
	}

	fun setAddress(typed: String) {
		val old = base()
		sp.edit().putString("address", typed.trim()).apply()
		if (base() != old) forget()
	}

	/** One line for Settings: when your settings were last saved or loaded. */
	fun statusLine(): String {
		val at = sp.getLong("syncedAt", 0)
		val from = sp.getString("syncedWhat", "").orEmpty()
		if (at <= 0) return "Not saved there yet"
		val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(at))
		val unsaved = if (sp.getLong("localChanged", 0) > at) " · changes since then not saved yet" else ""
		return "$from $time$unsaved"
	}

	fun deviceName(): String {
		val named = try {
			android.provider.Settings.Global.getString(appContext.contentResolver, "device_name")
		} catch (e: Exception) {
			null
		}
		return (named?.takeIf { it.isNotBlank() } ?: "${Build.MANUFACTURER} ${Build.MODEL}").trim().take(60)
	}

	// ── Signing in ───────────────────────────────────────────────────────────────
	/** Signs in with your Li'Server user; returns the user name Li'Server knows you by. */
	fun signIn(userName: String, password: String): String {
		val body = JSONObject().put("username", userName).put("password", password).put("remember", true)
		val a = request("POST", "/api/auth/login", body, login = true, withSession = false)
		if (a.code != 200) throw IOException(errorText(a, "Li'Server didn't accept the sign-in"))
		val json = try {
			JSONObject(a.body)
		} catch (e: Exception) {
			throw IOException("Li'Server answered something unexpected")
		}
		val cookie = a.cookie ?: throw IOException("Li'Server gave no session")
		val name = json.optJSONObject("user")?.optString("username")?.takeIf { it.isNotBlank() } ?: userName
		sp.edit()
			.putString("cookie", cookie)
			.putString("csrf", json.optString("csrf"))
			.putString("user", name)
			.putString("pass", password)
			.apply()
		return name
	}

	/** Signs out (and ends the session on Li'Server when it can be reached). Settings stay on this TV. */
	fun signOut() {
		try {
			if (signedIn) request("POST", "/api/auth/logout", JSONObject())
		} catch (e: Exception) {
			// Offline: the session ends by itself on Li'Server.
		}
		forget()
	}

	private fun forget() {
		sp.edit().remove("cookie").remove("csrf").remove("user").remove("pass")
			.putString("where", "local").remove("syncedAt").remove("serverSaved").remove("syncedWhat")
			.remove("savedAt").remove("loadedAt").apply()
		lastRemote = null
		main.removeCallbacks(uploadJob)
	}

	// ── The cloud section: what was synced when ─────────────────────────────────
	/** "17 Dec 2026, 04:20", or [none] for 0. */
	fun formatTime(ms: Long, none: String = "Never"): String =
		if (ms <= 0) none else SimpleDateFormat("d MMM yyyy, HH:mm", Locale.ENGLISH).format(Date(ms))

	/** When this TV last saved its settings to the cloud (ms), 0 = never. */
	val savedAt: Long get() = sp.getLong("savedAt", 0)

	/** When this TV last loaded the cloud's copy (ms), 0 = never. */
	val loadedAt: Long get() = sp.getLong("loadedAt", 0)

	/** Changed here since the last save or load. */
	val changedSinceSync: Boolean get() = sp.getLong("localChanged", 0) > sp.getLong("syncedAt", 0)

	/** What travels, for Settings. */
	fun whatIsSynced(): String {
		val sites = try {
			LoltabApp.prefs.obj(Prefs.KEY_SITE_ZOOM).length()
		} catch (e: Exception) {
			0
		}
		val marks = try {
			Store.favoritesJson().length()
		} catch (e: Exception) {
			0
		}
		return "Look, browsing, page sizes" + (if (sites > 0) " ($sites sites)" else "") +
			", ad blocking, YouTube and SponsorBlock choices, remote settings · $marks bookmark" + (if (marks == 1) "" else "s")
	}

	/**
	 * One sync, whichever way is needed: changed here since the last sync → saved to the cloud; else the cloud has a
	 * newer copy → loaded here; else nothing. Returns what happened, for a message. Off the main thread.
	 */
	fun smartSync(): String {
		if (!signedIn) return "Sign in first"
		refreshServer()
		val remote = fetch()
		lastRemote = remote
		lastSmartSync = System.currentTimeMillis()
		return when {
			changedSinceSync || remote.settings == null -> {
				upload()
				"Saved"
			}
			remote.saved > sp.getLong("serverSaved", 0) -> {
				apply(remote)
				"Loaded the copy from " + SimpleDateFormat("d MMM HH:mm", Locale.ENGLISH).format(Date(remote.saved * 1000))
			}
			else -> "Already the same"
		}
	}

	/** Asked by another of your apps ("Sync all my apps now"): one smart sync, at most every 30 s. Off the main thread. */
	fun syncAsked() {
		if (!::sp.isInitialized || !signedIn) return
		if (System.currentTimeMillis() - lastSmartSync < 30_000) return
		try {
			smartSync()
		} catch (e: Exception) {
			Reports.log("cloud sync asked by another app: ${e.message}")
		}
	}

	/** Asks Lolflix and LolTube to sync their settings too (each only does it when it is signed in there). */
	fun askOtherApps(context: Context) {
		for (pkg in OTHER_APPS) {
			try {
				context.sendBroadcast(android.content.Intent(ACTION_SYNC).setPackage(pkg)
					.addFlags(android.content.Intent.FLAG_INCLUDE_STOPPED_PACKAGES))
			} catch (e: Exception) {
				Reports.log("cloud sync: couldn't ask $pkg: ${e.message}")
			}
		}
	}

	// ── Where the settings are kept ─────────────────────────────────────────────
	fun keepLocal() {
		sp.edit().putString("where", "local").apply()
		main.removeCallbacks(uploadJob)
	}

	/** From now on settings are saved on Li'Server after each change. */
	fun keepOnServer() {
		sp.edit().putString("where", "server").apply()
	}

	/** What Li'Server has for you. */
	fun fetch(): Remote {
		val a = authed("GET", "/api/appsettings/$APP", null)
		val json = try {
			JSONObject(a.body)
		} catch (e: Exception) {
			throw IOException("Li'Server answered something unexpected")
		}
		val s = json.opt("settings") as? JSONObject
		return Remote(s, json.optLong("saved", 0), json.optString("device"))
	}

	/** Saves this TV's settings and bookmarks on Li'Server now. */
	fun upload() {
		val body = JSONObject().put("settings", export()).put("device", deviceName())
		if (body.toString().toByteArray(Charsets.UTF_8).size > MAX_BYTES) throw IOException("The settings are too big for Li'Server")
		val started = System.currentTimeMillis()
		val a = authed("PUT", "/api/appsettings/$APP", body)
		val saved = try {
			JSONObject(a.body).optLong("saved", 0)
		} catch (e: Exception) {
			0L
		}
		sp.edit().putLong("serverSaved", saved).putLong("syncedAt", started).putLong("savedAt", started)
			.putString("syncedWhat", "Saved on Li'Server").apply()
		lastRemote = Remote(JSONObject(), if (saved > 0) saved else started / 1000, deviceName())
	}

	/** Puts the settings and bookmarks from Li'Server on this TV. */
	fun apply(remote: Remote) {
		val s = remote.settings ?: throw IOException("Li'Server has no settings saved for ${user.ifEmpty { "you" }}")
		val prefs = s.optJSONObject("prefs") ?: throw IOException("The settings on Li'Server can't be read")
		val marks = s.optJSONArray("bookmarks")
		applying = true
		try {
			LoltabApp.prefs.applyFrom(prefs, LOCAL_ONLY)
			if (marks != null) {
				val list = ArrayList<Pair<String, String>>()
				for (i in 0 until marks.length()) {
					val b = marks.optJSONObject(i) ?: continue
					val url = b.optString("url")
					if (url.startsWith("http://") || url.startsWith("https://")) list.add(b.optString("title") to url)
				}
				Store.replaceFavorites(list)
			}
		} finally {
			// The listeners ran inside applyFrom / replaceFavorites (same thread): nothing is sent back.
			applying = false
		}
		val now = System.currentTimeMillis()
		sp.edit().putLong("serverSaved", remote.saved).putLong("syncedAt", now).putLong("loadedAt", now)
			.putString("syncedWhat", "Loaded from Li'Server").apply()
		main.post { onApplied?.invoke() }
	}

	/**
	 * At start (once per run): with settings kept on Li'Server, takes the copy there when it is newer than this
	 * TV's (saved from another TV), or saves this TV's changes there.
	 */
	fun startupSync() {
		if (startupDone) return
		startupDone = true
		if (!onServer) return
		try {
			refreshServer()
			val remote = fetch()
			val syncedAt = sp.getLong("syncedAt", 0)
			val localChanged = sp.getLong("localChanged", 0)
			val serverNewer = remote.settings != null && remote.saved > sp.getLong("serverSaved", 0)
			val localNewer = localChanged > syncedAt
			when {
				serverNewer && (!localNewer || remote.saved * 1000 > localChanged) -> apply(remote)
				localNewer || remote.settings == null -> upload()
			}
		} catch (e: NeedSignIn) {
			tell(e.message ?: "Sign in to Li'Server again")
		} catch (e: Exception) {
			Reports.log("settings sync at start: ${e.message}")
		}
	}

	private val uploadJob = Runnable {
		io.execute {
			try {
				if (onServer) upload()
			} catch (e: NeedSignIn) {
				tell(e.message ?: "Sign in to Li'Server again")
			} catch (e: Exception) {
				Reports.log("settings upload: ${e.message}")
			}
		}
	}

	private fun scheduleUpload() {
		main.removeCallbacks(uploadJob)
		main.postDelayed(uploadJob, 4_000)
	}

	private fun tell(text: String) {
		main.post { onMessage?.invoke(text) }
	}

	// ── The settings as JSON ─────────────────────────────────────────────────────
	private fun export(): JSONObject {
		val all = LoltabApp.prefs.toJson()
		val prefs = JSONObject()
		val keys = all.keys()
		while (keys.hasNext()) {
			val k = keys.next()
			if (k !in LOCAL_ONLY) prefs.put(k, all.opt(k))
		}
		val marks = JSONArray()
		val favs = Store.favoritesJson()
		for (i in 0 until favs.length()) {
			val f = favs.optJSONObject(i) ?: continue
			marks.put(JSONObject().put("title", f.optString("title")).put("url", f.optString("url")))
		}
		return JSONObject().put("v", 1).put("app", APP).put("prefs", prefs).put("bookmarks", marks)
	}

	// ── Talking to Li'Server ────────────────────────────────────────────────────
	private class Answer(val code: Int, val body: String, val cookie: String?)

	/** A call with your session; signs in again once (with the kept password) when the session has ended. */
	private fun authed(method: String, path: String, body: JSONObject?): Answer {
		if (!signedIn) throw NeedSignIn("Sign in to Li'Server first (Settings › Cloud (Li'Server))")
		var a = request(method, path, body)
		if (a.code == 401 || (a.code == 403 && a.body.contains("CSRF"))) {
			val pass = sp.getString("pass", null)
			if (pass.isNullOrEmpty()) {
				sp.edit().remove("cookie").remove("csrf").apply()
				throw NeedSignIn("Your Li'Server session ended: sign in again in Settings › Cloud (Li'Server)")
			}
			try {
				signIn(user, pass)
			} catch (e: IOException) {
				sp.edit().remove("cookie").remove("csrf").apply()
				throw NeedSignIn("Li'Server didn't take your saved sign-in: sign in again in Settings › Cloud (Li'Server)")
			}
			a = request(method, path, body)
		}
		when {
			a.code == 404 || a.code == 405 -> throw IOException("This Li'Server can't keep settings yet: Li'Server needs its update")
			a.code == 403 && a.body.contains("PasswordChange") -> throw IOException("Li'Server wants a new password for $user: change it on Li'Server's website first")
			a.code !in 200..299 -> throw IOException(errorText(a, "Li'Server answered HTTP ${a.code}"))
		}
		return a
	}

	private fun request(method: String, path: String, body: JSONObject?, login: Boolean = false, withSession: Boolean = true): Answer {
		val base = base() ?: throw IOException("No Li'Server address: set it in Settings › Cloud (Li'Server)")
		val c = URL(base + path).openConnection() as HttpURLConnection
		c.connectTimeout = 10_000
		c.readTimeout = 20_000
		c.instanceFollowRedirects = false
		c.useCaches = false
		c.requestMethod = method
		c.setRequestProperty("User-Agent", "Loltab")
		c.setRequestProperty("Accept", "application/json")
		if (login) c.setRequestProperty("X-Li-Client", "1")
		if (withSession) {
			sp.getString("cookie", null)?.takeIf { it.isNotEmpty() }?.let { c.setRequestProperty("Cookie", "$COOKIE=$it") }
			if (method != "GET") sp.getString("csrf", null)?.takeIf { it.isNotEmpty() }?.let { c.setRequestProperty("X-CSRF-Token", it) }
		}
		try {
			if (body != null) {
				c.doOutput = true
				c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
				c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
			}
			val code = c.responseCode
			val stream = if (code < 400) c.inputStream else c.errorStream
			val text = stream?.use { input ->
				val out = ByteArrayOutputStream()
				val buf = ByteArray(16 * 1024)
				var total = 0
				while (true) {
					val n = input.read(buf)
					if (n < 0) break
					total += n
					if (total > 2 * MAX_BYTES) throw IOException("Li'Server's answer is too big")
					out.write(buf, 0, n)
				}
				out.toString("UTF-8")
			}.orEmpty()
			var cookie: String? = null
			for ((name, values) in c.headerFields) {
				if (name == null || !name.equals("Set-Cookie", ignoreCase = true)) continue
				for (v in values) {
					val first = v.substringBefore(';').trim()
					if (first.startsWith("$COOKIE=")) cookie = first.removePrefix("$COOKIE=").takeIf { it.isNotEmpty() }
				}
			}
			return Answer(code, text, cookie)
		} finally {
			c.disconnect()
		}
	}

	private fun errorText(a: Answer, fallback: String): String {
		val msg = try {
			JSONObject(a.body).optString("error")
		} catch (e: Exception) {
			""
		}
		return when {
			msg.isBlank() -> fallback
			msg == "Auth" -> "Sign in to Li'Server again"
			msg == "Blocked" -> "Li'Server blocked this TV (Security › bans)"
			else -> msg
		}
	}
}
