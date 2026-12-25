package app.loltab.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarksTest {
	private fun marks(vararg names: String) = Marks().apply { for (n in names) add(n, "https://$n.se/") }

	private fun Marks.names(folder: String = "") = inside(folder).joinToString(" ") { it.title }

	@Test
	fun movesAmongNeighboursOnly() {
		val m = marks("a", "b", "c")
		val f = m.addFolder("F")
		m.add("x", "https://x.se/", f.id)
		m.add("d", "https://d.se/")
		m.add("y", "https://y.se/", f.id)
		assertEquals("a b c F d", m.names())
		val d = m.byUrl("https://d.se/")!!.id
		assertTrue(m.move(d, -1))
		assertEquals("a b c d F", m.names())
		assertTrue(m.move(d, -9))
		assertEquals("d a b c F", m.names())
		assertFalse(m.move(d, -1))
		assertTrue(m.move(d, 2))
		assertEquals("a b d c F", m.names())
		assertTrue(m.move(f.id, -4))
		assertEquals("F a b d c", m.names())
		assertEquals("x y", m.names(f.id))
		assertTrue(m.move(m.byUrl("https://x.se/")!!.id, 1))
		assertEquals("y x", m.names(f.id))
	}

	@Test
	fun folders() {
		val m = marks("a", "b")
		val f = m.addFolder("F")
		val g = m.addFolder("G", f.id)
		assertTrue(m.put(m.byUrl("https://a.se/")!!.id, g.id))
		assertEquals("b F", m.names())
		assertEquals(1, m.countIn(f.id))
		assertEquals("F G", m.path(g.id).joinToString(" ") { it.title })
		assertEquals("F:0 G:1", m.folders().joinToString(" ") { "${it.first.title}:${it.second}" })
		// a folder can't go into itself, or into one that lies in it
		assertFalse(m.put(f.id, f.id))
		assertFalse(m.put(f.id, g.id))
		assertTrue(m.put(g.id, ""))
		assertEquals("b F G", m.names())
		assertTrue(m.put(g.id, f.id))
		assertEquals(2, m.count)
		assertTrue(m.remove(f.id))
		assertEquals("b", m.names())
		assertEquals(1, m.all.size)
		assertNull(m.byId(g.id))
	}

	@Test
	fun namesAndAddresses() {
		val m = Marks()
		val a = m.add("", "https://www.svtplay.se/program?x=1")
		// no name stays no name (only the icon on the bar); where a text is needed it is the site's address
		assertEquals("", a.title)
		assertEquals("svtplay.se", a.name)
		assertTrue(m.rename(a.id, " SVT "))
		assertEquals("SVT", m.byId(a.id)!!.name)
		assertTrue(m.rename(a.id, "  "))
		assertEquals("", m.byId(a.id)!!.title)
		assertTrue(m.rename(a.id, "SVT"))
		assertTrue(m.setUrl(a.id, "https://svt.se/"))
		assertEquals("SVT https://svt.se/", m.byId(a.id)!!.let { it.title + " " + it.url })
		val f = m.addFolder("")
		assertEquals("New folder", f.title)
		assertFalse(m.rename(f.id, " "))
		val old = Marks()
		old.takePlain(listOf("svt.se" to "https://svt.se/", "" to "https://dn.se/", "SVT" to "https://www.svt.se/2")) // an old Loltab filled in the address
		assertEquals(listOf("", "", "SVT"), old.all.map { it.title })
		assertFalse(m.setUrl(f.id, "https://x.se/"))
	}

	@Test
	fun putsRightWhatIsWrong() {
		val m = Marks()
		m.load(listOf(
			Mark("", "old", "https://old.se/", ""), // before there were ids
			Mark("b3", "A", "", "b4"), // two folders in each other
			Mark("b4", "B", "", "b3"),
			Mark("b3", "again", "https://again.se/", "nowhere"),
			Mark("b7", "in B", "https://b.se/", "b4"),
			Mark("x", "not in a bookmark", "https://c.se/", "b7"),
		))
		assertEquals(6, m.all.map { it.id }.toSet().size)
		assertEquals("in B", m.names("b4"))
		assertTrue(m.inside("").any { it.title == "again" })
		assertTrue(m.inside("").any { it.title == "not in a bookmark" })
		// every one can be reached from the bar
		fun reach(folder: String): Int = m.inside(folder).sumOf { 1 + if (it.isFolder) reach(it.id) else 0 }
		assertEquals(6, reach(""))
		// new ones get an id nobody has
		assertEquals(7, (m.all.map { it.id } + m.add("n", "https://n.se/").id).toSet().size)
	}

	@Test
	fun plainListFromAnOlderLoltab() {
		val m = marks("a", "b", "c")
		m.takePlain(listOf("C" to "https://c.se/", "A" to "https://a.se/", "D" to "https://d.se/"))
		assertEquals("C A D", m.names())
		val f = m.addFolder("F")
		m.put(m.byUrl("https://a.se/")!!.id, f.id)
		m.takePlain(listOf("A2" to "https://a.se/", "D" to "https://d.se/", "E" to "https://e.se/"))
		assertEquals("D F E", m.names())
		assertEquals("A2", m.names(f.id))
	}

	@Test
	fun fromAFile() {
		fun b(t: String) = BookmarkFile.Item(t, "https://$t.se/", "", null)
		fun f(t: String, vararg x: BookmarkFile.Item) = BookmarkFile.Item(t, "", "", arrayListOf(*x))
		val m = marks("a", "b")
		val news = m.addFolder("News")
		m.add("dn", "https://dn.se/", news.id)
		val file = listOf(b("c"), b("a"), f("news", b("dn"), b("svd"), f("deep", b("x"))), f("had", b("b")), f("new", b("y"), b("y")))
		assertEquals(4, m.take(file, false) - 0)
		assertEquals("a b News c new", m.names())
		assertEquals("dn svd deep", m.names(news.id))
		assertEquals(0, m.take(file, false))
		assertEquals("a b News c new", m.names())
		assertEquals(7, m.take(file, true))
		assertEquals("c a news had new", m.names())
	}
}
