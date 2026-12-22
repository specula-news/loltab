package app.loltab.browser

import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.FocusFinder
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.DateFormat
import java.util.Calendar
import java.util.Date

/** History as a native screen: search it, open a page (OK), or hold OK to open it in a new tab or remove it. */
class HistoryScreen(private val activity: MainActivity, private val ui: Ui) : LinearLayout(activity) {
	private val p: Palette get() = ui.palette
	private val list = LinearLayout(activity)
	private val search = EditText(activity)
	private var limit = PAGE
	private val refill = Runnable { fill() }

	init {
		orientation = VERTICAL
		setBackgroundColor(p.bg)
		isClickable = true
		setPadding(ui.dp(28), ui.dp(18), ui.dp(28), 0)
		val head = LinearLayout(activity)
		head.gravity = Gravity.CENTER_VERTICAL
		val icon = ImageView(activity)
		icon.setImageResource(R.drawable.ic_history)
		icon.imageTintList = ColorStateList.valueOf(p.accent)
		head.addView(icon, LayoutParams(ui.dp(26), ui.dp(26)))
		head.addView(ui.text("History", 28f, p.text, ui.display), LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(12) })
		head.addView(ui.secondaryButton("Clear history") {
			activity.confirm("Clear history?", "All the pages you visited. This can’t be undone.", "Clear") {
				Store.clearHistory()
				activity.clearData("history")
				fill()
			}
		})
		addView(head)

		search.background = ui.focusBg(p.surface, 22f)
		search.hint = "Search your history"
		search.setHintTextColor(p.text3)
		search.setTextColor(p.text)
		search.typeface = ui.sans
		search.textSize = ui.sp(15f)
		search.isSingleLine = true
		search.inputType = InputType.TYPE_CLASS_TEXT
		search.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
		search.setPadding(ui.dp(18), ui.dp(12), ui.dp(18), ui.dp(12))
		search.addTextChangedListener(object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
			override fun afterTextChanged(s: Editable?) {
				limit = PAGE
				// a moment after the last letter: a hundred rows for each one made typing slow
				removeCallbacks(refill)
				postDelayed(refill, 250)
			}
		})
		addView(search, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(14) })

		val scroll = ScrollView(activity)
		list.orientation = VERTICAL
		list.setPadding(0, ui.dp(8), 0, ui.dp(40))
		scroll.addView(list)
		addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = ui.dp(8) })
		fill()
	}

	fun focusFirst(): Boolean = focusFrom(0) || search.requestFocus()

	/** The first row at place [at] in the list or after it. */
	private fun focusFrom(at: Int): Boolean {
		for (i in at until list.childCount) {
			val v = list.getChildAt(i)
			if (v.isFocusable) return v.requestFocus()
		}
		return false
	}

	/** The arrows stay on this screen (they went on to the toolbar behind it). */
	override fun focusSearch(focused: View?, direction: Int): View? = FocusFinder.getInstance().findNextFocus(this, focused, direction)

	private fun fill() {
		list.removeAllViews()
		val items = Store.historyJson(search.text.toString(), limit + 1)
		if (items.length() == 0) {
			list.addView(ui.text(if (search.text.isEmpty()) "No history yet." else "Nothing found.", 15f, p.text2).apply { setPadding(ui.dp(14), ui.dp(16), 0, 0) })
			return
		}
		var lastDay = ""
		val dayFmt = DateFormat.getDateInstance(DateFormat.FULL)
		val timeFmt = DateFormat.getTimeInstance(DateFormat.SHORT)
		for (i in 0 until minOf(items.length(), limit)) {
			val h = items.optJSONObject(i) ?: continue
			val time = h.optLong("time")
			val day = dayName(time, dayFmt)
			if (day != lastDay) {
				lastDay = day
				list.addView(ui.text(day.uppercase(), 12f, p.accent, ui.sansBold).apply {
					letterSpacing = 0.1f
					setPadding(ui.dp(14), ui.dp(16), 0, ui.dp(6))
				})
			}
			list.addView(entry(h.optString("title"), h.optString("url"), timeFmt.format(Date(time))))
		}
		if (items.length() > limit) {
			val more = ui.secondaryButton("Show more") {
				limit += PAGE
				val at = list.childCount - 1
				fill()
				// on to the first of the new rows (the button that had the selection is gone)
				if (!focusFrom(at)) focusFirst()
			}
			list.addView(more, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(12) })
		}
	}

	private fun dayName(time: Long, fmt: DateFormat): String {
		val c = Calendar.getInstance()
		val today = c.get(Calendar.DAY_OF_YEAR) to c.get(Calendar.YEAR)
		c.add(Calendar.DAY_OF_YEAR, -1)
		val yesterday = c.get(Calendar.DAY_OF_YEAR) to c.get(Calendar.YEAR)
		c.timeInMillis = time
		val d = c.get(Calendar.DAY_OF_YEAR) to c.get(Calendar.YEAR)
		return when (d) {
			today -> "Today"
			yesterday -> "Yesterday"
			else -> fmt.format(Date(time))
		}
	}

	private fun entry(title: String, url: String, time: String): View {
		val r = LinearLayout(activity)
		r.gravity = Gravity.CENTER_VERTICAL
		r.isFocusable = true
		r.isClickable = true
		r.isLongClickable = true
		r.background = ui.focusBg(Color.TRANSPARENT, 12f)
		r.setPadding(ui.dp(14), ui.dp(9), ui.dp(14), ui.dp(9))
		val texts = LinearLayout(activity)
		texts.orientation = VERTICAL
		val host = Uri.parse(url).host?.removePrefix("www.").orEmpty()
		val t = ui.text(title.ifBlank { host.ifEmpty { url } }, 15f, p.text, ui.sansBold)
		t.isSingleLine = true
		t.ellipsize = TextUtils.TruncateAt.END
		texts.addView(t)
		val u = ui.text(url.removePrefix("https://").removePrefix("http://"), 12f, p.text3)
		u.isSingleLine = true
		u.ellipsize = TextUtils.TruncateAt.END
		texts.addView(u, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(3) })
		r.addView(texts, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
		r.addView(ui.text(time, 13f, p.text2), LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = ui.dp(12) })
		r.setOnClickListener {
			activity.closeScreen()
			activity.go(url)
		}
		r.setOnLongClickListener {
			activity.choices(title.ifBlank { host }, listOf(
				"Open in a new tab" to {
					activity.closeScreen()
					activity.newTab(url, foreground = true)
					Unit
				},
				"Bookmark it" to {
					Store.addFavorite(title, url)
					activity.toast("Bookmarked")
				},
				"Remove from history" to {
					Store.removeHistory(url)
					// the selection moves to the row below (or above) before this one goes
					val at = list.indexOfChild(r)
					if (!focusFrom(at + 1)) (at - 1 downTo 0).firstOrNull { list.getChildAt(it).isFocusable }?.let { list.getChildAt(it).requestFocus() } ?: search.requestFocus()
					list.removeView(r)
				},
			))
			true
		}
		return r
	}

	companion object {
		private const val PAGE = 150
	}
}
