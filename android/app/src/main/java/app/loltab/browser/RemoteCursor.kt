package app.loltab.browser

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import kotlin.math.min

/**
 * A mouse pointer for the TV remote: the arrows move it, OK clicks where it points, and at the
 * screen's edges it scrolls the page (with mouse-wheel steps, so scrolling boxes inside the page
 * work too). Websites are made for a mouse or a finger; this gives them one.
 *
 * The view sits right on top of the WebView with the same size, so its coordinates are the
 * WebView's.
 */
class RemoteCursor(context: Context, private val ui: Ui) : View(context) {
	private var px = -1f
	private var py = -1f
	var speed = 1f
	private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
	private val edge = Paint(Paint.ANTI_ALIAS_FLAG)
	private val arrow = Path()
	private val hide = Runnable { animate().alpha(0f).setDuration(400).start() }

	init {
		isFocusable = false
		isClickable = false
		edge.style = Paint.Style.STROKE
		edge.strokeJoin = Paint.Join.ROUND
		applyPalette()
	}

	fun applyPalette() {
		fill.color = ui.palette.accent
		edge.color = ui.palette.bg
		edge.strokeWidth = ui.dp(2).toFloat()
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

	override fun onDraw(canvas: Canvas) {
		if (px < 0) return
		canvas.save()
		canvas.translate(px, py)
		canvas.drawPath(arrow, fill)
		canvas.drawPath(arrow, edge)
		canvas.restore()
	}

	fun center() {
		if (width == 0) return
		px = width / 2f
		py = height / 3f
		poke()
	}

	/** Holding OK: the pointer comes out where it was, or in the middle when it was hidden. */
	fun bringOut() {
		if (px < 0 || alpha < 0.5f) center() else poke()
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

	/**
	 * Handles one remote key while the pointer is active; false for keys it doesn't use.
	 * [onTopEdge] runs when Up is pressed at the top of a page that can't scroll further up
	 * (Loltab then moves to the toolbar).
	 */
	fun handleKey(event: KeyEvent, web: WebView, onTopEdge: () -> Unit): Boolean {
		if (px < 0) center()
		val down = event.action == KeyEvent.ACTION_DOWN
		when (event.keyCode) {
			KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
				if (!down) return true
				poke()
				val repeat = event.repeatCount
				val accel = 1f + min(repeat, 18) * 0.3f
				val step = ui.dp(13) * speed * accel
				val margin = ui.dp(3).toFloat()
				val maxX = width - margin
				val maxY = height - ui.dp(10).toFloat()
				when (event.keyCode) {
					KeyEvent.KEYCODE_DPAD_UP -> {
						if (py - step < margin) {
							py = margin
							if (web.canScrollVertically(-1)) wheel(web, 0f, 1f + repeat * 0.15f)
							else if (repeat == 0) onTopEdge()
						} else py -= step
					}
					KeyEvent.KEYCODE_DPAD_DOWN -> {
						if (py + step > maxY) {
							py = maxY
							wheel(web, 0f, -(1f + repeat * 0.15f))
						} else py += step
					}
					KeyEvent.KEYCODE_DPAD_LEFT -> {
						if (px - step < margin) {
							px = margin
							wheel(web, -1f, 0f)
						} else px -= step
					}
					KeyEvent.KEYCODE_DPAD_RIGHT -> {
						if (px + step > maxX) {
							px = maxX
							wheel(web, 1f, 0f)
						} else px += step
					}
				}
				hover(web)
				invalidate()
				return true
			}
			KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
				if (!down && event.action == KeyEvent.ACTION_UP) {
					poke()
					tap(web)
				}
				return true
			}
		}
		return false
	}

	/** A finger tap where the pointer is. */
	private fun tap(web: WebView) {
		val t = SystemClock.uptimeMillis()
		val d = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, px + 1f, py + 1f, 0)
		d.source = InputDevice.SOURCE_TOUCHSCREEN
		web.dispatchTouchEvent(d)
		d.recycle()
		val u = MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, px + 1f, py + 1f, 0)
		u.source = InputDevice.SOURCE_TOUCHSCREEN
		web.dispatchTouchEvent(u)
		u.recycle()
	}

	/** The mouse moved: menus that open on hover open. */
	private fun hover(web: WebView) {
		val e = mouseEvent(MotionEvent.ACTION_HOVER_MOVE, 0f, 0f)
		web.dispatchGenericMotionEvent(e)
		e.recycle()
	}

	/** A mouse-wheel step at the pointer: [v] > 0 scrolls up, [h] > 0 scrolls right. */
	private fun wheel(web: WebView, h: Float, v: Float) {
		val e = mouseEvent(MotionEvent.ACTION_SCROLL, h, v * 1.5f)
		web.dispatchGenericMotionEvent(e)
		e.recycle()
	}

	private fun mouseEvent(action: Int, h: Float, v: Float): MotionEvent {
		val props = MotionEvent.PointerProperties()
		props.id = 0
		props.toolType = MotionEvent.TOOL_TYPE_MOUSE
		val coords = MotionEvent.PointerCoords()
		coords.x = px + 1f
		coords.y = py + 1f
		coords.setAxisValue(MotionEvent.AXIS_HSCROLL, h)
		coords.setAxisValue(MotionEvent.AXIS_VSCROLL, v)
		val t = SystemClock.uptimeMillis()
		return MotionEvent.obtain(t, t, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
	}
}
