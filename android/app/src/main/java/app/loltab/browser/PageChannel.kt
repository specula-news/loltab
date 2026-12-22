package app.loltab.browser

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Messages from page scripts (any site: element hiding, YouTube settings, SponsorBlock) and from
 * Loltab's own pages (Home, Settings, History: they may read and change settings).
 */
object PageChannel {
	private val pool = Executors.newFixedThreadPool(3)

	/** SponsorBlock's answers can take many seconds: on their own threads, so hiding ads on pages doesn't wait for them. */
	private val sponsorPool = Executors.newFixedThreadPool(2)

	// ── Any page ─────────────────────────────────────────────────────────────────────────────
	fun onPageMessage(tab: Tab, text: String, origin: Uri?, isMainFrame: Boolean, reply: (String) -> Unit) {
		val m = try {
			JSONObject(text)
		} catch (e: Exception) {
			return
		}
		val id = m.opt("id")
		fun answer(o: JSONObject) {
			if (id != null) reply(o.put("id", id).toString())
		}
		// The site's address comes from WebView (the page could lie about it).
		val host = origin?.host ?: m.optString("host")
		val top = m.optString("top").ifEmpty { tab.pageHost ?: host }
		when (m.optString("type")) {
			"cosmetic" -> pool.execute {
				val o = Blocker.cosmeticJson(host, m.optString("path").ifEmpty { "/" }, m.optBoolean("all"))
				if (!Blocker.isOn(top)) o.put("off", true)
				answer(o)
			}
			"generic" -> pool.execute {
				val keys = ArrayList<String>()
				val a = m.optJSONArray("keys") ?: JSONArray()
				for (i in 0 until minOf(a.length(), 2000)) {
					val k = a.optString(i)
					if (k.length in 2..200) keys.add(k)
				}
				val selectors = if (Blocker.isOn(top)) Blocker.genericFor(host, keys) else JSONArray()
				answer(JSONObject().put("selectors", selectors))
			}
			"ytConfig" -> answer(youtubeConfig(tab, top))
			"sponsor" -> sponsorPool.execute {
				val cats = ArrayList<String>()
				val a = m.optJSONArray("categories") ?: JSONArray()
				for (i in 0 until a.length()) cats.add(a.optString(i))
				val o = JSONObject()
				try {
					o.put("segments", Sponsor.segments(m.optString("videoId"), cats))
				} catch (e: Exception) {
					o.put("segments", JSONArray()).put("error", e.message ?: "failed")
				}
				answer(o)
			}
			"stat" -> when (m.optString("key")) {
				"ytAd" -> Stats.youtubeAd()
				"sponsor" -> Stats.sponsorSkipped(m.optDouble("seconds", 0.0))
			}
		}
	}

	private fun youtubeConfig(tab: Tab, top: String): JSONObject {
		val p = tab.activity.prefs
		val on = Blocker.isOn(top)
		return JSONObject()
			.put("ytAds", on && p.bool(Prefs.KEY_YT_ADS))
			.put("hideShorts", p.bool(Prefs.KEY_HIDE_SHORTS))
			.put("sponsorBlock", p.bool(Prefs.KEY_SPONSORBLOCK))
			.put("sbToast", p.bool(Prefs.KEY_SB_TOAST))
			.put("sbMarkers", p.bool(Prefs.KEY_SB_MARKERS))
			.put("sbCategories", p.obj(Prefs.KEY_SB_CATEGORIES))
			.put("theme", p.string(Prefs.KEY_THEME))
	}

	// ── Loltab's own pages ───────────────────────────────────────────────────────────────────
	fun onAppMessage(tab: Tab, text: String, reply: (String) -> Unit) {
		val m = try {
			JSONObject(text)
		} catch (e: Exception) {
			return
		}
		val id = m.opt("id") ?: return
		val method = m.optString("method")
		val args = m.optJSONObject("args") ?: JSONObject()
		val a = tab.activity
		fun ok(result: Any?) = reply(JSONObject().put("id", id).put("ok", true).put("result", result ?: JSONObject.NULL).toString())
		fun fail(e: Throwable) = reply(JSONObject().put("id", id).put("ok", false).put("error", e.message ?: e.javaClass.simpleName).toString())
		fun bg(work: () -> Any?) = pool.execute {
			try {
				ok(work())
			} catch (e: Throwable) {
				fail(e)
			}
		}
		fun ui(work: () -> Any?) = a.runOnUiThread {
			try {
				ok(work())
			} catch (e: Throwable) {
				fail(e)
			}
		}
		when (method) {
			"state" -> ui { a.stateJson() }
			"stats" -> ok(Stats.toJson())
			"set" -> ui {
				a.prefs.set(args.optString("key"), args.opt("value"))
				null
			}
			"go" -> ui {
				a.go(args.optString("input"), tab)
				null
			}
			"open" -> ui {
				val url = args.optString("url")
				if (args.optBoolean("newTab")) a.newTab(url, foreground = true) else a.go(url, tab)
				null
			}
			"back" -> ui {
				if (!tab.stepBack()) tab.showHome()
				null
			}
			"allowOnce" -> ui {
				val url = args.optString("url")
				Uri.parse(url).host?.let { tab.allowOnce.add(it) }
				tab.load(url)
				null
			}
			"favorites" -> ok(Store.favoritesJson())
			"favorites.add" -> ui {
				Store.addFavorite(args.optString("title"), args.optString("url"))
				Store.favoritesJson()
			}
			"favorites.remove" -> ui {
				Store.removeFavorite(args.optString("url"))
				Store.favoritesJson()
			}
			"favorites.rename" -> ui {
				Store.renameFavorite(args.optString("url"), args.optString("title"))
				Store.favoritesJson()
			}
			"favorites.move" -> ui {
				Store.moveFavorite(args.optString("url"), args.optInt("by"))
				Store.favoritesJson()
			}
			"history" -> bg { Store.historyJson(args.optString("query"), args.optInt("limit", 300)) }
			"history.remove" -> bg {
				Store.removeHistory(args.optString("url"))
				null
			}
			"history.clear" -> bg {
				Store.clearHistory()
				null
			}
			"clear" -> ui {
				a.clearData(args.optString("what"))
				null
			}
			"lists.update" -> Blocker.updateLists { okCount, errors ->
				ok(JSONObject().put("updated", okCount).put("errors", JSONArray(errors)).put("info", Blocker.info()))
			}
			"allow.remove" -> ui {
				a.prefs.setAllowlisted(args.optString("host"), false)
				null
			}
			"stats.reset" -> ui {
				Stats.reset()
				Stats.toJson()
			}
			"update.check" -> bg { a.checkForUpdate(force = true) }
			"updateServer" -> bg { a.updateServerStatus() }
			"updateServer.set" -> bg {
				val typed = args.optString("address").trim()
				if (typed.isNotEmpty() && UpdateServer.httpsBase(typed) == null) throw IllegalArgumentException("Use an https address, like https://example.com:5000")
				a.prefs.set(Prefs.KEY_UPDATE_SERVER, typed)
				a.updateServerStatus()
			}
			"update.install" -> bg {
				a.installUpdate()
				null
			}
			"installPermission" -> ui {
				a.openInstallPermission()
				null
			}
			"defaultBrowser" -> ui {
				a.openDefaultBrowserSettings()
				null
			}
			"toolbar" -> ui {
				a.focusAddress()
				null
			}
			"exit" -> ui {
				a.finish()
				null
			}
			else -> fail(IllegalArgumentException("Unknown method $method"))
		}
	}
}
