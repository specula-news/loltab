package app.loltab.browser

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/** What Loltab has done for you: shown on Loltab Home and in Settings. */
object Stats {
	private val blocked = AtomicLong()
	private val blockedToday = AtomicLong()
	private val popups = AtomicLong()
	private val ytAds = AtomicLong()
	private val sponsors = AtomicLong()
	private val savedSeconds = AtomicLong()
	private var day = ""
	private var context: Context? = null
	@Volatile
	private var dirty = false

	fun init(c: Context) {
		context = c.applicationContext
		val sp = c.getSharedPreferences("loltab_stats", Context.MODE_PRIVATE)
		blocked.set(sp.getLong("blocked", 0))
		popups.set(sp.getLong("popups", 0))
		ytAds.set(sp.getLong("ytAds", 0))
		sponsors.set(sp.getLong("sponsors", 0))
		savedSeconds.set(sp.getLong("savedSeconds", 0))
		day = sp.getString("day", "") ?: ""
		blockedToday.set(if (day == today()) sp.getLong("blockedToday", 0) else 0)
	}

	private fun today(): String = SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date())

	private fun rollDay() {
		val t = today()
		if (t != day) {
			day = t
			blockedToday.set(0)
		}
	}

	fun blocked() {
		rollDay()
		blocked.incrementAndGet()
		blockedToday.incrementAndGet()
		dirty = true
	}

	fun popup() {
		popups.incrementAndGet()
		blocked()
	}

	fun youtubeAd() {
		ytAds.incrementAndGet()
		dirty = true
	}

	fun sponsorSkipped(seconds: Double) {
		sponsors.incrementAndGet()
		if (seconds > 0 && seconds < 3600) savedSeconds.addAndGet(seconds.toLong())
		dirty = true
	}

	fun toJson(): JSONObject {
		rollDay()
		return JSONObject()
			.put("blocked", blocked.get())
			.put("blockedToday", blockedToday.get())
			.put("popups", popups.get())
			.put("ytAds", ytAds.get())
			.put("sponsors", sponsors.get())
			.put("savedSeconds", savedSeconds.get())
	}

	fun reset() {
		for (a in listOf(blocked, blockedToday, popups, ytAds, sponsors, savedSeconds)) a.set(0)
		dirty = true
		save()
	}

	fun save() {
		if (!dirty) return
		val c = context ?: return
		dirty = false
		c.getSharedPreferences("loltab_stats", Context.MODE_PRIVATE).edit()
			.putLong("blocked", blocked.get())
			.putLong("blockedToday", blockedToday.get())
			.putLong("popups", popups.get())
			.putLong("ytAds", ytAds.get())
			.putLong("sponsors", sponsors.get())
			.putLong("savedSeconds", savedSeconds.get())
			.putString("day", day)
			.apply()
	}
}
