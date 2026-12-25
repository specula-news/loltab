package app.loltab.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BookmarkFileTest {
	private val edge = """<!DOCTYPE NETSCAPE-Bookmark-file-1>
<!-- This is an automatically generated file.
     It will be read and overwritten.
     DO NOT EDIT! -->
<META HTTP-EQUIV="Content-Type" CONTENT="text/html; charset=UTF-8">
<TITLE>Bookmarks</TITLE>
<H1>Bookmarks</H1>
<DL><p>
    <DT><H3 ADD_DATE="1700000000" LAST_MODIFIED="1700000001" PERSONAL_TOOLBAR_FOLDER="true">Favoritfältet</H3>
    <DL><p>
        <DT><A HREF="https://www.svtplay.se/?a=1&amp;b=2" ADD_DATE="1700000000" ICON="data:image/png;base64,iVBORw0KGgo=">SVT Play &amp; mer</A>
        <DT><H3 ADD_DATE="1">Nyheter</H3>
        <DL><p>
            <DT><A HREF="https://www.dn.se/" ADD_DATE="1">DN &#8211; <b>nyheter</b></A>
            <DT><H3>Tom</H3>
            <DL><p>
            </DL><p>
            <DT><H3>Utland</H3>
            <DL><p>
                <DT><A HREF="https://www.bbc.co.uk/">BBC &lt;News&gt;</A>
            </DL><p>
        </DL><p>
        <DT><A HREF="javascript:alert(1)">Skript</A>
        <DT><A HREF="edge://settings/">Inställningar</A>
        <DT><A HREF="https://github.com/"></A>
    </DL><p>
    <DT><A HREF="https://lost.example/">Loose</A>
    <DT><H3>Recept</H3>
    <DL><p>
        <DT><A HREF="https://www.ica.se/recept/">ICA</A>
    </DL><p>
</DL><p>
"""

	private fun show(l: List<BookmarkFile.Item>): String = l.joinToString(", ") { if (it.inside != null) it.title + "[" + show(it.inside) + "]" else it.title }

	@Test
	fun theBarStaysTheBar() {
		val f = BookmarkFile.parse(edge)!!
		assertEquals("SVT Play & mer, Nyheter[DN – nyheter, Utland[BBC <News>]], , Other bookmarks[Loose, Recept[ICA]]", show(f.items))
		assertEquals(6, f.count)
		assertEquals("https://www.svtplay.se/?a=1&b=2", f.items[0].url)
		assertEquals("data:image/png;base64,iVBORw0KGgo=", f.items[0].icon)
	}

	@Test
	fun withoutABarAsItIs() {
		val f = BookmarkFile.parse(edge.replace(" PERSONAL_TOOLBAR_FOLDER=\"true\"", ""))!!
		assertEquals("Favoritfältet, Loose, Recept", f.items.joinToString(", ") { it.title })
		// one folder beside the bar keeps its own name
		val g = BookmarkFile.parse(edge.replace("<DT><A HREF=\"https://lost.example/\">Loose</A>", ""))!!
		assertEquals("Recept", g.items.last().title)
	}

	@Test
	fun googlesZipInAnyLanguage() {
		val f = File.createTempFile("takeout", ".zip")
		try {
			ZipOutputStream(f.outputStream()).use { z ->
				for ((name, text) in listOf("Takeout/Chrome/Historik.json" to "{}", "Takeout/archive_browser.html" to "<html>Arkiv</html>", "Takeout/Chrome/Bokmärken.html" to edge)) {
					z.putNextEntry(ZipEntry(name))
					z.write(text.toByteArray())
				}
			}
			assertEquals(6, BookmarkFile.read(f)!!.count)
			f.writeText(edge)
			assertEquals(6, BookmarkFile.read(f)!!.count)
			f.writeText("<html><a href=\"https://x.se/\">x</a></html>")
			assertNull(BookmarkFile.read(f))
			f.writeText("")
			assertNull(BookmarkFile.read(f))
		} finally {
			f.delete()
		}
	}

	@Test
	fun manyAreRead() {
		val b = StringBuilder("<!DOCTYPE NETSCAPE-Bookmark-file-1><DL><p>")
		val icon = "data:image/png;base64," + "A".repeat(1500)
		for (i in 1..5000) b.append("<DT><A HREF=\"https://s$i.se/\" ICON=\"$icon\">Number $i</A>\n")
		val t = System.nanoTime()
		assertEquals(5000, BookmarkFile.parse(b.toString())!!.count)
		assertTrue((System.nanoTime() - t) / 1_000_000 < 3000)
	}

	@Test
	fun brokenFilesDontHang() {
		for (cut in intArrayOf(40, 300, 700, 900, 1200, 1500)) BookmarkFile.parse(edge.take(cut))
		BookmarkFile.parse("<!DOCTYPE NETSCAPE-Bookmark-file-1><DL><DT><H3>x</H3><DT><A HREF=\"https://a.se\">y</A></DL></DL></DL><A HREF=\"https://b.se\">z</A>")
	}
}
