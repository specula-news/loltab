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
import android.widget.ScrollView
import android.widget.TextView
import app.loltab.browser.filters.FilterLists
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/**
 * Settings as a native screen (it used to be a web page), with every option it had: the sections on the left, their
 * rows on the right. ◀ ▶ change a value, OK switches or opens, Back goes to the sections, Back again closes.
 */
class SettingsScreen(private val activity: MainActivity, private val ui: Ui, start: String?) : LinearLayout(activity) {
	private val p: Palette get() = ui.palette
	private val prefs: Prefs get() = activity.prefs

	private class Section(val id: String, val title: String, val icon: Int)

	private val sections = listOf(
		Section("look", "Look", R.drawable.ic_palette),
		Section("browsing", "Browsing", R.drawable.ic_globe),
		Section("sites", "Bookmarks & page size", R.drawable.ic_zoom),
		Section("adblock", "Ad blocking", R.drawable.ic_shield),
		Section("youtube", "YouTube", R.drawable.ic_play_box),
		Section("privacy", "Privacy & data", R.drawable.ic_lock),
		Section("remote", "Remote & screen", R.drawable.ic_mouse),
		Section("liserver", "Cloud (Li’Server)", R.drawable.ic_cloud),
		Section("about", "Updates & about", R.drawable.ic_info),
	)
	private var current = sections.firstOrNull { it.id == start } ?: sections[0]
	private val navRows = LinkedHashMap<String, View>()
	private val nav = LinearLayout(activity)
	private val rows = LinearLayout(activity)
	private val rowsScroll = ScrollView(activity)
	private val title = ui.text("", 24f, p.text, ui.display)

	/** Rows whose value is changed with ◀ ▶ (they keep those keys). */
	private val steppers = HashSet<View>()

	/** Download progress of an update, for the Install row. */
	private var installButton: TextView? = null

	init {
		orientation = VERTICAL
		setBackgroundColor(p.bg)
		isClickable = true
		val head = LinearLayout(activity)
		head.gravity = Gravity.CENTER_VERTICAL
		head.setPadding(ui.dp(28), ui.dp(18), ui.dp(28), ui.dp(10))
		val icon = ImageView(activity)
		icon.setImageResource(R.drawable.ic_settings)
		icon.imageTintList = ColorStateList.valueOf(p.accent)
		head.addView(icon, LayoutParams(ui.dp(26), ui.dp(26)))
		head.addView(ui.text("Settings", 28f, p.text, ui.display), LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(12) })
		head.addView(ui.text("◀ ▶ change a value · Back: the sections, then close", 12f, p.text3))
		addView(head)

