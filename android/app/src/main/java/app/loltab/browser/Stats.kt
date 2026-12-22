package app.loltab.browser

import android.content.Context
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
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
	@Volatile
	private var day = ""

	/** While it is still [day]: from and until when (ms). */
	@Volatile
	private var dayFrom = 0L
	@Volatile
	private var dayUntil = 0L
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

	/** A new day starts the day's counter again. Runs for every blocked request, so the date is only looked at once a day. */
	private fun rollDay() {
		val now = System.currentTimeMillis()
		if (now in dayFrom until dayUntil) return
		synchronized(this) {
			val c = Calendar.getInstance()
			c.set(Calendar.HOUR_OF_DAY, 0)
			c.set(Calendar.MINUTE, 0)
			c.set(Calendar.SECOND, 0)
			c.set(Calendar.MILLISECOND, 0)
			val from = c.timeInMillis
			c.add(Calendar.DAY_OF_YEAR, 1)
			val t = today()
			if (t != day) {
				day = t
				blockedToday.set(0)
			}
			dayFrom = from
			dayUntil = c.timeInMillis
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
