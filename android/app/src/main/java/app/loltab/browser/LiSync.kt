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
 * Sharing (Li'Server 1.3.6): GET / PUT / DELETE /api/appsettings/loltab/share (your shared copy: look and settings only),
 * GET /api/appsettings/loltab/shared (everyone's) and /shared/<id> (one, to try; your own are kept to go back to).
 * Signing in with a phone (Li'Server 1.5.11): POST /api/pair gives a code to show, POST /api/pair/wait the session once you
 * said yes. GET /api/bookmarks: the bookmarks of your browsers, sent there by the add-on for Edge and Chrome.
 * Calls that reach the network block: call them off the main thread.
 */
object LiSync {
	private const val FILE = "loltab_liserver"
	private const val APP = "loltab"
	private const val COOKIE = "li_session"
	private const val MAX_BYTES = 512 * 1024

	/** Settings that stay on each TV: when it last looked for updates, its update server, its open tabs. */
	val LOCAL_ONLY = setOf(Prefs.KEY_LAST_UPDATE_CHECK, Prefs.KEY_UPDATE_SERVER, Prefs.KEY_SESSION, Prefs.KEY_LISTS_UPDATED)

	/** Settings that are yours alone: never in a shared copy, never taken from someone else's. */
	val PERSONAL = setOf(Prefs.KEY_HOME_PAGE, Prefs.KEY_ALLOW)

	private const val NEEDS_UPDATE = "Li’Server needs updating (1.3.6 or newer) to share settings"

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

	/** On the main thread after settings came from Li'Server (or from someone's shared copy), with what to say. */
	var onApplied: ((String) -> Unit)? = null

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
		// while trying someone's settings nothing is saved to the cloud (they would become yours there)
		if (onServer && !trying) scheduleUpload()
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

	/** Waiting to be signed in with a phone: the code to show, and the page it belongs to. */
	class Pairing(val id: String, val code: String, val link: String)

	fun pairStart(): Pairing {
		val a = request("POST", "/api/pair", JSONObject().put("app", APP).put("device", deviceName()), login = true, withSession = false)
		// (An older Li'Server asks for a sign-in at an address that it doesn't know.)
		if (a.code == 401 || a.code == 403 || a.code == 404 || a.code == 405) throw IOException("Li’Server needs its update first (1.5.11)")
		if (a.code != 200) throw IOException(errorText(a, "Li’Server answered HTTP ${a.code}"))
		val o = JSONObject(a.body)
		val page = o.optString("page")
		if (o.optString("id").isEmpty() || !page.startsWith("/pair")) throw IOException("Li’Server answered something unexpected")
		return Pairing(o.optString("id"), o.optString("code"), base() + page)
	}

	/** "waiting", "no", "gone" (too old), or "ok": signed in now. */
	fun pairWait(p: Pairing): String {
		val a = request("POST", "/api/pair/wait", JSONObject().put("id", p.id), login = true, withSession = false)
		if (a.code != 200) return "waiting"
		val o = JSONObject(a.body)
		val state = o.optString("state")
		if (state != "ok") return state
		val cookie = a.cookie ?: throw IOException("Li'Server gave no session")
		sp.edit().putString("cookie", cookie).putString("csrf", o.optString("csrf"))
			.putString("user", o.optJSONObject("user")?.optString("username").orEmpty()).remove("pass").apply()
		return state
	}

	// ── Your browsers' bookmarks ────────────────────────────────────────────────────────────
	@Volatile private var browsersAt = 0L

	/** How it is with the bookmarks of your Google account: "off", "packing" (Google gets them ready), "ok" or "problem" with [text]. */
	class Google(val state: String, val text: String, val code: String)

	/** Null: your Li'Server doesn't offer it to you (or wasn't asked yet). */
	@Volatile var google: Google? = null
		private set
	@Volatile private var packingAt = 0L

	val googlePacking: Boolean get() = google?.state == "packing"

	/** When to look for bookmarks again: soon while Google is packing them (it takes minutes, or a day), else every ten minutes. */
	fun lookAgainIn(): Long = when {
		!googlePacking -> 10 * 60_000L
		android.os.SystemClock.elapsedRealtime() - packingAt < 20 * 60_000L -> 15_000L
		else -> 60_000L
	}

	private fun googleIs(o: JSONObject?) {
		val g = o?.let { Google(it.optString("state"), it.optString("text"), it.optString("code")) }
		if (g?.state == "packing" && !googlePacking) packingAt = android.os.SystemClock.elapsedRealtime()
		google = g
		// something only you can do (the time you allowed is over, a click at Google): said once. The network is no news.
		val trouble = if (g?.state == "problem" && g.code != "offline" && g.code != "error") g.text else ""
		if (trouble == sp.getString("googleTrouble", "")) return
		sp.edit().putString("googleTrouble", trouble).apply()
		if (trouble.isNotEmpty()) tell("Bookmarks from Google: $trouble")
	}

	/** On the main thread after a browser's changes came in; what to say ("" = nothing). */
	var onBrowsers: ((String) -> Unit)? = null

	/**
	 * The bookmarks of your Google account, and of Edge and Chrome on your computers: what changed there since the last time comes into yours.
	 * At most every few minutes unless [now]. Returns the browsers that are new here.
	 */
	fun syncBrowsers(now: Boolean = false): List<Pair<String, Int>> {
		if (!::sp.isInitialized || !onServer || trying) return emptyList()
		val time = System.currentTimeMillis()
		if (!now && time - browsersAt < 4 * 60_000L) return emptyList()
		browsersAt = time
		val a = authed("GET", "/api/bookmarks?have=" + java.net.URLEncoder.encode(Store.browsersHave(), "UTF-8"), null, "Li’Server needs its update first (1.5.11)", maxBytes = 8 * 1024 * 1024)
		val answer = JSONObject(a.body)
		googleIs(answer.optJSONObject("google"))
		val list = answer.optJSONArray("browsers") ?: return emptyList()
		val before = Store.browsersHave()
		val new = Store.takeBrowsers(list)
		if (Store.browsersHave() != before) main.post {
			onBrowsers?.invoke(new.joinToString(" · ") { (name, n) -> (if (n == 1) "1 bookmark" else "$n bookmarks") + " from $name" })
		}
		return new
	}

	/** The same, when nobody waits for it: offline or an older Li'Server is no news. */
	fun syncBrowsersQuietly(now: Boolean = false) {
		try {
			syncBrowsers(now)
		} catch (e: NeedSignIn) {
			tell(e.message ?: "Sign in to Li'Server again")
		} catch (e: Exception) {
			Reports.log("bookmarks of the browsers: ${e.message}")
		}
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
			.remove("savedAt").remove("loadedAt").remove("sharing").remove("sharedAt").remove("sharedSince").remove("googleTrouble").apply()
		lastRemote = null
		google = null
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
			Store.markCount()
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
		if (trying) return tryingFirst()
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
		if (!::sp.isInitialized || !signedIn || trying) return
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
		if (trying) throw IOException(tryingFirst())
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
		// what you share follows what you save
		if (sharing) {
			try {
				share()
			} catch (e: Exception) {
				Reports.log("shared settings refresh: ${e.message}")
			}
		}
	}

	/** Puts the settings and bookmarks from Li'Server on this TV. */
	fun apply(remote: Remote) {
		if (trying) throw IOException(tryingFirst())
		val s = remote.settings ?: throw IOException("Li'Server has no settings saved for ${user.ifEmpty { "you" }}")
		val prefs = s.optJSONObject("prefs") ?: throw IOException("The settings on Li'Server can't be read")
		val tree = s.optJSONArray("bookmarkTree")
		val marks = s.optJSONArray("bookmarks")
		applying = true
		try {
			LoltabApp.prefs.applyFrom(prefs, LOCAL_ONLY)
			if (tree != null) Store.replaceMarks(tree, s.optJSONObject("bookmarkBrowsers"))
			else if (marks != null) {
				// saved by a Loltab without folders
				val list = ArrayList<Pair<String, String>>()
				for (i in 0 until marks.length()) {
					val b = marks.optJSONObject(i) ?: continue
					val url = b.optString("url")
					if (url.startsWith("http://") || url.startsWith("https://")) list.add(b.optString("title") to url)
				}
				Store.takePlainMarks(list)
			}
		} finally {
			// The listeners ran inside applyFrom / replaceMarks (same thread): nothing is sent back.
			applying = false
		}
		val now = System.currentTimeMillis()
		sp.edit().putLong("serverSaved", remote.saved).putLong("syncedAt", now).putLong("loadedAt", now)
			.putString("syncedWhat", "Loaded from Li'Server").apply()
		main.post { onApplied?.invoke("Your settings were loaded from Li’Server") }
	}

	/**
	 * At start (once per run): with settings kept on Li'Server, takes the copy there when it is newer than this
	 * TV's (saved from another TV), or saves this TV's changes there.
	 */
	fun startupSync() {
		if (startupDone) return
		startupDone = true
		if (!onServer || trying) return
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
		syncBrowsersQuietly()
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

	// ── Sharing: your look and settings for everyone on your Li'Server, and trying theirs ──────
	class ShareState(val shared: Boolean, val saved: Long, val name: String, val keys: Int)

	class SharedCopy(val id: String, val name: String, val saved: Long, val keys: Int)

	/** You share your look and settings (as far as this TV knows; [shareState] asks Li'Server). */
	val sharing: Boolean get() = ::sp.isInitialized && sp.getBoolean("sharing", false)

	/** When your shared copy was last sent (ms), 0 = never. */
	val sharedAt: Long get() = sp.getLong("sharedAt", 0)

	/** Since when you share (ms), 0 = not shared. */
	val sharedSince: Long get() = sp.getLong("sharedSince", 0)

	/** Trying someone's shared settings (your own are kept on this TV to go back to). */
	val trying: Boolean get() = ::sp.isInitialized && sp.getString("tryBackup", null) != null

	/** Whose settings you are trying. */
	val tryingName: String get() = sp.getString("tryName", null).orEmpty().ifBlank { "someone" }

	private fun tryingFirst() = "You’re trying $tryingName’s settings: go back to your own or keep them first (Settings › Cloud)"

	/** Whether Li'Server has a shared copy of yours (and keeps this TV's note of it in step). */
	fun shareState(): ShareState {
		val a = authed("GET", "/api/appsettings/$APP/share", null, NEEDS_UPDATE)
		val json = try {
			JSONObject(a.body)
		} catch (e: Exception) {
			throw IOException("Li'Server answered something unexpected")
		}
		val st = ShareState(json.optBoolean("shared"), json.optLong("saved", 0), json.optString("name"), json.optInt("keys"))
		val e = sp.edit().putBoolean("sharing", st.shared).putLong("sharedAt", if (st.shared) st.saved * 1000 else 0)
		if (!st.shared) e.remove("sharedSince") else if (sharedSince <= 0) e.putLong("sharedSince", st.saved * 1000)
		e.apply()
		return st
	}

	/** Shares (or refreshes) your look and settings: never sign-ins, cookies, bookmarks, history or your home page. */
	fun share(): Long {
		if (trying) throw IOException(tryingFirst())
		val body = JSONObject().put("settings", shareExport())
		if (body.toString().toByteArray(Charsets.UTF_8).size > MAX_BYTES) throw IOException("The settings are too big for Li'Server")
		val a = authed("PUT", "/api/appsettings/$APP/share", body, NEEDS_UPDATE)
		val saved = try {
			JSONObject(a.body).optLong("saved", 0)
		} catch (e: Exception) {
			0L
		}
		val at = if (saved > 0) saved * 1000 else System.currentTimeMillis()
		val e = sp.edit().putBoolean("sharing", true).putLong("sharedAt", at)
		if (sharedSince <= 0) e.putLong("sharedSince", at)
		e.apply()
		return at
	}

	/** Stops sharing: the copy on Li'Server is removed. */
	fun unshare() {
		authed("DELETE", "/api/appsettings/$APP/share", null, NEEDS_UPDATE)
		sp.edit().putBoolean("sharing", false).putLong("sharedAt", 0).remove("sharedSince").apply()
	}

	/** Everyone else's shared copies, newest first (yours left out). */
	fun sharedCopies(): List<SharedCopy> {
		val a = authed("GET", "/api/appsettings/$APP/shared", null, NEEDS_UPDATE)
		val list = try {
			JSONObject(a.body).optJSONArray("copies") ?: JSONArray()
		} catch (e: Exception) {
			throw IOException("Li'Server answered something unexpected")
		}
		val out = ArrayList<SharedCopy>()
		for (i in 0 until list.length()) {
			val c = list.optJSONObject(i) ?: continue
			if (c.optBoolean("mine")) continue
			val id = c.optString("id")
			if (id.isBlank()) continue
			out.add(SharedCopy(id, c.optString("name").ifBlank { "Someone" }, c.optLong("saved", 0), c.optInt("keys")))
		}
		return out.sortedByDescending { it.saved }
	}

	/**
	 * Puts someone's shared look and settings on this TV. Your own are kept first (once: trying a second copy keeps the
	 * same), and syncing pauses until you go back or keep them. Sign-ins, bookmarks, history and your home page stay.
	 */
	fun trySettings(copy: SharedCopy): String {
		val a = authed("GET", "/api/appsettings/$APP/shared/" + java.net.URLEncoder.encode(copy.id, "UTF-8"), null, NEEDS_UPDATE)
		val json = try {
			JSONObject(a.body)
		} catch (e: Exception) {
			throw IOException("Li'Server answered something unexpected")
		}
		val prefs = json.optJSONObject("settings")?.optJSONObject("prefs") ?: throw IOException("That copy can't be read")
		val name = json.optString("name").ifBlank { copy.name }
		main.removeCallbacks(uploadJob)
		if (!trying) {
			if (!sp.edit().putString("tryBackup", export().toString()).commit()) throw IOException("Your own settings couldn't be kept: nothing changed")
		}
		sp.edit().putString("tryName", name).putString("tryId", copy.id).apply()
		applying = true
		try {
			LoltabApp.prefs.applyFrom(prefs, LOCAL_ONLY + PERSONAL)
		} finally {
			applying = false
		}
		main.post { onApplied?.invoke("Trying $name’s settings · Settings › Cloud to go back") }
		return name
	}

	/** Back to your own settings as they were before trying (nothing is fetched; works offline). */
	fun goBack() {
		val backup = sp.getString("tryBackup", null) ?: return
		val prefs = try {
			JSONObject(backup).optJSONObject("prefs")
		} catch (e: Exception) {
			null
		}
		applying = true
		try {
			if (prefs != null) LoltabApp.prefs.applyFrom(prefs, LOCAL_ONLY + PERSONAL)
		} finally {
			applying = false
		}
		sp.edit().remove("tryBackup").remove("tryName").remove("tryId").apply()
		main.post { onApplied?.invoke("Back to your own settings") }
	}

	/** The settings you are trying become your own (saved to the cloud when Sync automatically is on). */
	fun keepTried() {
		if (!trying) return
		sp.edit().remove("tryBackup").remove("tryName").remove("tryId").apply()
		changed()
	}

	/** Your look and settings for others: no bookmarks, nothing personal. */
	private fun shareExport(): JSONObject {
		val all = LoltabApp.prefs.toJson()
		val prefs = JSONObject()
		val keys = all.keys()
		while (keys.hasNext()) {
			val k = keys.next()
			if (k !in LOCAL_ONLY && k !in PERSONAL) prefs.put(k, all.opt(k))
		}
		return JSONObject().put("v", 1).put("app", APP).put("prefs", prefs)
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
		val out = JSONObject().put("v", 1).put("app", APP).put("prefs", prefs)
		// (Thousands of bookmarks don't fit in what Li'Server takes: they stay on this TV then, and the settings still travel.)
		val tree = Store.marksJson()
		val browsers = Store.followsJson()
		if (tree.toString().length + browsers.toString().length > 360_000) return out
		out.put("bookmarkTree", tree).put("bookmarkBrowsers", browsers)
		// Also without folders, for a TV with an older Loltab (left out when there are thousands: Li'Server has a limit).
		val plain = Store.plainMarksJson()
		if (plain.length() <= 800) out.put("bookmarks", plain)
		return out
	}

	// ── Talking to Li'Server ────────────────────────────────────────────────────
	private class Answer(val code: Int, val body: String, val cookie: String?)

	/** A call with your session; signs in again once (with the kept password) when the session has ended. */
	private fun authed(method: String, path: String, body: JSONObject?, notFound: String? = null, maxBytes: Int = 2 * MAX_BYTES): Answer {
		if (!signedIn) throw NeedSignIn("Sign in first: the three dots › Sign in to sync")
		var a = request(method, path, body, maxBytes = maxBytes)
		if (a.code == 401 || (a.code == 403 && a.body.contains("CSRF"))) {
			val pass = sp.getString("pass", null)
			if (pass.isNullOrEmpty()) {
				sp.edit().remove("cookie").remove("csrf").apply()
				throw NeedSignIn("Li’Server signed this TV out: the three dots › Sign in to sync")
			}
			try {
				signIn(user, pass)
			} catch (e: IOException) {
				sp.edit().remove("cookie").remove("csrf").apply()
				throw NeedSignIn("Li’Server didn’t take your saved sign-in: the three dots › Sign in to sync")
			}
			a = request(method, path, body, maxBytes = maxBytes)
		}
		when {
			(a.code == 404 || a.code == 405 || (a.code == 403 && a.body.contains("Forbidden"))) && notFound != null ->
				throw IOException(if (a.body.contains("Not shared")) "That person doesn’t share their settings any more" else notFound)
			a.code == 404 || a.code == 405 -> throw IOException("This Li'Server can't keep settings yet: Li'Server needs its update")
			a.code == 403 && a.body.contains("PasswordChange") -> throw IOException("Li'Server wants a new password for $user: change it on Li'Server's website first")
			a.code !in 200..299 -> throw IOException(errorText(a, "Li'Server answered HTTP ${a.code}"))
		}
		return a
	}

	private fun request(method: String, path: String, body: JSONObject?, login: Boolean = false, withSession: Boolean = true, maxBytes: Int = 2 * MAX_BYTES): Answer {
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
					if (total > maxBytes) throw IOException("Li'Server's answer is too big")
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
