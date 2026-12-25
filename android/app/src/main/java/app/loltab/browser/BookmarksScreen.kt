package app.loltab.browser

import android.content.res.ColorStateList
import android.graphics.Color
import android.text.TextUtils
import android.view.FocusFinder
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * All your bookmarks, one folder at a time: OK on a bookmark has open, rename, address, move, folder and remove; OK on a
 * folder goes into it, holding OK has the same for the folder. While one is being moved, ▲ ▼ take it along.
 */
class BookmarksScreen(private val activity: MainActivity, private val ui: Ui, private var folder: String, move: String?) : LinearLayout(activity) {
	private val p: Palette get() = ui.palette
	private val list = LinearLayout(activity)
	private val scroll = ScrollView(activity)
	private val path: TextView = ui.text("", 14f, p.accent, ui.sansBold)
	private val hint: TextView = ui.text("", 12f, p.text3)
	private var limit = PAGE
	private var moving: String? = null

	init {
		orientation = VERTICAL
		setBackgroundColor(p.bg)
		isClickable = true
		setPadding(ui.dp(28), ui.dp(18), ui.dp(28), 0)
		val head = LinearLayout(activity)
		head.gravity = Gravity.CENTER_VERTICAL
		val icon = ImageView(activity)
		icon.setImageResource(R.drawable.ic_star)
		icon.imageTintList = ColorStateList.valueOf(p.accent)
		head.addView(icon, LayoutParams(ui.dp(26), ui.dp(26)))
		head.addView(ui.text("Bookmarks", 28f, p.text, ui.display), LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(12) })
		fun button(label: String, onClick: () -> Unit) =
			head.addView(ui.secondaryButton(label, onClick), LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(10) })
		button("From Chrome or Edge") { activity.computerBookmarks() }
		button("New folder") {
			activity.askText("New folder", "Its name", "") { name ->
				if (name.isBlank()) return@askText
				val f = Store.addFolder(name, folder)
				activity.marksChanged()
				focusOn(f.id)
			}
		}
		button("Add a bookmark") { activity.addBookmarkByHand(folder) }
		addView(head)
		val line = LinearLayout(activity)
		line.gravity = Gravity.CENTER_VERTICAL
		path.isSingleLine = true
		path.ellipsize = TextUtils.TruncateAt.START
		line.addView(path, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
		line.addView(hint, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(12) })
		addView(line, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(14) })
		list.orientation = VERTICAL
		list.setPadding(0, ui.dp(4), 0, ui.dp(40))
		scroll.addView(list)
		addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = ui.dp(8) })
		if (move != null) {
			moving = move
			limit = maxOf(PAGE, Store.marks(folder).indexOfFirst { it.id == move } + 1)
		}
		fill()
	}

	fun focusFirst(): Boolean {
		moving?.let { if (focusOn(it)) return true }
		return rows().firstOrNull()?.requestFocus() ?: (getChildAt(0) as ViewGroup).let { h -> h.getChildAt(h.childCount - 1).requestFocus() }
	}

	private fun rows(): List<View> = (0 until list.childCount).map { list.getChildAt(it) }.filter { it.isFocusable }

	private fun focusOn(tag: String): Boolean = rows().firstOrNull { it.tag == tag }?.requestFocus() == true

	/** The arrows stay on this screen. */
	override fun focusSearch(focused: View?, direction: Int): View? = FocusFinder.getInstance().findNextFocus(this, focused, direction)

	/** Back: ends moving, else up one folder. True = handled (the screen stays). */
	fun onBack(): Boolean {
		if (stopMoving()) return true
		if (folder.isEmpty()) return false
		up()
		return true
	}

	private fun up() {
		val from = folder
		go(Store.mark(from)?.folder.orEmpty(), from)
	}

	private fun go(to: String, select: String? = null) {
		folder = to
		limit = PAGE
		if (select != null) limit = maxOf(PAGE, Store.marks(to).indexOfFirst { it.id == select } + 1)
		fill()
		scroll.scrollTo(0, 0)
		if (select == null || !focusOn(select)) focusFirst()
	}

	/** Something changed (here or from Li'Server): the same folder again, the selection where it was. */
	fun refresh() {
		if (folder.isNotEmpty() && Store.mark(folder) == null) folder = ""
		val had = list.findFocus()
		val hadTag = had?.tag as? String
		val at = if (had != null) rows().indexOf(had) else -1
		fill()
		if (at < 0 || hadTag != null && focusOn(hadTag)) return
		val now = rows()
		(now.getOrNull(at) ?: now.lastOrNull())?.requestFocus() ?: focusFirst()
	}

	private fun fill() {
		list.removeAllViews()
		path.text = (listOf("Bookmarks bar") + Store.folderPath(folder).map { it.title }).joinToString("  ›  ")
		hint.text = if (moving != null) "▲ ▼ moves it · OK when it’s right" else "OK: rename, move … · hold OK on a folder for the same"
		if (folder.isNotEmpty()) {
			val above = Store.folderPath(folder).dropLast(1).lastOrNull()?.title ?: "the bookmarks bar"
			val back = ui.menuRow(R.drawable.ic_back, "Back to $above") { up() }
			back.tag = "up"
			list.addView(back)
		}
		val marks = Store.marks(folder)
		for (m in marks.take(limit)) list.addView(entry(m))
		if (marks.isEmpty()) {
			list.addView(ui.text(if (folder.isEmpty()) "No bookmarks yet. Add one with the star in the address bar, or up here." else "Nothing in this folder yet.", 15f, p.text2)
				.apply { setPadding(ui.dp(14), ui.dp(16), 0, 0) })
		}
		if (marks.size > limit) {
			val more = ui.secondaryButton("Show more (${marks.size - limit})") {
				val next = marks[limit].id
				limit += PAGE
				fill()
				focusOn(next)
			}
			list.addView(more, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(12) })
		}
	}

	private fun entry(m: Mark): View {
		val r = LinearLayout(activity)
		r.tag = m.id
		r.gravity = Gravity.CENTER_VERTICAL
		r.isFocusable = true
		r.isClickable = true
		r.isLongClickable = true
		r.background = if (moving == m.id) ui.rounded(p.accentDim, 12f, ui.dp(2), p.green) else ui.focusBg(Color.TRANSPARENT, 12f)
		r.setPadding(ui.dp(14), ui.dp(9), ui.dp(14), ui.dp(9))
		r.addView(MarkIcon.of(activity, ui, m), LayoutParams(ui.dp(22), ui.dp(22)))
		val texts = LinearLayout(activity)
		texts.orientation = VERTICAL
		val t = ui.text(m.title, 15f, p.text, ui.sansBold)
		t.isSingleLine = true
		t.ellipsize = TextUtils.TruncateAt.END
		texts.addView(t)
		val n = if (m.isFolder) Store.markCount(m.id) else 0
		val u = ui.text(if (m.isFolder) (if (n == 1) "1 bookmark" else "$n bookmarks") else m.url.removePrefix("https://").removePrefix("http://"), 12f, p.text3)
		u.isSingleLine = true
		u.ellipsize = TextUtils.TruncateAt.END
		texts.addView(u, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(3) })
		r.addView(texts, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(14) })
		if (m.isFolder) r.addView(ui.text("›", 20f, p.text3), LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(12) })
		fun menu() = activity.markMenu(m) { startMoving(m.id) }
		r.setOnClickListener { if (m.isFolder) go(m.id) else menu() }
		r.setOnLongClickListener {
			if (moving == null) menu()
			true
		}
		r.setOnKeyListener { _, code, e -> movingKey(m.id, code, e) }
		return r
	}

	private fun startMoving(id: String) {
		moving = id
		fill()
		focusOn(id)
	}

	fun stopMoving(): Boolean {
		val id = moving ?: return false
		moving = null
		fill()
		focusOn(id)
		activity.marksChanged()
		return true
	}

	private fun movingKey(id: String, code: Int, e: KeyEvent): Boolean {
		if (moving != id) return false
		val down = e.action == KeyEvent.ACTION_DOWN
		when (code) {
			KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> if (down && Store.moveMark(id, if (code == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1)) {
				limit = maxOf(limit, Store.marks(folder).indexOfFirst { it.id == id } + 1)
				fill()
				focusOn(id)
			}
			KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BACK -> if (!down) stopMoving()
			KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> Unit
			else -> return false
		}
		return true
	}

	companion object {
		private const val PAGE = 150
	}
}
