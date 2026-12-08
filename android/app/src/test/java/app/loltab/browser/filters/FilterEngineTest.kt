package app.loltab.browser.filters

import app.loltab.browser.filters.FilterEngine.Companion.T_DOCUMENT
import app.loltab.browser.filters.FilterEngine.Companion.T_IMAGE
import app.loltab.browser.filters.FilterEngine.Companion.T_POPUP
import app.loltab.browser.filters.FilterEngine.Companion.T_SCRIPT
import app.loltab.browser.filters.FilterEngine.Companion.T_UNKNOWN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The blocker's rules, with small made-up lists in the EasyList / hosts formats. */
class FilterEngineTest {
	private val engine = FilterEngine().apply {
		addList(
			"""
			[Adblock Plus 2.0]
			! A comment
			||ads.example^
			||tracker.example^${'$'}third-party
			||cdn.example/banners/
			/adframe.
			-ad-banner.
			||videos.example^${'$'}media,domain=news.example
			@@||ads.example/allowed/
			@@||goodsite.example^${'$'}document
			@@||nohide.example^${'$'}generichide
			||important.example^${'$'}important
			@@||important.example^
			||popunder.example^${'$'}popup
			##.ad-box
			###sidebar-ad
			##div[id^="div-gpt-ad"]
			news.example##.news-promo
			news.example#@#.ad-box
			~quiet.example##.loud-ad
			example.*##.entity-ad
			##+js(set-constant, x, 1)
			||weird.example^${'$'}redirect=noop.js
			""".trimIndent()
		)
		addList("0.0.0.0 hosts-ad.example\n127.0.0.1 localhost\n# comment\n", domainList = true)
		finish()
	}

	private fun block(url: String, page: String?, type: Int = T_UNKNOWN) =
		engine.match(url, java.net.URI(url).host, page, type).block

	@Test
	fun blocksAdServers() {
		assertTrue(block("https://ads.example/x.js", "site.example", T_SCRIPT))
		assertTrue(block("https://sub.ads.example/x.gif", "site.example", T_IMAGE))
		assertTrue(block("https://hosts-ad.example/pixel", "site.example"))
		assertFalse(block("https://notads.example/x.js", "site.example", T_SCRIPT))
	}

	@Test
	fun thirdPartyOnlyRules() {
		assertTrue(block("https://tracker.example/t.js", "site.example", T_SCRIPT))
		assertFalse(block("https://tracker.example/t.js", "www.tracker.example", T_SCRIPT))
	}

	@Test
	fun pathAndPatternRules() {
		assertTrue(block("https://cdn.example/banners/1.png", "site.example", T_IMAGE))
		assertFalse(block("https://cdn.example/photos/1.png", "site.example", T_IMAGE))
		assertTrue(block("https://x.example/adframe.html?id=1", "site.example"))
		assertTrue(block("https://x.example/img/top-ad-banner.gif", "site.example", T_IMAGE))
	}

	@Test
	fun typeAndDomainOptions() {
		assertTrue(block("https://videos.example/a.mp4", "news.example", FilterEngine.T_MEDIA))
		assertFalse(block("https://videos.example/a.mp4", "other.example", FilterEngine.T_MEDIA))
		assertFalse(block("https://videos.example/a.png", "news.example", T_IMAGE))
	}

	@Test
	fun exceptions() {
		assertFalse(block("https://ads.example/allowed/ok.js", "site.example", T_SCRIPT))
		assertFalse(block("https://ads.example/x.js", "goodsite.example", T_SCRIPT))
		assertTrue(engine.pageAllowed("www.goodsite.example"))
		// $important wins over an exception.
		assertTrue(block("https://important.example/x.js", "site.example", T_SCRIPT))
	}

	@Test
	fun pagesAndPopups() {
		assertTrue(block("https://ads.example/landing", "ads.example", T_DOCUMENT))
		assertTrue(block("https://hosts-ad.example/", "hosts-ad.example", T_DOCUMENT))
		assertTrue(block("https://popunder.example/", "popunder.example", T_POPUP))
		assertFalse(block("https://popunder.example/x.js", "site.example", T_SCRIPT))
		assertFalse(block("https://www.wikipedia.org/", "www.wikipedia.org", T_DOCUMENT))
	}

	@Test
	fun unsupportedRulesAreLeftOut() {
		assertFalse(block("https://weird.example/a.js", "site.example", T_SCRIPT))
		assertTrue(engine.skippedRules >= 2)
	}

	@Test
	fun elementHiding() {
		assertTrue(engine.genericSelectors().contains("div[id^=\"div-gpt-ad\"]"))
		assertEquals(listOf(".ad-box", "#sidebar-ad"), engine.genericFor("site.example", listOf(".ad-box", "#sidebar-ad", ".article")))
		val news = engine.cosmetic("www.news.example")
		assertTrue(news.hide.contains(".news-promo"))
		assertTrue(news.unhide.contains(".ad-box"))
		assertTrue(engine.genericFor("news.example", listOf(".ad-box")).isEmpty())
		assertFalse(engine.cosmetic("nohide.example").generic)
		assertTrue(engine.cosmetic("quiet.example").unhide.contains(".loud-ad"))
		assertTrue(engine.cosmetic("www.example.se").hide.contains(".entity-ad"))
	}

	@Test
	fun guessesRequestTypes() {
		assertEquals(T_SCRIPT, FilterEngine.guessType("https://a.example/app.js?v=2", "*/*", false))
		assertEquals(T_IMAGE, FilterEngine.guessType("https://a.example/pic", "image/avif,image/webp,*/*", false))
		assertEquals(FilterEngine.T_SUBDOCUMENT, FilterEngine.guessType("https://a.example/frame", "text/html,application/xhtml+xml", false))
		assertEquals(T_DOCUMENT, FilterEngine.guessType("https://a.example/", "text/html", true))
	}

	@Test
	fun sameSite() {
		assertTrue(FilterEngine.sameSite("cdn.bbc.co.uk", "www.bbc.co.uk"))
		assertFalse(FilterEngine.sameSite("evil.co.uk", "bbc.co.uk"))
		assertTrue(FilterEngine.sameSite("i.ytimg.com", "ytimg.com"))
	}
}
