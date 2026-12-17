package app.loltab.browser

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * What went wrong, for your own Li'Server (POST /api/reports, kept in its reports folder, never public): a short
 * log of problems (pages that didn't load, pages that crashed, updates that failed), the last crash, and a report
 * you send from Settings. Each kind is sent once per run. Also says hello to Li'Server once per run
 * (POST /api/apps/hello: app, version, this TV), so Li'Server's Projects page shows which TV runs which Loltab.
 * Nothing personal: no addresses you visited beyond the site's name, no cookies, no passwords.
 */
object Reports {
	private const val MAX_LINES = 80
	private val lines = ArrayDeque<String>()
	private val sent = HashSet<String>()
	private val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT)
	@Volatile private var helloDone = false
	private lateinit var sp: SharedPreferences

	fun init(context: Context) {
		sp = context.applicationContext.getSharedPreferences("loltab_device", Context.MODE_PRIVATE)
	}

	/** One line in the log (also kept for the next report). */
	fun log(text: String) {
		synchronized(lines) {
			lines.addLast("${time.format(Date())} ${text.take(300)}")
			while (lines.size > MAX_LINES) lines.removeFirst()
		}
	}

	/** A problem worth a report: logged, and sent to Li'Server once per [kind] per run. */
	fun problem(kind: String, detail: String) {
		log("$kind: $detail")
		send(kind, detail)
	}

	/** The crash from last time (the app stopped): sent once, at start. */
	fun crash(text: String) {
		log("stopped last time")
		send("crash", text.take(6000))
	}

	/** From Settings › Updates & about › Send a report: always sent. [done] gets an error text, or null. */
	fun sendNow(done: (String?) -> Unit) {
		Thread {
			val error = post("sent from Settings", null, force = true)
			done(error)
		}.start()
	}

	private fun send(why: String, detail: String?) {
		synchronized(sent) {
			if (!sent.add(why) || sent.size > 40) return
		}
		Thread { post(why, detail, force = false) }.start()
	}

	/** Sends one report; the error text when it didn't arrive, or null. */
	private fun post(why: String, detail: String?, force: Boolean): String? {
		val base = server() ?: return "No Li'Server address (Settings › Updates & about › Update server)"
		val log = synchronized(lines) { JSONArray(lines.toList()) }
		val body = JSONObject()
			.put("app", "loltab")
			.put("why", why)
			.put("version", BuildConfig.VERSION_NAME)
			.put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
			.put("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
			.put("log", log)
		if (detail != null) body.put("detail", detail)
		if (force) body.put("asked", true)
		return postJson("$base/api/reports", body)
	}

	/** Once per run, a little after the start: which Loltab this TV runs. Failures don't matter. */
	fun hello() {
		if (helloDone || !::sp.isInitialized) return
		helloDone = true
		Thread {
			val base = server() ?: return@Thread
			var install = sp.getString("install", null)
			if (install.isNullOrEmpty()) {
				install = UUID.randomUUID().toString()
				sp.edit().putString("install", install).apply()
			}
			val body = JSONObject()
				.put("app", "loltab")
				.put("version", BuildConfig.VERSION_NAME)
				.put("install", install)
				.put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
				.put("android", Build.VERSION.RELEASE)
			postJson("$base/api/apps/hello", body)
		}.start()
	}

	/** The Li'Server to send to: the one in Settings › Li'Server, else the update server (looked up when needed). */
	private fun server(): String? {
		LiSync.base()?.let { return it }
		return try {
			LiSync.refreshServer()
			LiSync.base()
		} catch (e: Exception) {
			null
		}
	}

	private fun postJson(url: String, body: JSONObject): String? {
		if (!url.startsWith("https://")) return "https only"
		return try {
			val c = URL(url).openConnection() as HttpURLConnection
			c.connectTimeout = 10_000
			c.readTimeout = 15_000
			c.instanceFollowRedirects = false
			c.requestMethod = "POST"
			c.doOutput = true
			c.setRequestProperty("User-Agent", "Loltab")
			c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
			try {
				c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
				val code = c.responseCode
				if (code in 200..299) null else "Li'Server answered HTTP $code"
			} finally {
				c.disconnect()
			}
		} catch (e: Exception) {
			e.message ?: "Li'Server couldn't be reached"
		}
	}
}
