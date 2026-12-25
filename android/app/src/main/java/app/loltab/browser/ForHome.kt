package app.loltab.browser

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject

/**
 * The videos you were watching on pages, for the Continue watching row of LolHome (our home screen, when it is on this TV).
 * Only what you watched in full screen, never from a private tab, and it goes away with the history. Kept on this TV only.
 */
object ForHome {
	const val ASK = "app.lolish.action.CONTINUE"
	private const val HOME = "app.lolhome.tv"
	private const val MOST = 12
	private var app: Context? = null

	fun init(context: Context) {
		app = context.applicationContext
	}

	private fun sp() = app?.getSharedPreferences("for_home", Context.MODE_PRIVATE)

	/** What the page's video is at: the biggest one, playing before paused. {t, d, i: its picture}, in a frame of the page: nothing. */
	const val STATE = "(function(){var v=null,a=0;[].forEach.call(document.querySelectorAll('video'),function(x){var r=x.getBoundingClientRect()," +
		"s=r.width*r.height*(x.paused?1:4);if(s>a){a=s;v=x}});var m=document.querySelector('meta[property=\"og:image\"],meta[name=\"twitter:image\"]');" +
		"return JSON.stringify({t:v?v.currentTime:0,d:v&&isFinite(v.duration)?v.duration:0,i:(m&&m.content)||(v&&v.poster)||''})})()"

	/** Brings the page's video to [t] seconds when it is the same one ([d] seconds long) and still at its beginning: "ok", "there" or "wait". */
	fun seek(t: Long, d: Long): String = "(function(t,d){var v=null,a=0;[].forEach.call(document.querySelectorAll('video'),function(x){var r=x.getBoundingClientRect()," +
		"s=r.width*r.height;if(s>a){a=s;v=x}});if(!v||v.readyState<1||!isFinite(v.duration)||Math.abs(v.duration-d)>Math.max(3,d*0.03))return 'wait';" +
		"if(v.currentTime>30)return 'there';v.currentTime=t;return 'ok'})($t,$d)"

	/** [answer] is what [STATE] gave (a JSON text in a JSON text). */
	@Synchronized
	fun watched(url: String, title: String, answer: String?, now: Long = System.currentTimeMillis()) {
		val s = sp() ?: return
		if (!url.startsWith("http") || title.isBlank()) return
		val o = try {
			JSONObject(JSONArray("[$answer]").getString(0))
		} catch (e: Exception) {
			JSONObject()
		}
		s.edit().putString("items", with(s.getString("items", "[]").orEmpty(), url, title, o.optString("i"), o.optDouble("t", 0.0), o.optDouble("d", 0.0), now)).apply()
	}

	/** The list with this page first; without it when its video is seen to the end. */
	fun with(list: String, url: String, title: String, image: String, t: Double, d: Double, now: Long): String {
		val out = JSONArray()
		val host = Regex("^https?://(?:www\\.|m\\.)?([^/:?#]+)", RegexOption.IGNORE_CASE).find(url)?.groupValues?.get(1).orEmpty()
		val youtube = Regex("[?&]v=([\\w-]{11})").find(url)?.groupValues?.get(1)?.takeIf { host == "youtube.com" }
		val done = d > 0 && (t >= d * 0.95 || d - t < 15)
		if (!done) {
			val link = StringBuilder("loltab://go?u=").append(java.net.URLEncoder.encode(url, "UTF-8"))
			if (d > 0 && t > 20) link.append("&t=${t.toLong()}&d=${d.toLong()}")
			val pictures = JSONArray()
			if (youtube != null) pictures.put("https://i.ytimg.com/vi/$youtube/hq720.jpg").put("https://i.ytimg.com/vi/$youtube/hqdefault.jpg")
			else if (image.startsWith("http")) pictures.put(image)
			out.put(JSONObject().put("id", url).put("title", title.removeSuffix(" - YouTube").trim()).put("line", host).put("pos", (t * 1000).toLong()).put("length", (d * 1000).toLong())
				.put("at", now).put("open", link.toString()).put("images", pictures))
		}
		each(list) { if (it.optString("id") != url && out.length() < MOST) out.put(it) }
		return out.toString()
	}

	private fun each(list: String, what: (JSONObject) -> Unit) {
		val a = try {
			JSONArray(list)
		} catch (e: Exception) {
			return
		}
		for (i in 0 until a.length()) a.optJSONObject(i)?.let(what)
	}

	/** Pages taken out of the history go from the home screen too. */
	@Synchronized
	fun forget(match: (String) -> Boolean) {
		val s = sp() ?: return
		val was = s.getString("items", null) ?: return
		val out = JSONArray()
		var gone = false
		each(was) { if (match(it.optString("id"))) gone = true else out.put(it) }
		if (!gone) return
		s.edit().putString("items", out.toString()).apply()
		tellSoon()
	}

	fun tellSoon() {
		Thread({ tell() }, "for-home").start()
	}

	/** Tells LolHome. Not on the screen's thread. */
	fun tell() {
		val context = app ?: return
		try {
			val info = context.packageManager.resolveContentProvider("$HOME.next", 0) ?: return
			if (info.packageName != HOME) return
			val items = JSONArray(sp()?.getString("items", "[]"))
			val server = UpdateServer.base ?: UpdateServer.refresh(context, Prefs(context).string(Prefs.KEY_UPDATE_SERVER))
			context.contentResolver.call(Uri.parse("content://$HOME.next"), "put", null, Bundle().apply {
				putString("json", JSONObject().put("v", 1).put("items", items).toString())
				if (server != null) putString("server", server)
			})
		} catch (e: Exception) {
			// told again next time
		}
	}

	/** A page to go on with: "loltab://go?u=<address>&t=<seconds>&d=<seconds>". */
	class GoOn(val url: String, val t: Long, val d: Long)

	fun goOn(uri: Uri?): GoOn? {
		if (uri == null || uri.scheme != "loltab" || uri.host != "go") return null
		val url = uri.getQueryParameter("u")?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return null
		return GoOn(url, uri.getQueryParameter("t")?.toLongOrNull() ?: 0L, uri.getQueryParameter("d")?.toLongOrNull() ?: 0L)
	}
}

/** LolHome asks what there is to go on with. The answer goes to LolHome only, whoever asked. */
class ForHomeReceiver : BroadcastReceiver() {
	override fun onReceive(context: Context, intent: Intent) {
		if (intent.action != ForHome.ASK) return
		val pending = goAsync()
		Thread({
			try {
				ForHome.tell()
			} finally {
				pending.finish()
			}
		}, "for-home").start()
	}
}
