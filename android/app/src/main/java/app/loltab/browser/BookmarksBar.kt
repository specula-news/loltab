package app.loltab.browser

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.FocusFinder
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout

/** The picture of a bookmark: the site's icon, else its first letter on a colour of its own; a folder has a folder. */
object MarkIcon {
	fun of(activity: MainActivity, ui: Ui, m: Mark): View = if (m.isFolder) folder(activity, ui) else site(activity, ui, Uri.parse(m.url).host.orEmpty(), m.name, 11f)

	fun folder(activity: MainActivity, ui: Ui): View = ImageView(activity).apply {
		setImageResource(R.drawable.ic_folder)
		imageTintList = ColorStateList.valueOf(ui.palette.accent)
	}

	fun site(activity: MainActivity, ui: Ui, host: String, name: String, size: Float, frame: Boolean = false): View {
		val bmp = Store.icon(host)
		if (bmp != null) {
			val i = ImageView(activity)
			i.setImageBitmap(bmp)
			i.scaleType = ImageView.ScaleType.FIT_CENTER
			if (frame) {
				i.background = ui.rounded(ui.palette.surface2, 12f)
				val pad = ui.dp(6)
				i.setPadding(pad, pad, pad, pad)
			}
			return i
		}
		Store.wantIcon(host)
		val letter = ui.text(name.trim().take(1).uppercase().ifEmpty { "?" }, size, Color.WHITE, ui.sansBold)
		letter.gravity = Gravity.CENTER
		letter.background = GradientDrawable().apply {
			cornerRadius = ui.dp(if (frame) 12 else 4).toFloat()
			setColor(COLORS[(host.ifEmpty { name }.hashCode() and 0x7fffffff) % COLORS.size])
		}
		return letter
	}

	private val COLORS = intArrayOf(0xFFD9822B.toInt(), 0xFF3F8FD2.toInt(), 0xFF8E5BD8.toInt(), 0xFF2EA37A.toInt(), 0xFFD8505C.toInt(), 0xFF4FA8B8.toInt(), 0xFFB98A2E.toInt())
}

/**
 * The bookmarks bar under the address bar, as in Edge and Chrome: as many as there is room for, the rest under "»", and
 * the pencil opens all of them. One without a name is only its icon. OK opens one (a folder drops down), holding OK has rename, move and so on.
 */
class BookmarksBar(private val activity: MainActivity, private val ui: Ui) : LinearLayout(activity) {
	private val p: Palette get() = ui.palette

	/** The bookmark ◀ ▶ are moving now. */
	private var moving: String? = null
	private val fillLater = Runnable { refresh() }

	init {
		orientation = HORIZONTAL
		gravity = Gravity.CENTER_VERTICAL
		setBackgroundColor(p.bar)
		setPadding(ui.dp(10), 0, ui.dp(8), ui.dp(5))
	}

