package app.loltab.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MarkFollowTest {
	private fun b(id: String, title: String = id, url: String = "https://$id.se/") = Node(id, title, url, null)
	private fun d(id: String, vararg x: Node) = Node(id, id, "", x.toList())
	private val f = Follow("e", "Edge")
	private val m = Marks()

	private fun take(vararg bar: Node, other: List<Node> = emptyList(), from: Follow = f, all: List<Follow> = listOf(f)) = MarkFollower(m, from, all).take(bar.toList(), other)

	private fun show(folder: String = ""): String = m.inside(folder).joinToString(" ") { if (it.isFolder) it.title + "[" + show(it.id) + "]" else it.title }

	private fun id(title: String) = m.all.first { it.title == title }.id

	@Test
	fun theFirstTime() {
		m.add("YouTube", "https://yt.se/")
		m.add("Mine", "https://mine.se/")
		assertTrue(take(b("a"), b("yt"), b("c"), d("F", b("x"), d("G", b("y"))), other = listOf(b("o"))))
		// what was there already is not there twice, and the browser's order is kept around it
		assertEquals("a YouTube c F[x G[y]] Mine Other bookmarks[o]", show())
		assertFalse(take(b("a"), b("yt"), b("c"), d("F", b("x"), d("G", b("y"))), other = listOf(b("o"))))
	}

	/** Many have only icons on their bar: no names in the browser, none here. */
	@Test
	fun withoutNames() {
		take(b("a", ""), b("b", "B"), b("c", ""))
		assertEquals(listOf("", "B", ""), m.inside("").map { it.title })
		assertEquals("a.se", m.inside("").first().name)
		assertTrue(m.rename(m.inside("")[2].id, "Mine"))
		// Loltab 1.0.20 noted the address as the name: that is no change in the browser, and what was renamed here stays
		for (id in listOf("a", "c")) f.links[id] = f.links[id]!!.let { Follow.Link(it.mark, "$id.se".hashCode(), it.url, it.parent, it.at) }
		take(b("a", ""), b("b", "B"), b("c", ""), b("d", ""))
		assertEquals(listOf("", "B", "Mine", ""), m.inside("").map { it.title })
		// a name taken away in the browser goes here too, and a new one comes
		take(b("a", "A"), b("b", ""), b("c", ""), b("d", ""))
		assertEquals(listOf("A", "", "Mine", ""), m.inside("").map { it.title })
	}

	@Test
	fun changesInTheBrowser() {
		take(b("a"), b("b"), d("F", b("x")), b("c"))
		assertTrue(take(b("a", "A!"), b("n"), b("b"), d("F", b("x"), b("c"), b("z")), b("last")))
		assertEquals("A! n b F[x c z] last", show())
		assertTrue(take(b("last"), b("a", "A!"), b("n", "n", "https://new.se/"), b("b"), d("F", b("z"), b("x"))))
		assertEquals("last A! n b F[z x]", show())
		assertEquals("https://new.se/", m.byId(id("n"))!!.url)
		assertTrue(take(b("last"), b("b")))
		assertEquals("last b", show())
	}

	@Test
	fun whatYouDidHereStays() {
		take(b("a"), b("b"), b("c"), d("F", b("x"), b("y")))
		m.rename(id("a"), "My A")
		m.remove(id("b"))
		val mine = m.addFolder("Mine")
		m.put(id("c"), mine.id)
		m.move(id("My A"), 9)
		m.add("Own", "https://own.se/", id("F"))
		assertEquals("F[x y Own] Mine[c] My A", show())
		// the same again, and with something else changed: all of that stays
		assertFalse(take(b("a"), b("b"), b("c"), d("F", b("x"), b("y"))))
		assertTrue(take(b("a"), b("b", "B2"), b("c"), d("F", b("x"), b("y")), b("new")))
		assertEquals("F[x y Own] new Mine[c] My A", show())
		// renamed there later: that counts
		assertTrue(take(b("a", "A3"), b("c"), d("F", b("x"), b("y")), b("new")))
		assertEquals("F[x y Own] new Mine[c] A3", show())
		// the folder goes there: yours in it stays, and so does the folder
		assertTrue(take(b("a", "A3"), b("c"), b("new")))
		assertEquals("F[Own] new Mine[c] A3", show())
		// gone there: gone here, wherever you put it
		assertTrue(take(b("a", "A3"), b("new")))
		assertEquals("F[Own] new Mine[] A3", show())
	}

	@Test
	fun aFolderTakenAwayHereStaysAway() {
		take(d("F", b("x")), b("a"))
		m.remove(id("F"))
		assertFalse(take(d("F", b("x"), b("new in it"), d("deeper", b("z"))), b("a")))
		assertEquals("a", show())
		// moved out of it in the browser: x was taken away here, too
		assertFalse(take(d("F"), b("x"), b("a")))
		assertEquals("a", show())
	}

	@Test
	fun twoBrowsers() {
		val g = Follow("c", "Chrome")
		val all = listOf(f, g)
		take(b("a"), b("b"), all = all)
		assertTrue(MarkFollower(m, g, all).take(listOf(b("a"), b("only", "only")), emptyList()))
		assertEquals("a only b", show())
		// gone in one: the other still has it
		assertFalse(take(b("b"), all = all))
		assertEquals("a only b", show())
		assertTrue(MarkFollower(m, g, all).take(listOf(b("only", "only")), emptyList()))
		assertEquals("only b", show())
	}

	@Test
	fun aBrowserThatWasReset() {
		val many = Array(50) { b("s$it") }
		take(*many)
		assertFalse(take())
		assertEquals(50, m.count)
		// it comes back with everything
		assertFalse(take(*many))
		assertEquals(50, m.count)
		// a few less is a change like any other
		assertTrue(take(*many.copyOf(35).requireNoNulls()))
		assertEquals(35, m.count)
	}

	/** Many random changes in the browser only: Loltab ends up with exactly the same. */
	@Test
	fun alwaysTheSameAsTheBrowser() {
		for (seed in 1..300) {
			val r = Random(seed)
			val m = Marks()
			val f = Follow("e", "E")
			class N(val id: String, var title: String, val folder: Boolean, var parent: N?, val kids: MutableList<N> = ArrayList())
			val root = N("", "", true, null)
			var n = 0
			fun all(x: N = root): List<N> = x.kids.flatMap { listOf(it) + all(it) }
			fun node(x: N): Node = if (x.folder) Node(x.id, x.title, "", x.kids.map { node(it) }) else Node(x.id, x.title, "https://${x.id}.se/", null)
			fun text(x: N): String = x.kids.joinToString(" ") { if (it.folder) it.title + "[" + text(it) + "]" else it.title }
			fun ours(folder: String): String = m.inside(folder).joinToString(" ") { if (it.isFolder) it.title + "[" + ours(it.id) + "]" else it.title }
			repeat(12) {
				repeat(r.nextInt(1, 8)) {
					val folders = all().filter { it.folder } + root
					when (r.nextInt(5)) {
						0, 1 -> folders.random(r).let { p -> p.kids.add(r.nextInt(p.kids.size + 1), N("n${++n}", "t$n", r.nextInt(4) == 0, p)) }
						2 -> all().randomOrNull(r)?.let { it.title = "u${++n}" }
						3 -> all().randomOrNull(r)?.let { x ->
							val inX = all(x) + x
							val to = folders.filter { it !in inX }.random(r)
							x.parent!!.kids.remove(x)
							to.kids.add(r.nextInt(to.kids.size + 1), x)
							x.parent = to
						}
						4 -> if (all().size > 6) all().random(r).let { it.parent!!.kids.remove(it) }
					}
				}
				MarkFollower(m, f, listOf(f)).take(root.kids.map { node(it) }, emptyList())
				assertEquals("seed $seed", text(root), ours(""))
				assertFalse(MarkFollower(m, f, listOf(f)).take(root.kids.map { node(it) }, emptyList()))
			}
		}
	}
}
