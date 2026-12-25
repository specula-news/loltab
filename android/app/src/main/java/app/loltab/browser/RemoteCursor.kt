package app.loltab.browser

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A mouse pointer for the TV remote: the arrows move it, OK clicks where it points, and at the
 * screen's edges it scrolls the page (with mouse-wheel steps, so scrolling boxes inside the page
 * work too). Up or Down twice, quickly: straight to that edge, so the next press scrolls. Websites are made for a mouse or a finger; this gives them one.
 *
 * The view covers the whole window (toolbar and page), so the pointer can go up onto the toolbar
 * like a real mouse: the button under it is outlined and OK presses it (on the address bar: type
 * an address). Coordinates sent to the page are the WebView's own.
 */
class RemoteCursor(context: Context, private val ui: Ui) : View(context) {
	private var px = -1f
	private var py = -1f
	var speed = 1f
	/** The toolbar and the bookmarks bar, from the top: the pointer may go onto them. */
	var bars: () -> List<View> = { emptyList() }
	/** OK while the pointer is on a toolbar button. */
	var onBarClick: (View) -> Unit = {}
	private var target: View? = null
	private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
	private val edge = Paint(Paint.ANTI_ALIAS_FLAG)
	private val ring = Paint(Paint.ANTI_ALIAS_FLAG)
	private val arrow = Path()
	private val rect = RectF()
	private val me = IntArray(2)
	private val other = IntArray(2)
	private val hide = Runnable { animate().alpha(0f).setDuration(400).start() }
	/** The last short press of Up or Down: a second one right after it takes the pointer to that edge. */
	private var lastKey = 0
	private var lastPress = 0L
	private var glide: ValueAnimator? = null

	init {
		isFocusable = false
		isClickable = false
		edge.style = Paint.Style.STROKE
		edge.strokeJoin = Paint.Join.ROUND
		ring.style = Paint.Style.STROKE
		applyPalette()
	}

	fun applyPalette() {
		fill.color = ui.palette.accent
		edge.color = ui.palette.bg
		edge.strokeWidth = ui.dp(2).toFloat()
		ring.color = ui.palette.accent
		ring.strokeWidth = ui.dp(2).toFloat()
		val s = ui.dp(26).toFloat()
		arrow.reset()
		arrow.moveTo(0f, 0f)
		arrow.lineTo(0f, s)
		arrow.lineTo(s * 0.28f, s * 0.74f)
		arrow.lineTo(s * 0.48f, s * 1.08f)
		arrow.lineTo(s * 0.62f, s * 1.0f)
		arrow.lineTo(s * 0.43f, s * 0.68f)
		arrow.lineTo(s * 0.78f, s * 0.66f)
		arrow.close()
		invalidate()
	}

	/** Where [v] is, in this view's coordinates. */
	private fun spot(v: View): Pair<Float, Float> {
		getLocationInWindow(me)
		v.getLocationInWindow(other)
		return (other[0] - me[0]).toFloat() to (other[1] - me[1]).toFloat()
	}

	override fun onDraw(canvas: Canvas) {
		if (px < 0) return
		target?.let { t ->
			if (t.isShown) {
				val (x, y) = spot(t)
				val pad = ui.dp(2).toFloat()
				rect.set(x - pad, y - pad, x + t.width + pad, y + t.height + pad)
				val r = min(rect.height() / 2f, ui.dp(22).toFloat())
				canvas.drawRoundRect(rect, r, r, ring)
			}
		}
		canvas.save()
		canvas.translate(px, py)
		canvas.drawPath(arrow, fill)
		canvas.drawPath(arrow, edge)
		canvas.restore()
	}

	fun center(web: WebView) {
		if (width == 0) return
		val (wx, wy) = spot(web)
		px = wx + web.width / 2f
		py = wy + web.height / 3f
		target = null
		poke()
	}

	/** Holding OK: the pointer comes out where it was, or in the middle when it was hidden. */
	fun bringOut(web: WebView) {
		if (px < 0 || alpha < 0.5f) center(web) else poke()
		bringToFront()
	}

	/** Shows the pointer again (it fades away when not used). */
	fun poke() {
		removeCallbacks(hide)
		animate().cancel()
		alpha = 1f
		invalidate()
		postDelayed(hide, 6000)
	}

	/** Away at once (Loltab's own screens have nothing to point at). */
	fun hideNow() {
		removeCallbacks(hide)
		animate().cancel()
		alpha = 0f
		target = null
	}

	/** The toolbar button (or other clickable thing) under the pointer, deepest first. */
	private fun pick(v: View, x: Float, y: Float): View? {
		if (v.visibility != VISIBLE || v.width == 0) return null
		val (vx, vy) = spot(v)
		if (x < vx || y < vy || x >= vx + v.width || y >= vy + v.height) return null
		if (v is ViewGroup) {
			for (i in v.childCount - 1 downTo 0) pick(v.getChildAt(i), x, y)?.let { return it }
		}
		return if (v.isClickable || v.isFocusable) v else null
	}