	override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
		super.onSizeChanged(w, h, oldw, oldh)
		// (not in the middle of laying out)
		if (w != oldw) {
			removeCallbacks(fillLater)
			post(fillLater)
		}
	}

	/** The bookmarks as they are now; the selection stays on the one it was on. */
	fun refresh() {
		val had = findFocus()
		val hadTag = had?.tag
		val hadAt = if (had != null) indexOfChild(had) else -1
		val room = width - paddingLeft - paddingRight
		if (room <= 0) return
		removeAllViews()
		val marks = Store.marks()
		val edit = ui.iconButton(R.drawable.ic_edit, "Your bookmarks: move, rename, folders") { activity.openBookmarks() }
		edit.tag = EDIT
		val pad = ui.dp(6)
		edit.setPadding(pad, pad, pad, pad)
		var left = room - ui.dp(HEIGHT)
		val chips = ArrayList<View>()
		val more = chip(null, "»", null)
		more.tag = MORE
		val moreWide = widthOf(more)
		for ((i, m) in marks.withIndex()) {
			val c = chipOf(m)
			val w = widthOf(c)
			// room for "»" too, unless this is the last one
			if (w + (if (i < marks.size - 1) moreWide else 0) > left) break
			left -= w
			chips.add(c)
		}
		for (c in chips) addView(c, params())
		if (chips.size < marks.size) {
			more.setOnClickListener { activity.showFolder("", spotOf(more), chips.size) }
			addView(more, params())
		}
		if (marks.isEmpty()) addView(ui.text("Bookmarks you add with the star show here", 12f, p.text3), params())
		addView(View(activity), LayoutParams(0, 1, 1f))
		addView(edit, LayoutParams(ui.dp(HEIGHT), ui.dp(HEIGHT)))
		if (hadAt < 0) return
		val again = (0 until childCount).map { getChildAt(it) }.firstOrNull { it.tag != null && it.tag == hadTag }
			?: (hadAt downTo 0).mapNotNull { getChildAt(it) }.firstOrNull { it.isFocusable } ?: edit
		again.requestFocus()
	}

	private fun params() = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ui.dp(HEIGHT)).apply { marginEnd = ui.dp(GAP) }

	private fun widthOf(v: View): Int {
		v.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(ui.dp(HEIGHT), MeasureSpec.EXACTLY))
		return v.measuredWidth + ui.dp(GAP)
	}

	private fun spotOf(v: View): Int = left + v.left

	private fun chip(icon: View?, name: String, mark: Mark?): LinearLayout {
		val c = LinearLayout(activity)
		c.gravity = Gravity.CENTER_VERTICAL
		c.background = ui.focusBg(Color.TRANSPARENT, 10f)
		c.setPadding(ui.dp(8), 0, ui.dp(8), 0)
		c.isFocusable = true
		c.isClickable = true
		c.contentDescription = name
		if (icon != null && mark != null && mark.title.isEmpty()) {
			// no name in the browser either: only the icon, a little larger
			c.addView(icon, LayoutParams(ui.dp(19), ui.dp(19)))
			return c
		}
		if (icon != null) c.addView(icon, LayoutParams(ui.dp(16), ui.dp(16)).apply { marginEnd = ui.dp(7) })
		val t = ui.text(name, if (mark == null) 15f else 12.5f, p.text2, ui.sans)
		t.isSingleLine = true
		t.ellipsize = TextUtils.TruncateAt.END
		t.maxWidth = ui.dp(140)
		c.addView(t)
		c.setOnFocusChangeListener { _, has -> t.setTextColor(if (has) p.text else p.text2) }
		return c
	}

	private fun chipOf(m: Mark): View {
		val c = chip(MarkIcon.of(activity, ui, m), m.name, m)
		c.tag = m.id
		c.isLongClickable = true
		c.setOnClickListener { if (m.isFolder) activity.showFolder(m.id, spotOf(c)) else activity.openMark(m) }
		c.setOnLongClickListener {
			if (moving == null) activity.markMenu(m) { startMoving(m.id) }
			true
		}
		if (moving == m.id) c.background = ui.rounded(p.accentDim, 10f, ui.dp(2), p.green)
		c.setOnKeyListener { _, code, e -> movingKey(m.id, code, e) }
		return c
	}

	// ── Moving one with the arrows ───────────────────────────────────────────────────────────
	val isMoving: Boolean get() = moving != null

	private fun startMoving(id: String) {
		moving = id
		refresh()
		if (!focusOn(id)) {
			moving = null
			return
		}
		activity.toast("◀ ▶ moves it · OK when it’s right")
	}

	fun stopMoving(): Boolean {
		if (moving == null) return false
		moving = null
		refresh()
		return true
	}

	private fun focusOn(id: String): Boolean = (0 until childCount).map { getChildAt(it) }.firstOrNull { it.tag == id }?.requestFocus() == true

	private fun movingKey(id: String, code: Int, e: KeyEvent): Boolean {
		if (moving != id) return false
		val down = e.action == KeyEvent.ACTION_DOWN
		when (code) {
			KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
				val by = if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
				if (down && Store.moveMark(id, by)) {
					refresh()
					// past the last one there is room for: back again (the rest is moved in the list, the pencil)
					if (!focusOn(id)) {
						Store.moveMark(id, -by)
						refresh()
						focusOn(id)
						activity.toast("Further along: use the pencil on the right")
					}
				}
			}
			KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BACK ->
				if (!down) {
					stopMoving()
					activity.marksChanged()
				}
			KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> Unit
			else -> return false
		}
		return true
	}

	// ── The remote ───────────────────────────────────────────────────────────────────────────
	fun focusFirst(): Boolean = isShown && (0 until childCount).map { getChildAt(it) }.firstOrNull { it.isFocusable }?.requestFocus() == true

	/** ◀ ▶ stay on the bar. */
	override fun focusSearch(focused: View?, direction: Int): View? =
		if (direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT) FocusFinder.getInstance().findNextFocus(this, focused, direction) ?: focused
		else super.focusSearch(focused, direction)

	companion object {
		const val HEIGHT = 30
		private const val GAP = 2
		private const val MORE = "»"
		private const val EDIT = "edit"
	}
}
