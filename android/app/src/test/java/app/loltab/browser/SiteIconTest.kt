package app.loltab.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class SiteIconTest {
	private val page = """<html><head><meta charset=utf-8><LINK REL="shortcut icon" href='/fav.ico?v=1&amp;x=2'>
		<link rel=icon type=image/png sizes=16x16 href=/i16.png><link rel="icon" sizes="32x32 96x96" href="//cdn.example/i96.png">
		<link rel="icon" type="image/svg+xml" href="/i.svg"><link rel="mask-icon" href="/mask.svg"><link rel="stylesheet" href="/icon.css">
		<link rel="apple-touch-icon" href="touch.png"><link rel="icon" href="data:image/png;base64,AAAA"><link rel="icon" sizes="192x192" href="http://plain.example/i.png"></head>"""

	@Test
	fun whatAPageNames() {
		assertEquals(
			listOf("https://cdn.example/i96.png", "https://www.a.se/start/touch.png", "https://www.a.se/fav.ico?v=1&x=2", "https://www.a.se/i16.png"),
			SiteIcon.links(page, "https://www.a.se/start/"),
		)
		assertEquals(emptyList<String>(), SiteIcon.links("<link rel=icon>", "https://a.se/"))
	}

	private fun look(there: Map<String, String?>, enough: Int = 5): Pair<List<String>, List<String>> {
		val asked = ArrayList<String>()
		val got = ArrayList<String>()
		SiteIcon.look("a.se", { url, _, _ ->
			asked.add(url)
			if (url in there && there[url] == null) throw IOException("away")
			there[url]?.let { url to it.toByteArray() }
		}) {
			got.add(String(it))
			String(it).length >= enough
		}
		return asked to got
	}

	@Test
	fun whereItLooks() {
		// sharp enough at once: the page isn't asked for
		assertEquals(listOf("https://a.se/favicon.ico"), look(mapOf("https://a.se/favicon.ico" to "large")).first)
		// small: what the page names is tried too
		val (asked, got) = look(mapOf("https://a.se/favicon.ico" to "s", "https://a.se/" to "<link rel=icon href=/b.png><link rel=apple-touch-icon href=/t.png>", "https://a.se/t.png" to "touch"))
		assertEquals("https://a.se/favicon.ico https://a.se/ https://a.se/t.png", asked.joinToString(" "))
		assertEquals("s touch", got.joinToString(" "))
		// nothing there: that's that. Not reachable: said, to try again another time
		assertTrue(look(emptyMap()).second.isEmpty())
		try {
			look(mapOf("https://a.se/favicon.ico" to null))
			fail()
		} catch (e: IOException) {
			assertEquals("away", e.message)
		}
	}
}