		val body = LinearLayout(activity)
		body.orientation = HORIZONTAL
		val navScroll = ScrollView(activity)
		navScroll.isVerticalScrollBarEnabled = false
		nav.orientation = VERTICAL
		nav.setPadding(ui.dp(18), ui.dp(4), ui.dp(10), ui.dp(30))
		navScroll.addView(nav)
		body.addView(navScroll, LayoutParams(ui.dp(250), ViewGroup.LayoutParams.MATCH_PARENT))
		body.addView(View(activity).apply { setBackgroundColor(p.border) }, LayoutParams(maxOf(1, ui.dp(1)), ViewGroup.LayoutParams.MATCH_PARENT).apply {
			topMargin = ui.dp(10)
			bottomMargin = ui.dp(20)
		})
		val right = LinearLayout(activity)
		right.orientation = VERTICAL
		right.setPadding(ui.dp(20), ui.dp(4), ui.dp(30), ui.dp(60))
		right.addView(title)
		rows.orientation = VERTICAL
		right.addView(rows, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(10) })
		rowsScroll.addView(right)
		rowsScroll.isVerticalScrollBarEnabled = true
		body.addView(rowsScroll, LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
		addView(body, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

		for (s in sections) navRows[s.id] = navRow(s)
		show(current, focusRows = false)
	}

	fun focusFirst(): Boolean = navRows[current.id]?.requestFocus() == true

	/** Back: from the rows to the sections first. True = handled (the screen stays). */
	fun onBack(): Boolean {
		if (rows.findFocus() != null) {
			navRows[current.id]?.requestFocus()
			return true
		}
		return false
	}

	override fun dispatchKeyEvent(event: KeyEvent): Boolean {
		if (event.action == KeyEvent.ACTION_DOWN) {
			val focus = findFocus()
			when (event.keyCode) {
				KeyEvent.KEYCODE_DPAD_RIGHT -> if (focus != null && isIn(focus, nav)) {
					show(current, focusRows = true)
					return true
				}
				KeyEvent.KEYCODE_DPAD_LEFT -> if (focus != null && isIn(focus, rows) && focus !in steppers) {
					navRows[current.id]?.requestFocus()
					return true
				}
			}
		}
		return super.dispatchKeyEvent(event)
	}

	/** The arrows stay on this screen (they went on to the toolbar behind it). */
	override fun focusSearch(focused: View?, direction: Int): View? = FocusFinder.getInstance().findNextFocus(this, focused, direction)

	private fun isIn(v: View, parent: View): Boolean {
		var x: Any? = v
		while (x is View) {
			if (x === parent) return true
			x = x.parent
		}
		return false
	}

	private fun navRow(s: Section): View {
		val r = LinearLayout(activity)
		r.gravity = Gravity.CENTER_VERTICAL
		r.isFocusable = true
		r.isClickable = true
		r.background = ui.focusBg(Color.TRANSPARENT, 12f)
		r.setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11))
		val i = ImageView(activity)
		i.setImageResource(s.icon)
		i.imageTintList = ColorStateList.valueOf(p.text2)
		r.addView(i, LayoutParams(ui.dp(20), ui.dp(20)))
		val t = ui.text(s.title, 15f, p.text2, ui.sansBold)
		r.addView(t, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(12) })
		r.setOnFocusChangeListener { _, has ->
			i.imageTintList = ColorStateList.valueOf(if (has || current === s) p.accent else p.text2)
			t.setTextColor(if (has || current === s) p.text else p.text2)
			if (has && current !== s) show(s, focusRows = false)
		}
		r.setOnClickListener { show(s, focusRows = true) }
		nav.addView(r, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(2) })
		return r
	}

	private fun show(s: Section, focusRows: Boolean) {
		current = s
		for ((id, r) in navRows) {
			r.isSelected = id == s.id
			val ll = r as LinearLayout
			(ll.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(if (id == s.id || r.hasFocus()) p.accent else p.text2)
			(ll.getChildAt(1) as TextView).setTextColor(if (id == s.id || r.hasFocus()) p.text else p.text2)
		}
		title.text = s.title
		rows.removeAllViews()
		steppers.clear()
		installButton = null
		when (s.id) {
			"look" -> look()
			"browsing" -> browsing()
			"sites" -> sites()
			"adblock" -> adblock()
			"youtube" -> youtube()
			"privacy" -> privacy()
			"remote" -> remote()
			"liserver" -> liserver()
			"about" -> about()
		}
		rowsScroll.scrollTo(0, 0)
		if (focusRows) rows.post { firstRow()?.requestFocus() }
	}

	private fun firstRow(): View? {
		for (i in 0 until rows.childCount) {
			val v = rows.getChildAt(i)
			if (v.isFocusable && v.visibility == View.VISIBLE) return v
		}
		return null
	}

	private fun refresh() = show(current, focusRows = false).also { rows.post { firstRow()?.requestFocus() } }

	// ── Rows ─────────────────────────────────────────────────────────────────────────────────
	private class RowViews(val row: LinearLayout, val title: TextView, val detail: TextView, val value: TextView)

	private fun header(text: String) {
		rows.addView(ui.text(text.uppercase(), 12f, p.accent, ui.sansBold).apply {
			letterSpacing = 0.12f
			setPadding(ui.dp(14), ui.dp(18), 0, ui.dp(6))
		})
	}

	private fun note(text: String): TextView {
		val t = ui.text(text, 13f, p.text2)
		t.setLineSpacing(0f, 1.25f)
		t.setPadding(ui.dp(14), ui.dp(8), ui.dp(14), ui.dp(8))
		rows.addView(t)
		return t
	}

	private fun row(title: String, detail: String?, dot: Int? = null): RowViews {
		val r = LinearLayout(activity)
		r.gravity = Gravity.CENTER_VERTICAL
		r.isFocusable = true
		r.isClickable = true
		r.background = ui.focusBg(Color.TRANSPARENT, 12f)
		r.minimumHeight = ui.dp(48)
		r.setPadding(ui.dp(14), ui.dp(8), ui.dp(12), ui.dp(8))
		if (dot != null) {
			val d = View(activity)
			d.background = GradientDrawable().apply {
				shape = GradientDrawable.OVAL
				setColor(dot)
			}
			r.addView(d, LayoutParams(ui.dp(12), ui.dp(12)).apply { marginEnd = ui.dp(12) })
		}
		val texts = LinearLayout(activity)
		texts.orientation = VERTICAL
		val t = ui.text(title, 15f, p.text, ui.sansBold)
		texts.addView(t)
		val d = ui.text(detail.orEmpty(), 12.5f, p.text2)
		d.maxLines = 3
		d.ellipsize = TextUtils.TruncateAt.END
		d.visibility = if (detail.isNullOrEmpty()) View.GONE else View.VISIBLE
		texts.addView(d, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(3) })
		r.addView(texts, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
		val v = ui.text("", 14f, p.accent, ui.sansBold)
		r.addView(v, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(12) })
		rows.addView(r, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = ui.dp(2) })
		return RowViews(r, t, d, v)
	}

	private fun toggle(title: String, detail: String?, get: () -> Boolean, set: (Boolean) -> Unit): RowViews {
		val v = row(title, detail)
		fun show() {
			val on = get()
			v.value.text = if (on) "On" else "Off"
			v.value.setTextColor(if (on) p.accent else p.text3)
		}
		show()
		v.row.setOnClickListener {
			set(!get())
			show()
		}
		return v
	}

	private fun prefToggle(key: String, title: String, detail: String? = null, after: ((Boolean) -> Unit)? = null) =
		toggle(title, detail, { prefs.bool(key) }) {
			prefs.set(key, it)
			after?.invoke(it)
		}

	/** "‹ value ›": OK or ▶ for the next choice, ◀ for the one before. */
	private fun <T> cycle(title: String, detail: String?, options: List<Pair<T, String>>, get: () -> T, dot: Int? = null, set: (T) -> Unit): RowViews {
		val v = row(title, detail, dot)
		fun show() {
			val cur = get()
			v.value.text = "‹  " + (options.firstOrNull { it.first.toString() == cur.toString() }?.second ?: cur.toString()) + "  ›"
		}
		fun step(by: Int) {
			val cur = get()
			val i = options.indexOfFirst { it.first.toString() == cur.toString() }.let { if (it < 0) 0 else it }
			set(options[(i + by + options.size) % options.size].first)
			show()
		}
		show()
		v.row.setOnClickListener { step(1) }
		v.row.setOnKeyListener { _, code, e ->
			if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return@setOnKeyListener false
			if (e.action == KeyEvent.ACTION_DOWN) step(if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1)
			true
		}
		steppers.add(v.row)
		return v
	}

	private fun prefCycle(key: String, title: String, detail: String?, options: List<Pair<Any, String>>) =
		cycle(title, detail, options, { prefs.raw(key) }) { prefs.set(key, it) }

	private fun action(title: String, detail: String?, button: String, onClick: (RowViews) -> Unit): RowViews {
		val v = row(title, detail)
		v.value.text = button
		v.value.setTextColor(p.accent)
		v.row.setOnClickListener { onClick(v) }
		return v
	}

	private fun percents(vararg n: Int): List<Pair<Any, String>> = n.map { Pair<Any, String>(it, "$it%") }

	// ── Sections ─────────────────────────────────────────────────────────────────────────────
	private fun look() {
		cycle("Theme", "The colours of Loltab", Palette.ALL.map { it.id to it.name }, { prefs.string(Prefs.KEY_THEME) }) { prefs.set(Prefs.KEY_THEME, it) }
		prefCycle(Prefs.KEY_UI_SCALE, "Toolbar size", "Bigger buttons for TVs and car screens", percents(80, 90, 100, 115, 130, 150))
		prefToggle(Prefs.KEY_CLOCK, "Clock on Loltab Home")
		header("Tiles on Loltab Home")
		prefToggle(Prefs.KEY_SHINE, "Selected tile is animated", "Off: it only grows a little")
		val about = { Shine.STYLES[prefs.int(Prefs.KEY_SHINE_STYLE).coerceIn(0, Shine.STYLES.lastIndex)].about }
		var style: RowViews? = null
		style = cycle("Animation", about(), Shine.STYLES.mapIndexed { i, s -> i to s.name }, { prefs.int(Prefs.KEY_SHINE_STYLE).coerceIn(0, Shine.STYLES.lastIndex) }) {
			prefs.set(Prefs.KEY_SHINE_STYLE, it)
			style?.detail?.text = about()
		}
		cycle("Animation speed", "Hold OK on a tile on Loltab Home to try them out", Shine.SPEEDS.mapIndexed { i, s -> i to s }, { prefs.int(Prefs.KEY_SHINE_SPEED).coerceIn(0, Shine.SPEEDS.lastIndex) }) { prefs.set(Prefs.KEY_SHINE_SPEED, it) }
	}

	private fun browsing() {
		cycle("Search engine", "What the address bar searches with", activity.searchEngineList(), { prefs.string(Prefs.KEY_SEARCH) }) { prefs.set(Prefs.KEY_SEARCH, it) }
		action("Home page", prefs.string(Prefs.KEY_HOME_PAGE).ifEmpty { "Loltab Home" }, "Change") { v ->
			activity.askText("Home page", "Address (empty: Loltab Home)", prefs.string(Prefs.KEY_HOME_PAGE)) { typed ->
				var u = typed.trim()
				if (u.isNotEmpty() && !u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
				prefs.set(Prefs.KEY_HOME_PAGE, u)
				v.detail.text = u.ifEmpty { "Loltab Home" }
			}
		}
		val auto = if (activity.isTvDevice) "Automatic (on)" else "Automatic (off)"
		prefCycle(Prefs.KEY_DESKTOP, "Desktop sites", "Ask websites for their computer version", listOf("auto" to auto, "on" to "Always", "off" to "Never"))
		prefCycle(Prefs.KEY_TEXT_ZOOM, "Text size on websites", null, percents(80, 90, 100, 115, 130, 150, 175, 200))
		prefToggle(Prefs.KEY_RESTORE_TABS, "Open my tabs again", "Loltab starts with the tabs you had open")
		if (!activity.isTvDevice) action("Default browser", "Open links from other apps in Loltab", "Choose") { activity.openDefaultBrowserSettings() }
	}

	private fun sites() {
		val sizes = percents(50, 60, 70, 80, 90, 100, 110, 125, 150, 175, 200)
		prefCycle(Prefs.KEY_PAGE_ZOOM, "Page size on every site", "How big websites are. A site can have its own size (also: the page size button in the toolbar).", sizes)
		fun sizeRow(name: String, host: String) {
			val opts = listOf<Pair<Any, String>>(0 to "Like every site") + sizes
			cycle(name, host, opts, { prefs.obj(Prefs.KEY_SITE_ZOOM).optInt(host, 0) as Any }) { v: Any ->
				prefs.setSiteZoom(host, (v as Int).takeIf { it > 0 })
			}
		}
		header("Bookmarks")
		val n = Store.markCount()
		action("Your bookmarks", "Move, rename, change the address, folders", if (n == 1) "1 bookmark" else "$n bookmarks") { activity.openBookmarks() }
		action("Add a bookmark", "Type its address; it shows in the bookmarks bar and on Loltab Home", "Add") { activity.addBookmarkByHand { refresh() } }
		val from = Store.browserNames()
		action("My bookmarks from Chrome and Edge", if (from.isEmpty()) "With Google on your phone, or an add-on for Edge. Later changes follow by themselves" else "From ${from.joinToString(" and ")}", if (from.isEmpty()) "Get them" else "Look") { activity.computerBookmarks() }
		action("Bookmarks from a file", "The file that a browser exports, or the one from Google", "Choose") { activity.importBookmarks() }
		prefCycle(Prefs.KEY_MARKS_BAR, "Bookmarks bar", "Under the address bar, as in Edge and Chrome (not on a narrow screen)",
			listOf("all" to "Always", "web" to "Not on Home", "off" to "Off"))
		header("Page size of your bookmarks")
		// (Those on the bar: with hundreds of bookmarks this would be a very long list. Any site: the page size button on it.)
		val hosts = HashSet<String>()
		for (m in Store.marks()) {
			if (hosts.size >= 40) break
			if (m.isFolder) continue
			val h = Prefs.siteKey(Uri.parse(m.url).host) ?: continue
			if (hosts.add(h)) sizeRow(m.name, h)
		}
		if (hosts.isEmpty()) note("No bookmarks yet. Add one with the star in the address bar, or here.")
		val own = prefs.obj(Prefs.KEY_SITE_ZOOM)
		val rest = own.keys().asSequence().filter { it !in hosts }.sorted().toList()
		if (rest.isNotEmpty()) {
			header("Other sites with their own size")
			for (h in rest) sizeRow(h, h)
		}
	}

	private fun adblock() {
		prefToggle(Prefs.KEY_ADBLOCK, "Block ads and trackers", "On every website, with the filter lists below")
		prefToggle(Prefs.KEY_POPUPS, "Block pop-ups", "Windows a page opens on its own, and pop-ups to ad sites")
		prefCycle(Prefs.KEY_COOKIES, "Cookie pop-ups", "Answered for you. Say no: yes only where a site has no other way. One nobody can answer is put away.",
			listOf("reject" to "Say no", "accept" to "Say yes", "off" to "Leave them"))
		header("Filter lists")
		for (l in FilterLists.ALL) {
			toggle(l.name, l.about, { prefs.obj(Prefs.KEY_LISTS).optBoolean(l.id) }) { on ->
				val lists = prefs.obj(Prefs.KEY_LISTS)
				lists.put(l.id, on)
				prefs.set(Prefs.KEY_LISTS, lists)
			}
		}
		prefToggle(Prefs.KEY_LISTS_AUTO, "Update the lists every week")
		lateinit var info: TextView
		fun infoText(extra: String = ""): String {
			val b = Blocker.info()
			val updated = prefs.long(Prefs.KEY_LISTS_UPDATED)
			val whenText = if (updated > 0) DateFormat.getDateInstance().format(Date(updated)) else "never (using the copies built into Loltab)"
			return "Lists downloaded: $whenText. ${HomeView.fmt(b.optLong("networkRules"))} blocking rules, ${HomeView.fmt(b.optLong("cosmeticRules"))} hiding rules in use." +
				(if (extra.isNotEmpty()) "\n$extra" else "")
		}
		action("Update the lists now", null, "Update") { v ->
			v.value.text = "Updating…"
			Blocker.updateLists { ok, errors ->
				activity.runOnUiThread {
					v.value.text = "Update"
					info.text = infoText("$ok list(s) updated" + if (errors.isNotEmpty()) ". Problems: " + errors.joinToString("; ") else ".")
				}
			}
		}
		info = note(infoText())
		header("Sites without ad blocking")
		val allow = prefs.array(Prefs.KEY_ALLOW)
		if (allow.length() == 0) note("None. Switch ad blocking off for one site with the Shield in the address bar.")
		for (i in 0 until allow.length()) {
			val h = allow.optString(i)
			action(h, null, "Block ads again") { v ->
				prefs.setAllowlisted(h, false)
				// the selection moves to the next site (else the one before, else the sections) before this row goes
				val at = rows.indexOfChild(v.row)
				val next: View? = rows.getChildAt(at + 1) ?: rows.getChildAt(at - 1)?.takeIf { it.isFocusable } ?: navRows[current.id]
				next?.requestFocus()
				rows.removeView(v.row)
			}
		}
	}

	private fun youtube() {
		prefToggle(Prefs.KEY_YT_ADS, "Remove YouTube ads", "Video ads, ads in the feed and the “ad blockers are not allowed” box")
		prefToggle(Prefs.KEY_HIDE_SHORTS, "Hide Shorts")
		header("SponsorBlock")
		prefToggle(Prefs.KEY_SPONSORBLOCK, "Skip sponsors and intros", "Uses the parts other viewers marked on sponsor.ajay.app")
		prefToggle(Prefs.KEY_SB_TOAST, "Say what was skipped", "A short note at the bottom of the video")
		prefToggle(Prefs.KEY_SB_MARKERS, "Mark the parts on the timeline")
		val modes = listOf("skip" to "Skip", "show" to "Only mark", "off" to "Off")
		for ((id, name, about, color) in SB) {
			cycle(name, about, modes, { prefs.obj(Prefs.KEY_SB_CATEGORIES).optString(id, "off") }, Color.parseColor(color)) { v ->
				val cats = prefs.obj(Prefs.KEY_SB_CATEGORIES)
				cats.put(id, v)
				prefs.set(Prefs.KEY_SB_CATEGORIES, cats)
			}
		}
	}

	private fun privacy() {
		prefToggle(Prefs.KEY_THIRD_PARTY_COOKIES, "Allow third-party cookies", "Some logins and embedded videos need them; trackers use them too")
		header("Clear")
		for ((what, name, about) in listOf(
			Triple("history", "History", "Pages you visited"),
			Triple("cookies", "Cookies and site data", "Signs you out of websites"),
			Triple("cache", "Cached files", "Pictures and files kept to load sites faster"),
			Triple("all", "Everything", "All of the above"),
		)) {
			action(name, about, "Clear") { v ->
				val clear = {
					activity.clearData(what)
					v.value.text = "Cleared"
				}
				if (what == "cache") clear() else activity.confirm("Clear ${name.lowercase()}?", "This can’t be undone.", "Clear") { clear() }
			}
		}
	}

	private fun remote() {
		val auto = if (activity.isTvDevice) "Automatic (on)" else "Automatic (off)"
		prefCycle(Prefs.KEY_CURSOR, "Remote pointer", "A mouse pointer for the remote on websites (blue button switches it)", listOf("auto" to auto, "on" to "On", "off" to "Off"))
		prefCycle(Prefs.KEY_CURSOR_SPEED, "Pointer speed", null, percents(60, 80, 100, 130, 160, 200))
		prefCycle(Prefs.KEY_ORIENTATION, "Screen orientation", null, listOf("auto" to "Automatic", "landscape" to "Landscape", "portrait" to "Portrait"))
		note("Remote buttons: red or Menu = menu · green = address bar · yellow = tabs · blue = pointer on/off · ▶‖ = play/pause · hold OK on a web page = pointer.")
	}

	// ── Cloud (Li'Server): your user there, what is synced and when ──────────────────────────
	private fun liserver() {
		val host = LiSync.base()?.removePrefix("https://")
		header("Cloud (Li’Server)")
		if (LiSync.signedIn) {
			action("Account", "${LiSync.user} on ${host ?: "your Li’Server"}", "Sign out") {
				activity.confirm("Sign out of Li’Server?", "Your settings and bookmarks stay on this TV; they are no longer synced.", "Sign out") {
					activity.background({ LiSync.signOut() }, null) {
						activity.toast("Signed out of Li’Server")
						refresh()
					}
				}
			}
		} else {
			action("Account", "Not signed in · with your phone and a QR code, or your user name and password", "Sign in") {
				signIn { refresh() }
			}
		}
		val addr = action(
			"Li’Server address",
			if (LiSync.address.isEmpty()) "The Li’Server your updates come from (Lolflix’s, or Updates & about › Update server)" else "Typed here",
			host ?: "Not set",
		) { editAddress() }
		action(
			"Sync automatically",
			"On: saved to the cloud a few seconds after each change, and a newer copy is taken when Loltab starts. Off: this TV only.",
			if (LiSync.onServer) "On" else "Off",
		) {
			if (LiSync.onServer) {
				LiSync.keepLocal()
				activity.toast("Settings are kept on this TV only")
				refresh()
			} else if (!LiSync.signedIn) {
				signIn()
			} else {
				keepOnServer()
			}
		}
		val saved = row("Saved from this TV", if (LiSync.changedSinceSync && LiSync.savedAt > 0) "Changed here since then" else null)
		saved.value.text = LiSync.formatTime(LiSync.savedAt)
		saved.value.setTextColor(p.text2)
		val newest = row("Newest copy on Li’Server", null)
		newest.value.setTextColor(p.text2)
		newest.value.text = if (LiSync.signedIn) "Looking…" else "Sign in to see"
		LiSync.lastRemote?.let { newest.value.text = copyText(it) }
		val loaded = row("Loaded on this TV", null)
		loaded.value.text = LiSync.formatTime(LiSync.loadedAt)
		loaded.value.setTextColor(p.text2)
		row("What is synced", LiSync.whatIsSynced())
		note("Never synced: cookies, history, open tabs, passwords, the update server. Every Li’Server user has their own copy.")
		header("Share with others on Li’Server")
		if (LiSync.trying) {
			action("Trying ${LiSync.tryingName}’s settings", "Your own are kept on this TV. Syncing is paused until you choose.", "Go back to my own") {
				activity.background({ LiSync.goBack() }, { e -> activity.toast(e.message ?: "Couldn’t go back") }) { }
			}
			action("Keep them", "They become your own settings (saved to the cloud when Sync automatically is on)", "Keep") {
				LiSync.keepTried()
				activity.toast("They are your own settings now")
				refresh()
			}
		}
		val shareRow = action("Share my settings", shareDetail(), if (LiSync.sharing) "On" else "Off") { v -> toggleShare(v) }
		action("Try someone’s settings", "The look and settings others here share; your own are kept to go back to", "Choose") { v ->
			if (!LiSync.signedIn) {
				signIn { refresh() }
				return@action
			}
			v.value.text = "Looking…"
			activity.background({ LiSync.sharedCopies() }, { e ->
				v.value.text = "Choose"
				activity.toast(e.message ?: "Li’Server couldn’t be reached")
			}) { copies ->
				v.value.text = "Choose"
				if (copies.isEmpty()) {
					activity.toast("Nobody else shares their Loltab settings yet")
					return@background
				}
				activity.choices("Try someone’s settings", copies.map { c ->
					"${c.name} · ${LiSync.formatTime(c.saved * 1000)}" to { confirmTry(c) }
				} + ("Cancel" to { }))
			}
		}
		header("Cloud actions")
		action("Save to cloud now", "This TV’s settings and bookmarks replace the copy on Li’Server", "Save") { v ->
			if (!LiSync.signedIn) {
				signIn { refresh() }
				return@action
			}
			v.value.text = "Saving…"
			activity.background({ LiSync.upload() }, { e ->
				v.value.text = "Save"
				activity.toast(e.message ?: "Li’Server couldn’t be reached")
			}) {
				activity.toast("Saved")
				refresh()
			}
		}
		action("Load from cloud", "The copy on Li’Server replaces this TV’s settings and bookmarks (asks first)", "Load") {
			if (!LiSync.signedIn) signIn { refresh() } else loadFromServer()
		}
		action("Sync all my apps now", "Loltab, Lolflix and LolTube each save their changes or take the newer copy (the others only when signed in there)", "Sync") { v ->
			if (!LiSync.signedIn) {
				activity.toast("Sign in first")
				return@action
			}
			v.value.text = "Syncing…"
			LiSync.askOtherApps(activity)
			activity.background({ LiSync.smartSync() }, { e ->
				v.value.text = "Sync"
				activity.toast(e.message ?: "Li’Server couldn’t be reached")
			}) { what ->
				// a loaded copy reopens Settings by itself (and says so)
				if (!what.startsWith("Loaded")) {
					activity.toast(what)
					refresh()
				}
			}
		}
		if (LiSync.signedIn) {
			activity.background({
				LiSync.refreshServer()
				LiSync.fetch().also { LiSync.lastRemote = it }
			}, { e -> if (newest.value.isAttachedToWindow) newest.value.text = e.message?.take(40) ?: "Couldn’t look" }) { r ->
				if (newest.value.isAttachedToWindow) newest.value.text = copyText(r)
			}
			activity.background({ LiSync.shareState() }, { e ->
				if (shareRow.row.isAttachedToWindow) {
					shareRow.detail.text = e.message ?: "Couldn’t ask Li’Server"
					shareRow.detail.visibility = View.VISIBLE
				}
			}) { st ->
				if (shareRow.row.isAttachedToWindow) {
					shareRow.value.text = if (st.shared) "On" else "Off"
					shareRow.detail.text = shareDetail()
					shareRow.detail.visibility = View.VISIBLE
				}
			}
		}
		if (host == null && LiSync.address.isEmpty()) {
			activity.background({
				LiSync.refreshServer()
				LiSync.base()
			}, { }) { b -> if (b != null) addr.value.text = b.removePrefix("https://") }
		}
	}

	private fun shareDetail(): String =
		(if (LiSync.sharing && LiSync.sharedSince > 0) "Shared since ${LiSync.formatTime(LiSync.sharedSince)}"
		else "Everyone with an account on your Li’Server can try your look and settings") +
			" · never your sign-ins, cookies, bookmarks, history or home page"

	private fun toggleShare(v: RowViews) {
		if (!LiSync.signedIn) {
			signIn { refresh() }
			return
		}
		if (LiSync.trying) {
			activity.toast("Go back to your own settings or keep these first")
			return
		}
		if (LiSync.sharing) {
			v.value.text = "…"
			activity.background({ LiSync.unshare() }, { e ->
				v.value.text = "On"
				activity.toast(e.message ?: "Li’Server couldn’t be reached")
			}) {
				activity.toast("Your settings are no longer shared")
				refresh()
			}
			return
		}
		activity.confirm(
			"Share your Loltab settings?",
			"Everyone with an account on your Li’Server can see and try your look and settings: theme, sizes, ad blocking, YouTube choices and page sizes per site. Never shared: sign-ins, passwords, cookies, bookmarks, history, your home page, the Li’Server address.",
			"Share",
		) {
			v.value.text = "…"
			activity.background({ LiSync.share() }, { e ->
				v.value.text = "Off"
				activity.toast(e.message ?: "Li’Server couldn’t be reached")
			}) {
				activity.toast("Your settings are shared")
				refresh()
			}
		}
	}

	private fun confirmTry(c: LiSync.SharedCopy) {
		activity.confirm(
			"Try ${c.name}’s settings?",
			"Their look and settings replace yours on this TV for now; your own are kept (Settings › Cloud › Go back to my own). Your sign-ins, bookmarks, history and home page stay as they are, and syncing pauses while you try.",
			"Try",
		) {
			activity.background({ LiSync.trySettings(c) }, { e -> activity.toast(e.message ?: "Couldn’t load them") }) { }
		}
	}

	/** "17 Dec 2026, 04:12 · TCL TV", or "None yet". */
	private fun copyText(r: LiSync.Remote): String =
		if (r.settings == null || r.saved <= 0) "None yet"
		else LiSync.formatTime(r.saved * 1000) + (if (r.device.isNotBlank()) " · ${r.device.take(24)}" else "")

	private fun editAddress() {
		activity.askText("Li’Server address", "https://your-server:5000 (empty: the one updates come from)", LiSync.address) { typed ->
			val t = typed.trim()
			if (t.isNotEmpty() && UpdateServer.httpsBase(t) == null) {
				activity.toast("Use an https address, like https://example.com:5000")
				return@askText
			}
			LiSync.setAddress(t)
			activity.background({ LiSync.refreshServer() }, { }) { refresh() }
		}
	}

	/** With the phone (or a password), and which settings count; [then] once that is done. */
	private fun signIn(then: (() -> Unit)? = null) = activity.signInToSync {
		if (isAttachedToWindow) refresh()
		then?.invoke()
	}

	private fun keepOnServer() = activity.chooseCopy { if (isAttachedToWindow) refresh() }

	private fun loadFromServer() {
		activity.background({ LiSync.fetch() }, { e -> activity.toast(e.message ?: "Li’Server couldn’t be reached") }) { remote ->
			if (remote.settings == null) {
				activity.toast("Li’Server has no settings saved for ${LiSync.user} yet")
				return@background
			}
			LiSync.lastRemote = remote
			activity.confirm("Load the copy from ${copyText(remote)}?", "The settings and bookmarks saved on Li’Server replace this TV’s.", "Load") {
				// Loltab then shows Settings again with the loaded settings (and says so)
				activity.background({ LiSync.apply(remote) }, { e -> activity.toast(e.message ?: "Couldn’t load it") }) { }
			}
		}
	}

	private fun savedFrom(r: LiSync.Remote): String = listOf(
		r.device,
		if (r.saved > 0) DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.saved * 1000)) else "",
	).filter { it.isNotBlank() }.joinToString(", ")

	private fun about() {
		val r = row("Loltab ${BuildConfig.VERSION_NAME}", "The Lolish browser: Loltube’s look, without ads")
		r.value.text = "specula-news/Loltab"
		r.value.setTextColor(p.text3)
		prefToggle(Prefs.KEY_AUTO_UPDATE, "Look for updates every day")
		lateinit var status: TextView
		fun serverText(s: JSONObject?): String = when {
			s == null -> "Your Li’Server first, GitHub when it can’t be reached"
			s.optString("host").isEmpty() -> "GitHub · Lolflix shares your Li’Server here once it has one, or type its address"
			else -> "Li’Server at ${s.optString("host")}" + (if (s.optBoolean("fromLolflix")) ", from Lolflix" else "") + " · GitHub as backup"
		}
		var server: JSONObject? = null
		val serverRow = action("Update server", serverText(null), "Change") { v ->
			activity.askText("Update server", "Your Li’Server’s address (empty: the one Lolflix uses)", server?.optString("own").orEmpty()) { typed ->
				activity.background({
					val t = typed.trim()
					if (t.isNotEmpty() && UpdateServer.httpsBase(t) == null) throw IllegalArgumentException("Use an https address, like https://example.com:5000")
					prefs.set(Prefs.KEY_UPDATE_SERVER, t)
					activity.updateServerStatus()
				}, { e -> status.text = e.message }) { s ->
					server = s
					v.detail.text = serverText(s)
				}
			}
		}
		activity.background({ activity.updateServerStatus() }, null) { s ->
			server = s
			serverRow.detail.text = serverText(s)
		}
		lateinit var installRow: RowViews
		fun statusText(u: JSONObject?): String = when {
			u == null -> ""
			u.optBoolean("newer") -> "Loltab ${u.optString("latest")} is ready" + (u.optString("from").takeIf { it.isNotEmpty() }?.let { " (from $it)." } ?: ".")
			else -> "You have the newest Loltab."
		}
		action("Check for updates", null, "Check") { v ->
			v.value.text = "Checking…"
			activity.background({ activity.checkForUpdate(force = true) }, { e ->
				v.value.text = "Check"
				status.text = "Couldn’t check for updates: ${e.message}"
			}) { u ->
				v.value.text = "Check"
				status.text = statusText(u)
				installRow.row.visibility = if (u.optBoolean("newer")) View.VISIBLE else View.GONE
			}
		}
		installRow = action("Install the update", null, "Install") { v ->
			v.value.text = "Downloading…"
			activity.installUpdateFromUi()
		}
		installButton = installRow.value
		val u = activity.updateInfoNow()
		installRow.row.visibility = if (u?.optBoolean("newer") == true) View.VISIBLE else View.GONE
		status = note(statusText(u))
		action("Send a report", "What went wrong lately (pages that didn’t load, crashes, failed updates) goes to your Li’Server; nothing personal", "Send") { v ->
			v.value.text = "Sending…"
			Reports.sendNow { error ->
				activity.runOnUiThread {
					v.value.text = if (error == null) "Sent" else "Send"
					if (error != null) activity.toast("Couldn’t send it: $error")
				}
			}
		}
		header("Your other apps")
		OurApps.ALL.forEach { otherApp(it) }
		header("What Loltab has done for you")
		val st = Stats.toJson()
		note("${HomeView.fmt(st.optLong("blocked"))} ads and trackers blocked · ${HomeView.fmt(st.optLong("popups"))} pop-ups stopped · " +
			"${HomeView.fmt(st.optLong("ytAds"))} YouTube videos without ads · ${HomeView.fmt(st.optLong("sponsors"))} sponsors and intros skipped " +
			"(${HomeView.duration(st.optLong("savedSeconds"))} saved)")
		action("Reset the counters", null, "Reset") { v ->
			Stats.reset()
			v.value.text = "Done"
		}
		header("Thanks to")
		note("EasyList, EasyPrivacy, Peter Lowe, Frellwit, URLhaus and AdGuard for the filter lists · cookie pop-ups are answered by autoconsent, © DuckDuckGo (Mozilla Public License 2.0) · SponsorBlock by Ajay Ramachandran and its community · " +
			"the YouTube ad removal follows uBlock Origin, TizenTube and Loltube · DM Sans and Fraunces (SIL Open Font License) · Material Icons and ZXing (Apache 2.0).")
	}

	/** One of our other apps: which version is here, and Install, Update or Open. */
	private fun otherApp(app: OurApp) {
		var newest: Release? = null
		var checked = false
		lateinit var v: RowViews
		fun show() {
			val (status, button) = OurApps.state(OurApps.installed(activity, app)?.second, newest?.version, checked)
			v.detail.text = "${app.about} · $status"
			v.value.text = button
		}
		v = action(app.name, app.about, "") {
			val here = OurApps.installed(activity, app)
			val r = newest
			when {
				r != null && (here == null || Net.isNewer(r.version, here.second)) -> activity.installOther(app, r) { said -> if (said != null) v.value.text = said else show() }
				here != null -> if (!OurApps.open(activity, here.first)) activity.toast("${app.name} can’t be opened")
				else -> activity.toast(if (checked) "The newest ${app.name} couldn’t be looked up" else "Looking for the newest ${app.name}…")
			}
		}
		show()
		activity.background({
			activity.updateServerStatus()
			OurApps.latest(app)
		}, {
			checked = true
			show()
		}) { r ->
			newest = r
			checked = true
			show()
		}
	}

	/** Update download progress. */
	fun onDownload(percent: Int, installing: Boolean) {
		installButton?.text = if (installing) "Installing…" else "$percent%"
	}

	/** The download stopped: the button works again. */
	fun downloadEnded() {
		installButton?.text = "Install"
	}

	private data class Sb(val id: String, val name: String, val about: String, val color: String)

	companion object {
		private val SB = listOf(
			Sb("sponsor", "Sponsor", "Paid promotion inside the video", "#00d400"),
			Sb("intro", "Intro", "Intro animations and title sequences", "#00ffff"),
			Sb("selfpromo", "Self-promotion", "Merch, Patreon and the creator’s other channels", "#ffff00"),
			Sb("interaction", "Subscribe reminder", "“Like and subscribe”, follow me on…", "#cc00ff"),
			Sb("outro", "End cards & credits", "The last seconds full of video suggestions", "#0202ed"),
			Sb("preview", "Preview & recap", "Clips of what’s coming or what happened before", "#008fd6"),
			Sb("music_offtopic", "Non-music part", "Talking in music videos", "#ff9900"),
			Sb("filler", "Filler tangent", "Jokes and side stories that aren’t the topic", "#7300ff"),
		)
	}
}
