package app.loltab.browser

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.Choreographer
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A mouse pointer for the TV remote: the arrows move it, OK clicks where it points, and at the
 * screen's edges it scrolls the page (with mouse-wheel steps, so scrolling boxes inside the page
 * work too). Up or Down twice, quickly: straight to that edge, so the next press scrolls. Websites are made for a mouse or a finger; this gives them one.
 *
 * While an arrow is held the pointer moves with every picture the screen shows ([PointerMotion]), not with the remote's
 * key repeats: those come 20 times a second. The arrow is a small view of its own that is only shifted, so the page
 * under it isn't drawn again for it.
 *
 * The view covers the whole window (toolbar and page), so the pointer can go up onto the toolbar
 * like a real mouse: the button under it is outlined and OK presses it (on the address bar: type
 * an address). Coordinates sent to the page are the WebView's own.
 */
class RemoteCursor(context: Context, private val ui: Ui) : FrameLayout(context) {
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

	private val outline = object : View(context) {
		override fun onDraw(canvas: Canvas) = drawRing(canvas)
	}
	private val picture = object : View(context) {
		override fun onDraw(canvas: Canvas) {
			canvas.translate(edge.strokeWidth, edge.strokeWidth)
			canvas.drawPath(arrow, fill)
			canvas.drawPath(arrow, edge)
		}
	}

	private val motion = PointerMotion()
	private var web: WebView? = null
	/** The arrow that moves it. */
	private var key = 0
	private var lastSign = 0L
	private var lastPicture = 0L
	private var lastHover = 0L
	private var ticking = false
	/** On its way up from the page onto the toolbar. */
	private var leaving = false
	private val tick = Choreographer.FrameCallback { now -> onPicture(now) }

	init {
		isFocusable = false
		isClickable = false
		edge.style = Paint.Style.STROKE
		edge.strokeJoin = Paint.Join.ROUND
		ring.style = Paint.Style.STROKE
		addView(outline, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
		addView(picture, LayoutParams(ui.dp(26 + 8), ui.dp(26 + 8)))
		picture.setLayerType(LAYER_TYPE_HARDWARE, null)
		applyPalette()
	}

	/** Fading is cheap: the arrow and the ring don't lie on each other. */
	override fun hasOverlappingRendering(): Boolean = false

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
		picture.invalidate()
		outline.invalidate()
	}

	/** Where [v] is, in this view's coordinates. */
	private fun spot(v: View): Pair<Float, Float> {
		getLocationInWindow(me)
		v.getLocationInWindow(other)
		return (other[0] - me[0]).toFloat() to (other[1] - me[1]).toFloat()
	}

	private fun drawRing(canvas: Canvas) {
		val t = target ?: return
		if (px < 0 || !t.isShown) return
		val (x, y) = spot(t)
		val pad = ui.dp(2).toFloat()
		rect.set(x - pad, y - pad, x + t.width + pad, y + t.height + pad)
		val r = min(rect.height() / 2f, ui.dp(22).toFloat())
		canvas.drawRoundRect(rect, r, r, ring)
	}

	/** The arrow to where the pointer is. */
	private fun place() {
		picture.translationX = px - edge.strokeWidth
		picture.translationY = py - edge.strokeWidth
	}

	private fun aim(t: View?) {
		if (t === target) return
		target = t
		outline.invalidate()
	}

	fun center(web: WebView) {
		if (width == 0) return
		val (wx, wy) = spot(web)
		px = wx + web.width / 2f
		py = wy + web.height / 3f
		aim(null)
		place()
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
		if (target != null) outline.invalidate()
		postDelayed(hide, 6000)
	}