	/**
	 * Handles one remote key while the pointer is active; false for keys it doesn't use.
	 * Up at the top of a page that can't scroll further up goes on up onto the toolbar.
	 */
	fun handleKey(event: KeyEvent, web: WebView): Boolean {
		if (px < 0) center(web)
		val down = event.action == KeyEvent.ACTION_DOWN
		when (event.keyCode) {
			KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
				if (!down) return true
				poke()
				val repeat = event.repeatCount
				val accel = 1f + min(repeat, 18) * 0.3f
				val step = ui.dp(13) * speed * accel
				val margin = ui.dp(3).toFloat()
				val (wx, wy) = spot(web)
				val webTop = wy
				val shown = bars().filter { it.isShown }
				val top = shown.firstOrNull()?.let { spot(it).second } ?: webTop
				val minY = min(top, webTop) + margin
				val maxX = width - margin
				val maxY = wy + web.height - ui.dp(10).toFloat()
				val onBar = py < webTop
				val now = event.eventTime
				val twice = repeat == 0 && event.keyCode == lastKey && now - lastPress < DOUBLE_MS
				if (repeat == 0) {
					lastKey = event.keyCode
					lastPress = now
				} else lastKey = 0
				// Still on its way: it is there now. (Ending one that has ended would bring the pointer back to that edge.)
				glide?.let { if (it.isStarted) it.end() }
				glide = null
				if (twice && !onBar) {
					val edge = when (event.keyCode) {
						KeyEvent.KEYCODE_DPAD_UP -> webTop + margin
						KeyEvent.KEYCODE_DPAD_DOWN -> maxY
						else -> py
					}
					// (Already there: it goes on scrolling, below.)
					if (abs(edge - py) > step) {
						glideTo(edge)
						return true
					}
				}
				when (event.keyCode) {
					KeyEvent.KEYCODE_DPAD_UP -> {
						if (onBar) py = max(minY, py - step)
						else if (py - step < webTop + margin) {
							if (web.canScrollVertically(-1)) {
								py = webTop + margin
								wheel(web, wx, wy, 0f, 1f + repeat * 0.15f)
							} else if (py > webTop + margin + 0.5f) py = webTop + margin
							else py = max(minY, webTop - ui.dp(10) - step / 2f)      // on up, onto the toolbar
						} else py -= step
					}
					KeyEvent.KEYCODE_DPAD_DOWN -> {
						if (onBar) py = if (py + step >= webTop) webTop + margin else py + step
						else if (py + step > maxY) {
							py = maxY
							wheel(web, wx, wy, 0f, -(1f + repeat * 0.15f))
						} else py += step
					}
					KeyEvent.KEYCODE_DPAD_LEFT -> {
						if (px - step < margin) {
							px = margin
							if (!onBar) wheel(web, wx, wy, -1f, 0f)
						} else px -= step
					}
					KeyEvent.KEYCODE_DPAD_RIGHT -> {
						if (px + step > maxX) {
							px = maxX
							if (!onBar) wheel(web, wx, wy, 1f, 0f)
						} else px += step
					}
				}
				target = if (py < webTop) shown.firstNotNullOfOrNull { pick(it, px + 1f, py + 1f) } else null
				if (py >= webTop) hover(web, wx, wy)
				invalidate()
				return true
			}
			KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
				if (!down && event.action == KeyEvent.ACTION_UP) {
					poke()
					val (wx, wy) = spot(web)
					if (py < wy) target?.let { onBarClick(it) }
					else tap(web, wx, wy)
				}
				return true
			}
		}
		return false
	}

	/** OK held with the pointer on a bookmark or the star: what holding does there. False = nothing to hold. */
	fun holdOnBar(): Boolean {
		val t = target ?: return false
		if (alpha < 0.5f || !t.isShown || !t.isLongClickable) return false
		return t.performLongClick()
	}

	/** To the top or bottom edge, quick but visible, so you see where it went. */
	private fun glideTo(y: Float) {
		target = null
		glide = ValueAnimator.ofFloat(py, y).apply {
			duration = 110
			addUpdateListener {
				py = it.animatedValue as Float
				invalidate()
			}
			start()
		}
	}

	/** Back from the toolbar: the pointer goes into the page again (just under the toolbar). */
	fun intoPage(web: WebView) {
		val (_, wy) = spot(web)
		if (py in 0f..wy) py = wy + ui.dp(3)
		target = null
		invalidate()
	}

	/** A finger tap where the pointer is. */
	private fun tap(web: WebView, wx: Float, wy: Float) {
		val x = px - wx + 1f
		val y = py - wy + 1f
		val t = SystemClock.uptimeMillis()
		val d = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0)
		d.source = InputDevice.SOURCE_TOUCHSCREEN
		web.dispatchTouchEvent(d)
		d.recycle()
		val u = MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, x, y, 0)
		u.source = InputDevice.SOURCE_TOUCHSCREEN
		web.dispatchTouchEvent(u)
		u.recycle()
	}

	/** The mouse moved: menus that open on hover open. */
	private fun hover(web: WebView, wx: Float, wy: Float) {
		val e = mouseEvent(MotionEvent.ACTION_HOVER_MOVE, wx, wy, 0f, 0f)
		web.dispatchGenericMotionEvent(e)
		e.recycle()
	}

	/** A mouse-wheel step at the pointer: [v] > 0 scrolls up, [h] > 0 scrolls right. */
	private fun wheel(web: WebView, wx: Float, wy: Float, h: Float, v: Float) {
		val e = mouseEvent(MotionEvent.ACTION_SCROLL, wx, wy, h, v * 1.5f)
		web.dispatchGenericMotionEvent(e)
		e.recycle()
	}

	private fun mouseEvent(action: Int, wx: Float, wy: Float, h: Float, v: Float): MotionEvent {
		val props = MotionEvent.PointerProperties()
		props.id = 0
		props.toolType = MotionEvent.TOOL_TYPE_MOUSE
		val coords = MotionEvent.PointerCoords()
		coords.x = px - wx + 1f
		coords.y = py - wy + 1f
		coords.setAxisValue(MotionEvent.AXIS_HSCROLL, h)
		coords.setAxisValue(MotionEvent.AXIS_VSCROLL, v)
		val t = SystemClock.uptimeMillis()
		return MotionEvent.obtain(t, t, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
	}

	private companion object {
		/** Two presses within this time belong together (tapping along slowly still moves step by step). */
		const val DOUBLE_MS = 280L
	}
}
