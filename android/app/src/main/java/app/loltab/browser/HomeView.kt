package app.loltab.browser

import android.content.res.ColorStateList
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import kotlin.math.max

/**
 * Loltab Home, as a native screen (it used to be a web page): the time and a greeting, the search box, your
 * bookmarks as tiles, and what Loltab Shield has done. Shows instantly, before any WebView exists.
 */
class HomeView(private val activity: MainActivity, private val ui: Ui) : ScrollView(activity) {
	private val p: Palette get() = ui.palette
	private val column = LinearLayout(activity)
	private lateinit var clock: TextView
	private lateinit var greet: TextView
	private lateinit var sub: TextView
	private lateinit var search: View
	private lateinit var searchHint: TextView
	private lateinit var tiles: LinearLayout
	private lateinit var recentHead: View
	private lateinit var recent: LinearLayout
	private lateinit var stats: LinearLayout
	private lateinit var updateBox: LinearLayout
	private lateinit var updateTitle: TextView
	private lateinit var updateButton: TextView
	private var firstTile: View? = null
	private var cols = 6

	/** The bookmark the arrows are moving now. */
	private var moving: String? = null
	private val tick = object : Runnable {
		override fun run() {
			clock.text = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
			postDelayed(this, 15_000)
		}
	}

	init {
		isFillViewport = true
		isVerticalScrollBarEnabled = false
		setBackgroundColor(p.bg)
		descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
		column.orientation = LinearLayout.VERTICAL
		column.setPadding(ui.dp(36), ui.dp(22), ui.dp(36), ui.dp(40))
		addView(column, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
		build()
	}

	private fun build() {
		column.removeAllViews()
		// (the light behind the chosen tile goes past its row)
		column.clipChildren = false
		column.clipToPadding = false
		// Top line: the brand and the clock.
		val top = LinearLayout(activity)
		top.gravity = Gravity.CENTER_VERTICAL
		val logo = ImageView(activity)
		logo.setImageResource(R.drawable.ic_launcher)
		top.addView(logo, LinearLayout.LayoutParams(ui.dp(34), ui.dp(34)))
		val brand = ui.text("Loltab", 20f, p.text, ui.display)
		top.addView(brand, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(10) })
		top.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f))
		clock = ui.text("", 22f, p.text, ui.sansBold)
		top.addView(clock)
		column.addView(top)

		greet = ui.text("", 38f, p.text, ui.display)
		column.addView(greet, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(22) })
		sub = ui.text("", 15f, p.text2)
		column.addView(sub, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(6) })

		// The search box: OK takes you to the address bar.
		val box = LinearLayout(activity)
		box.gravity = Gravity.CENTER_VERTICAL
		box.isFocusable = true
		box.isClickable = true
		box.background = StateListDrawable().apply {
			addState(intArrayOf(android.R.attr.state_focused), ui.rounded(p.surface2, 28f, ui.dp(3), p.accent))
			addState(intArrayOf(), ui.rounded(p.surface, 28f, ui.dp(1), p.border))
		}
		box.setPadding(ui.dp(20), ui.dp(14), ui.dp(20), ui.dp(14))
		box.setOnClickListener { activity.focusAddress() }
		val icon = ImageView(activity)
		icon.setImageResource(R.drawable.ic_search)
		icon.imageTintList = ColorStateList.valueOf(p.accent)
		box.addView(icon, LinearLayout.LayoutParams(ui.dp(22), ui.dp(22)))
		searchHint = ui.text("", 17f, p.text3)
		box.addView(searchHint, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(14) })
		search = box
		column.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(20) })

		// A new Loltab is ready.
		updateBox = LinearLayout(activity)
		updateBox.gravity = Gravity.CENTER_VERTICAL
		updateBox.background = ui.rounded(p.accentDim, 16f, ui.dp(1), p.accent)
		updateBox.setPadding(ui.dp(18), ui.dp(12), ui.dp(12), ui.dp(12))
		updateTitle = ui.text("", 15f, p.text, ui.sansBold)
		updateBox.addView(updateTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
		updateButton = ui.primaryButton("Install") { activity.installUpdateFromUi() }
		updateBox.addView(updateButton)
		updateBox.visibility = View.GONE
		column.addView(updateBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(16) })

		// Bookmarks.
		val head = LinearLayout(activity)
		head.gravity = Gravity.CENTER_VERTICAL
		head.addView(ui.text("Bookmarks", 18f, p.text, ui.sansBold))
		head.addView(ui.text("   Hold OK on one to rename, move or remove it, or to choose its animation", 12f, p.text3))
		column.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(26) })
		tiles = LinearLayout(activity)
		tiles.orientation = LinearLayout.VERTICAL
		tiles.clipChildren = false
		column.addView(tiles, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(12) })

		// Recently visited sites (one tile per site, newest first).
		val rh = LinearLayout(activity)
		rh.gravity = Gravity.CENTER_VERTICAL
		rh.addView(ui.text("Recently visited", 18f, p.text, ui.sansBold))
		rh.addView(ui.text("   Hold OK on one to bookmark it or take it away", 12f, p.text3))
		recentHead = rh
		column.addView(rh, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(26) })
		recent = LinearLayout(activity)
		recent.orientation = LinearLayout.VERTICAL
		recent.clipChildren = false
		column.addView(recent, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(12) })

		// Loltab Shield.
		column.addView(ui.text("Loltab Shield", 18f, p.text, ui.sansBold), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(26) })
		stats = LinearLayout(activity)
		stats.orientation = LinearLayout.VERTICAL
		column.addView(stats, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(12) })
		refresh()
	}

	/** Everything up to date: greeting, bookmarks, numbers, update. */
	fun refresh() {
		val prefs = activity.prefs
		clock.visibility = if (prefs.bool(Prefs.KEY_CLOCK)) View.VISIBLE else View.GONE
		val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
		greet.text = when {
			h < 5 -> "Good night"
			h < 12 -> "Good morning"
			h < 18 -> "Good afternoon"
			else -> "Good evening"
		}
		val st = Stats.toJson()
		val blocked = st.optLong("blocked")
		sub.text = if (blocked > 0) "Ad-free browsing: ${fmt(blocked)} ads and trackers blocked so far." else "Ad-free browsing, in the Lolish look."
		searchHint.text = "Search ${activity.engineName()} or type a web address"
		buildTiles()
		buildRecent()
		buildStats(st)
		showUpdate(activity.updateInfoNow())
	}

	fun focusFirst(): Boolean = (firstTile ?: search).requestFocus()

	private fun buildTiles() {
		val had = tiles.findFocus()
		val hadTag = had?.tag
		val old = tileViews()
		val hadAt = old.indexOf(had)
		tiles.removeAllViews()
		firstTile = null
		val screenDp = resources.configuration.screenWidthDp / ui.scale
		cols = max(2, ((screenDp - 72) / 150).toInt())
		// The first rows of the bookmarks bar; with hundreds of them the rest is one press away.
		val all = Store.marks()
		val marks = all.take(cols * MAX_ROWS - 2)
		val views = ArrayList<View>()
		for (m in marks) views.add(markTile(m))
		if (all.size > marks.size) views.add(plainTile(R.drawable.ic_star, "All ${Store.markCount()} bookmarks") { activity.openBookmarks() })
		views.add(plainTile(R.drawable.ic_add, "Add a bookmark") { activity.addBookmarkByHand() })
		var row: LinearLayout? = null
		views.forEachIndexed { i, tile ->
			if (i % cols == 0) {
				row = LinearLayout(activity).also {
					it.clipChildren = false
					tiles.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(12) })
				}
			}
			row?.addView(tile, LinearLayout.LayoutParams(0, ui.dp(116), 1f).apply { if (i % cols != 0) marginStart = ui.dp(12) })
		}
		firstTile = views.first()
		val rest = (cols - views.size % cols) % cols
		repeat(rest) { row?.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = ui.dp(12) }) }
		// The selection stays on the same bookmark, or on the one that took its place.
		if (had != null) (views.firstOrNull { it.tag != null && it.tag == hadTag } ?: views[hadAt.coerceIn(0, views.size - 1)]).requestFocus()
	}

	private fun tileViews(): List<View> {
		val out = ArrayList<View>()
		for (i in 0 until tiles.childCount) (tiles.getChildAt(i) as? ViewGroup)?.let { r -> for (j in 0 until r.childCount) if (r.getChildAt(j).isFocusable) out.add(r.getChildAt(j)) }
		return out
	}

	/** The sites visited last: one per site (the newest page of it), up to two rows. */
	private fun buildRecent() {
		val hadFocus = recent.findFocus() != null
		recent.removeAllViews()
		val screenDp = resources.configuration.screenWidthDp / ui.scale
		val cols = max(2, ((screenDp - 72) / 150).toInt())
		val seen = HashSet<String>()
		val items = ArrayList<Pair<String, String>>()
		for ((title, url) in Store.recent(400)) {
			val host = Uri.parse(url).host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: continue
			if (host.isEmpty() || !seen.add(host)) continue
			items.add(title to url)
			if (items.size >= cols * 2) break
		}
		recentHead.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
		var row: LinearLayout? = null
		items.forEachIndexed { i, (title, url) ->
			if (i % cols == 0) {
				row = LinearLayout(activity).also {
					it.clipChildren = false
					recent.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(12) })
				}
			}
			val host = Uri.parse(url).host.orEmpty().removePrefix("www.")
			// a page title is long ("Article – Site"); the site's name fits the tile better
			val tile = recentTile(host, url, title)
			row?.addView(tile, LinearLayout.LayoutParams(0, ui.dp(116), 1f).apply { if (i % cols != 0) marginStart = ui.dp(12) })
		}
		val rest = (cols - items.size % cols) % cols
		if (items.isNotEmpty()) repeat(rest) { row?.addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = ui.dp(12) }) }
		if (hadFocus) (recent.getChildAt(0) as? ViewGroup)?.getChildAt(0)?.requestFocus()
	}

	private fun tileFrame(): FrameLayout {
		val t = FrameLayout(activity)
		t.isFocusable = true
		t.isClickable = true
		t.isLongClickable = true
		t.background = StateListDrawable().apply {
			addState(intArrayOf(android.R.attr.state_focused), ui.rounded(p.surface2, 18f, ui.dp(3), p.accent))
			addState(intArrayOf(), ui.rounded(p.surface, 18f, ui.dp(1), p.border))
		}
		t.setOnFocusChangeListener { v, has ->
			v.translationZ = if (has) ui.dp(8).toFloat() else 0f
			Shine.focus(v, has, 1.08f, p.accent)
		}
		Shine.prepare(t, t, ui.dp(18).toFloat())
		return t
	}

	/** A picture and a name under it. */
	private fun tile(icon: View, name: String): FrameLayout {
		val t = tileFrame()
		val inner = LinearLayout(activity)
		inner.orientation = LinearLayout.VERTICAL
		inner.gravity = Gravity.CENTER
		inner.setPadding(ui.dp(8), ui.dp(10), ui.dp(8), ui.dp(10))
		inner.addView(icon, LinearLayout.LayoutParams(ui.dp(46), ui.dp(46)))
		val label = ui.text(name, 14f, p.text, ui.sansBold)
		label.isSingleLine = true
		label.ellipsize = TextUtils.TruncateAt.END
		label.gravity = Gravity.CENTER
		inner.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) })
		t.addView(inner, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
		t.contentDescription = name
		return t
	}

	private fun markTile(m: Mark): View {
		val t = tile(if (m.isFolder) MarkIcon.folder(activity, ui) else MarkIcon.site(activity, ui, Uri.parse(m.url).host.orEmpty(), m.name, 22f, frame = true), m.name)
		t.tag = m.id
		if (moving == m.id) t.background = ui.rounded(p.accentDim, 18f, ui.dp(3), p.green)
		t.setOnClickListener { activity.openMark(m) }
		t.setOnLongClickListener {
			if (moving == null) activity.markMenu(m, t) { startMoving(m.id) }
			true
		}
		t.setOnKeyListener { _, code, e -> movingKey(m.id, code, e) }
		return t
	}

	private fun recentTile(name: String, url: String, title: String): View {
		val t = tile(MarkIcon.site(activity, ui, Uri.parse(url).host.orEmpty(), name, 22f, frame = true), name)
		if (title.isNotBlank()) t.contentDescription = "$name, $title"
		t.setOnClickListener { activity.go(url) }
		t.setOnLongClickListener {
			activity.recentMenu(name, title, url, t)
			true
		}
		return t
	}

	private fun plainTile(icon: Int, name: String, onClick: () -> Unit): View {
		val i = ImageView(activity)
		i.setImageResource(icon)
		i.imageTintList = ColorStateList.valueOf(p.accent)
		i.setPadding(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6))
		val t = tile(i, name)
		t.tag = name
		t.setOnClickListener { onClick() }
		t.setOnLongClickListener {
			activity.animationMenu(t)
			true
		}
		return t
	}

	/** [tile] itself, or the one that took its place when Home was filled again. */
	fun tileNow(tile: View): View? = if (tile.isAttachedToWindow) tile else tileViews().firstOrNull { it.tag != null && it.tag == tile.tag } ?: firstTile

	// ── Moving a tile with the arrows ────────────────────────────────────────────────────────
	val isMoving: Boolean get() = moving != null

	private fun startMoving(id: String) {
		moving = id
		buildTiles()
		tileViews().firstOrNull { it.tag == id }?.requestFocus()
		activity.toast("The arrows move it · OK when it’s right")
	}

	fun stopMoving(): Boolean {
		if (moving == null) return false
		moving = null
		buildTiles()
		return true
	}

	private fun movingKey(id: String, code: Int, e: KeyEvent): Boolean {
		if (moving != id) return false
		val down = e.action == KeyEvent.ACTION_DOWN
		val by = when (code) {
			KeyEvent.KEYCODE_DPAD_LEFT -> -1
			KeyEvent.KEYCODE_DPAD_RIGHT -> 1
			KeyEvent.KEYCODE_DPAD_UP -> -cols
			KeyEvent.KEYCODE_DPAD_DOWN -> cols
			KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BACK -> {
				if (!down) {
					stopMoving()
					activity.marksChanged()
				}
				return true
			}
			else -> return false
		}
		val shown = tileViews().count { it.tag != null } // (the last tiles are not bookmarks)
		val at = Store.marks().indexOfFirst { it.id == id }
		if (down && at + by in 0 until shown && Store.moveMark(id, by)) buildTiles()
		return true
	}

	private fun buildStats(st: JSONObject) {
		stats.removeAllViews()
		val items = listOf(
			Triple(fmt(st.optLong("blockedToday")), "ads & trackers blocked today", p.accent),
			Triple(fmt(st.optLong("blocked")), "blocked in all", p.text),
			Triple(fmt(st.optLong("ytAds")), "YouTube videos without ads", p.text),
			Triple(fmt(st.optLong("sponsors")), "sponsors & intros skipped", p.green),
			Triple(duration(st.optLong("savedSeconds")), "time saved by skipping", p.text),
			Triple(fmt(st.optLong("popups")), "pop-ups stopped", p.text),
		)
		var row: LinearLayout? = null
		items.forEachIndexed { i, (value, label, color) ->
			if (i % 3 == 0) {
				row = LinearLayout(activity).also {
					stats.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(10) })
				}
			}
			val chip = LinearLayout(activity)
			chip.orientation = LinearLayout.VERTICAL
			chip.background = ui.rounded(p.surface, 14f, ui.dp(1), p.border)
			chip.setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12))
			chip.addView(ui.text(value, 22f, color, ui.sansBold))
			chip.addView(ui.text(label, 12f, p.text2).apply { maxLines = 2 }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(4) })
			row?.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i % 3 != 0) marginStart = ui.dp(10) })
		}
	}

	fun showUpdate(u: JSONObject?) {
		if (u == null || !u.optBoolean("newer")) {
			updateBox.visibility = View.GONE
			return
		}
		updateBox.visibility = View.VISIBLE
		updateTitle.text = "Loltab ${u.optString("latest")} is ready"
	}

	/** Download progress of an update. */
	fun onDownload(percent: Int, installing: Boolean) {
		updateButton.text = if (installing) "Installing…" else "Downloading $percent%"
	}

	/** The download stopped: the button works again. */
	fun downloadEnded() {
		updateButton.text = "Install"
	}

	override fun onAttachedToWindow() {
		super.onAttachedToWindow()
		removeCallbacks(tick)
		post(tick)
	}

	override fun onDetachedFromWindow() {
		removeCallbacks(tick)
		super.onDetachedFromWindow()
	}

	companion object {
		private const val MAX_ROWS = 6

		fun fmt(n: Long): String = String.format("%,d", n).replace(',', ' ')

		fun duration(seconds: Long): String = when {
			seconds < 60 -> "${seconds}s"
			seconds < 3600 -> "${seconds / 60} min"
			else -> "${seconds / 3600} h ${(seconds % 3600) / 60} min"
		}
	}
}
