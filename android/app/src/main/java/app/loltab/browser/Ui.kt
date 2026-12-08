package app.loltab.browser

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/** Small helpers for Loltab's hand-built views (the toolbar, menus and tabs). */
class Ui(private val context: Context, var palette: Palette, var scale: Float) {
	fun dp(v: Float): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v * scale, context.resources.displayMetrics).roundToInt()

	fun dp(v: Int): Int = dp(v.toFloat())

	fun sp(v: Float): Float = v * scale

	/** The Lolish fonts when the app has them (they're added when the APK is built). */
	val sans: Typeface by lazy { font("dmsans_medium.ttf", Typeface.create("sans-serif-medium", Typeface.NORMAL)) }
	val sansBold: Typeface by lazy { font("dmsans_bold.ttf", Typeface.DEFAULT_BOLD) }
	val display: Typeface by lazy { font("fraunces_black_italic.ttf", Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)) }

	private fun font(name: String, fallback: Typeface): Typeface = try {
		Typeface.createFromAsset(context.assets, "fonts/$name")
	} catch (e: Exception) {
		fallback
	}

	fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = Color.TRANSPARENT): GradientDrawable {
		val d = GradientDrawable()
		d.shape = GradientDrawable.RECTANGLE
		d.cornerRadius = dp(radius).toFloat()
		d.setColor(color)
		if (stroke > 0) d.setStroke(stroke, strokeColor)
		return d
	}

	/** Background that lights up when focused (remote) or pressed (touch). */
	fun focusBg(normal: Int, radius: Float, focused: Int = palette.accentDim, ring: Boolean = true): Drawable {
		val s = StateListDrawable()
		val f = rounded(focused, radius, if (ring) dp(2) else 0, palette.accent)
		s.addState(intArrayOf(android.R.attr.state_focused), f)
		s.addState(intArrayOf(android.R.attr.state_pressed), rounded(focused, radius))
		s.addState(intArrayOf(android.R.attr.state_selected), rounded(focused, radius))
		s.addState(intArrayOf(), rounded(normal, radius))
		return s
	}

	fun tint(normal: Int, focused: Int): ColorStateList = ColorStateList(
		arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_selected), intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
		intArrayOf(focused, focused, withAlpha(normal, 0.35f), normal),
	)

	fun withAlpha(color: Int, a: Float): Int = Color.argb((Color.alpha(color) * a).roundToInt(), Color.red(color), Color.green(color), Color.blue(color))

	fun iconButton(icon: Int, description: String, onClick: () -> Unit): ImageView {
		val b = ImageView(context)
		b.setImageResource(icon)
		b.contentDescription = description
		b.imageTintList = tint(palette.text2, palette.accent)
		b.background = focusBg(Color.TRANSPARENT, 12f)
		val pad = dp(9)
		b.setPadding(pad, pad, pad, pad)
		b.isFocusable = true
		b.isClickable = true
		b.setOnClickListener { onClick() }
		return b
	}

	fun text(value: CharSequence, size: Float, color: Int = palette.text, face: Typeface = sans): TextView {
		val t = TextView(context)
		t.text = value
		t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(size))
		t.setTextColor(color)
		t.typeface = face
		t.includeFontPadding = false
		return t
	}

	/** A row in a menu: icon, label, optional value on the right. */
	fun menuRow(icon: Int, label: String, value: String? = null, onClick: () -> Unit): LinearLayout {
		val row = LinearLayout(context)
		row.orientation = LinearLayout.HORIZONTAL
		row.gravity = Gravity.CENTER_VERTICAL
		row.background = focusBg(Color.TRANSPARENT, 12f)
		row.setPadding(dp(14), dp(11), dp(16), dp(11))
		row.isFocusable = true
		row.isClickable = true
		row.setOnClickListener { onClick() }
		val i = ImageView(context)
		i.setImageResource(icon)
		i.imageTintList = ColorStateList.valueOf(palette.text2)
		row.addView(i, LinearLayout.LayoutParams(dp(22), dp(22)))
		val t = text(label, 15f)
		val tp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
		tp.marginStart = dp(14)
		row.addView(t, tp)
		if (value != null) row.addView(text(value, 13f, palette.accent, sansBold))
		row.setOnFocusChangeListener { _, has -> i.imageTintList = ColorStateList.valueOf(if (has) palette.accent else palette.text2) }
		return row
	}

	fun divider(): View {
		val v = View(context)
		v.setBackgroundColor(palette.border)
		v.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxOf(1, dp(1))).apply {
			topMargin = dp(4)
			bottomMargin = dp(4)
		}
		return v
	}

	/** Amber pill button, like Loltube's "Play". */
	fun primaryButton(label: String, onClick: () -> Unit): TextView {
		val b = text(label, 15f, palette.onAccent, sansBold)
		val s = StateListDrawable()
		s.addState(intArrayOf(android.R.attr.state_focused), rounded(palette.accent, 22f, dp(3), palette.text))
		s.addState(intArrayOf(), rounded(palette.accent, 22f))
		b.background = s
		b.setPadding(dp(20), dp(11), dp(20), dp(11))
		b.gravity = Gravity.CENTER
		b.isFocusable = true
		b.isClickable = true
		b.setOnClickListener { onClick() }
		return b
	}

	fun secondaryButton(label: String, onClick: () -> Unit): TextView {
		val b = text(label, 15f, palette.text, sansBold)
		b.background = focusBg(palette.surface2, 22f)
		b.setPadding(dp(20), dp(11), dp(20), dp(11))
		b.gravity = Gravity.CENTER
		b.isFocusable = true
		b.isClickable = true
		b.setOnClickListener { onClick() }
		return b
	}
}
