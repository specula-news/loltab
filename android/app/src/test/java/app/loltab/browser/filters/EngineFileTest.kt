package app.loltab.browser.filters

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/** The blocker in a file: comes back the same, and the one that goes into the app is made here. */
class EngineFileTest {
	private fun bytes(e: FilterEngine, key: String) = ByteArrayOutputStream().also { e.save(it, key) }.toByteArray()

	@Test
	fun comesBackTheSame() {
		val e = FilterEngine()
		e.addList(
			"""
			||ads.example^
			||tracker.example^${'$'}third-party,domain=a.example|~b.example
			/adframe.
			/banner[0-9]+/${'$'}script
			@@||ads.example/allowed/
			@@||goodsite.example^${'$'}document
			||important.example^${'$'}important
			##.ad-box
			##div[id^="div-gpt-ad"]
			news.example##.nyhets-annons-å
			~quiet.example##.loud-ad
			example.*##.entity-ad
			""".trimIndent()
		)
		e.addList("bad.example\nraw.example/one/file.zip\n", domainList = true, hostsOnly = true)
		e.finish()
		val file = bytes(e, "easylist:b1")
		assertEquals("easylist:b1", FilterEngine.keyOf(file))
		val l = FilterEngine.load(file)
		assertNotNull(l)
		assertEquals(e.networkRules, l!!.networkRules)
		for (x in listOf(e, l)) {
			fun block(url: String, page: String, type: Int) = x.match(url, java.net.URI(url).host, page, type).block
			assertTrue(block("https://ads.example/x.js", "site.example", FilterEngine.T_SCRIPT))
			assertTrue(!block("https://ads.example/allowed/x.js", "site.example", FilterEngine.T_SCRIPT))
			assertTrue(block("https://tracker.example/x.js", "a.example", FilterEngine.T_SCRIPT))
			assertTrue(!block("https://tracker.example/x.js", "c.example", FilterEngine.T_SCRIPT))
			assertTrue(block("https://cdn.example/banner12/x.js", "site.example", FilterEngine.T_SCRIPT))
			assertTrue(!block("https://ads.example/x.js", "goodsite.example", FilterEngine.T_SCRIPT))
			assertTrue(block("https://bad.example/", "bad.example", FilterEngine.T_DOCUMENT))
			assertTrue(!block("https://raw.example/one/file.zip", "raw.example", FilterEngine.T_DOCUMENT))
			assertEquals(listOf(".nyhets-annons-å"), x.cosmetic("www.news.example").hide)
			assertEquals(listOf(".entity-ad"), x.cosmetic("example.se").hide)
			assertEquals(listOf(".ad-box"), x.genericFor("site.example", listOf(".ad-box")))
		}
	}

	@Test
	fun refusesWhatIsNotWhole() {
		val file = bytes(FilterEngine().also { it.addList("||ads.example^\n##.ad"); it.finish() }, "k")
		assertEquals(null, FilterEngine.load(file.copyOf(file.size - 3)))
		assertEquals(null, FilterEngine.load("! a list".toByteArray()))
		assertEquals(null, FilterEngine.keyOf(ByteArray(0)))
	}

	/** 200,000 rules about one site: a list like that took minutes, and there were no blocked ads until it was done. */
	@Test(timeout = 20_000)
	fun manyRulesForOneSite() {
		val e = FilterEngine()
		e.addList(buildString { for (i in 0 until 200_000) append("||files.example/a").append(i).append("/x.zip^\n") })
		e.finish()
		assertTrue(e.match("https://files.example/a77/x.zip", "files.example", "site.example", FilterEngine.T_UNKNOWN).block)
	}

	/** Not a test: writes the file that goes into the app, out of the lists that were downloaded for it. */
	@Test
	fun writesTheFileForTheApp() {
		val dir = File("src/main/assets/filters")
		val target = File(dir, FilterLists.ENGINE_FILE)
		target.delete()
		val lists = FilterLists.ALL.filter { it.on }
		if (!lists.all { File(dir, it.id + ".txt").isFile }) return
		val e = FilterLists.engineOf(lists) { File(dir, it.id + ".txt").readText() }
		assertTrue("EasyList has at least 50,000 rules", e.networkRules > 50_000)
		target.outputStream().use { e.save(it, FilterLists.builtInKey(lists)) }
		assertNotNull(FilterEngine.load(target.readBytes()))
	}
}