	/** Away at once (Loltab's own screens have nothing to point at). */
	fun hideNow() {
		stopMoving()
		removeCallbacks(hide)
		animate().cancel()
		alpha = 0f
		aim(null)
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

	// ── Moving ───────────────────────────────────────────────────────────────────────────────
	private val margin: Float get() = ui.dp(3).toFloat()

	/** How far up it may go: the top of the toolbar, or of the page without one. */
	private fun roof(webTop: Float): Float = min(bars().firstOrNull { it.isShown }?.let { spot(it).second } ?: webTop, webTop) + margin

	private fun floor(web: WebView, webTop: Float): Float = webTop + web.height - ui.dp(10)

	private fun startMoving(code: Int, web: WebView) {
		this.web = web
		key = code
		leaving = false
		motion.press()
		if (ticking) return
		ticking = true
		lastPicture = 0L
		Choreographer.getInstance().postFrameCallback(tick)
	}

	/** An arrow was let go, wherever that was noticed. */
	fun release(code: Int) {
		if (code == key) motion.release()
	}

	private fun stopMoving() {
		motion.stop()
		if (!ticking) return
		ticking = false
		Choreographer.getInstance().removeFrameCallback(tick)
	}

	/** The screen is about to show its next picture. */
	private fun onPicture(now: Long) {
		if (!ticking) return
		val w = web
		if (w == null || !w.isAttachedToWindow) return stopMoving()
		// No word from the remote for long: letting go went unnoticed.
		if (motion.held && SystemClock.uptimeMillis() - lastSign > QUIET_MS) motion.release()
		val way = motion.next(if (lastPicture == 0L) 1 / 60f else (now - lastPicture) / 1e9f) * ui.dp(100) / 100f * speed
		lastPicture = now
		val (wx, wy) = spot(w)
		val x = px
		val y = py
		when (key) {
			KeyEvent.KEYCODE_DPAD_LEFT -> px = max(margin, px - way)
			KeyEvent.KEYCODE_DPAD_RIGHT -> px = min(width - margin, px + way)
			// from the page it stops at the page's top first: there it scrolls
			KeyEvent.KEYCODE_DPAD_UP -> py = max(if (leaving || py < wy) roof(wy) else wy + margin, py - way)
			KeyEvent.KEYCODE_DPAD_DOWN -> py = min(floor(w, wy), py + way)
		}
		if (px != x || py != y) {
			place()
			aim(if (py < wy) under() else null)
		}
		val more = motion.moving
		// The page hears of it a little less often than the screen shows it, and always where it ends.
		if (py >= wy && (!more || now - lastHover > HOVER_NS)) {
			lastHover = now
			hover(w, wx, wy)
		}
		if (more) Choreographer.getInstance().postFrameCallback(tick) else ticking = false
	}

	/** What the pointer is on in the bars. */
	private fun under(): View? = bars().filter { it.isShown }.firstNotNullOfOrNull { pick(it, px + 1f, py + 1f) }

	override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
		super.onWindowFocusChanged(hasWindowFocus)
		if (!hasWindowFocus) motion.release()
	}

	override fun onDetachedFromWindow() {
		stopMoving()
		super.onDetachedFromWindow()
	}

	/**
	 * Handles one remote key while the pointer is active; false for keys it doesn't use.
	 * Up at the top of a page that can't scroll further up goes on up onto the toolbar.
	 */
	fun handleKey(event: KeyEvent, web: WebView): Boolean {
		if (px < 0) center(web)
		val down = event.action == KeyEvent.ACTION_DOWN
		val code = event.keyCode
		when (code) {
			KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
				if (!down) {
					release(code)
					return true
				}
				poke()
				lastSign = SystemClock.uptimeMillis()
				val repeat = event.repeatCount
				val (wx, wy) = spot(web)
				val top = wy + margin
				val bottom = floor(web, wy)
				val onBar = py < wy
				val now = event.eventTime
				val twice = repeat == 0 && code == lastKey && now - lastPress < DOUBLE_MS
				if (repeat == 0) {
					lastKey = code
					lastPress = now
				} else lastKey = 0
				// Still on its way: it is there now. (Ending one that has ended would bring the pointer back to that edge.)
				glide?.let { if (it.isStarted) it.end() }
				glide = null
				if (twice && !onBar) {
					val to = when (code) {
						KeyEvent.KEYCODE_DPAD_UP -> top
						KeyEvent.KEYCODE_DPAD_DOWN -> bottom
						else -> py
					}
					// (Already there: it goes on scrolling, below.)
					if (abs(to - py) > ui.dp(16) * speed) {
						stopMoving()
						glideTo(to)
						return true
					}
				}
				if (repeat == 0 || !motion.held || key != code) startMoving(code, web)
				if (onBar) return true
				// At the edge the page scrolls, a wheel step for each word from the remote.
				when (code) {
					KeyEvent.KEYCODE_DPAD_UP -> if (py < top + 0.5f) {
						if (web.canScrollVertically(-1)) wheel(web, wx, wy, 0f, 1f + repeat * 0.15f)
						else if (!leaving) {
							startMoving(code, web) // on up, onto the toolbar, slowly again: one press is enough to be on something there
							leaving = true
							motion.atLeast((py - wy + ui.dp(17)) / (ui.dp(100) / 100f * speed))
						}
					}
					KeyEvent.KEYCODE_DPAD_DOWN -> if (py > bottom - 0.5f) wheel(web, wx, wy, 0f, -(1f + repeat * 0.15f))
					KeyEvent.KEYCODE_DPAD_LEFT -> if (px < margin + 0.5f) wheel(web, wx, wy, -1f, 0f)
					KeyEvent.KEYCODE_DPAD_RIGHT -> if (px > width - margin - 0.5f) wheel(web, wx, wy, 1f, 0f)
				}
				return true
			}
			KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
				if (down) stopMoving() else if (event.action == KeyEvent.ACTION_UP) {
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
		aim(null)
		glide = ValueAnimator.ofFloat(py, y).apply {
			duration = 110
			addUpdateListener {
				py = it.animatedValue as Float
				place()
			}
			start()
		}
	}

	/** Back from the toolbar: the pointer goes into the page again (just under the toolbar). */
	fun intoPage(web: WebView) {
		val (_, wy) = spot(web)
		if (py in 0f..wy) py = wy + ui.dp(3)
		aim(null)
		place()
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

		/** A held key says so many times a second. Nothing for this long: it isn't held any more. */
		const val QUIET_MS = 900L
		const val HOVER_NS = 45_000_000L
	}
}
