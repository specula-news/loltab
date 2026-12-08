package app.loltab.browser

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * SponsorBlock (https://sponsor.ajay.app): the parts of a video other viewers marked as sponsor,
 * intro, self-promotion and so on. Uses the private lookup, like Loltube: only the first four
 * characters of the video id's SHA-256 hash leave the device.
 */
object Sponsor {
	val CATEGORIES = listOf("sponsor", "selfpromo", "interaction", "intro", "outro", "preview", "music_offtopic", "filler")
	private val cache = object : LinkedHashMap<String, Pair<Long, JSONArray>>(64, 0.75f, true) {
		override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, JSONArray>>?): Boolean = size > 60
	}

	fun segments(videoId: String, categories: List<String>): JSONArray {
		if (!Regex("^[A-Za-z0-9_-]{6,20}$").matches(videoId)) return JSONArray()
		val cats = categories.filter { it in CATEGORIES }
		if (cats.isEmpty()) return JSONArray()
		val key = videoId + "|" + cats.joinToString(",")
		synchronized(cache) {
			cache[key]?.let { (time, v) -> if (System.currentTimeMillis() - time < 10 * 60_000) return v }
		}
		val prefix = sha256(videoId).substring(0, 4)
		val q = "?categories=" + enc(JSONArray(cats).toString()) + "&actionTypes=" + enc("[\"skip\",\"mute\"]")
		val (code, body) = Net.get("https://sponsor.ajay.app/api/skipSegments/$prefix$q", "application/json")
		val out = JSONArray()
		if (code in 200..299) {
			val all = JSONArray(body)
			for (i in 0 until all.length()) {
				val v = all.optJSONObject(i) ?: continue
				if (v.optString("videoID") != videoId) continue
				val segs = v.optJSONArray("segments") ?: continue
				for (j in 0 until segs.length()) {
					val s = segs.optJSONObject(j) ?: continue
					val seg = s.optJSONArray("segment") ?: continue
					out.put(
						JSONObject()
							.put("category", s.optString("category"))
							.put("actionType", s.optString("actionType", "skip"))
							.put("start", seg.optDouble(0))
							.put("end", seg.optDouble(1))
							.put("uuid", s.optString("UUID"))
					)
				}
			}
		} else if (code != 404) {
			throw IllegalStateException("SponsorBlock answered HTTP $code")
		}
		synchronized(cache) { cache[key] = Pair(System.currentTimeMillis(), out) }
		return out
	}

	private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

	private fun sha256(s: String): String =
		MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
