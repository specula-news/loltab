package app.loltab.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerMotionTest {
	private val m = PointerMotion()

	/** The steps from picture to picture for a key held [held] pictures long, until it stands still. */
	private fun steps(held: Int, rate: Float = 60f): List<Float> {
		m.press()
		val out = ArrayList<Float>()
		while (m.moving) {
			if (out.size == held) m.release()
			if (m.moving) out.add(m.next(1 / rate))
		}
		return out
	}

	@Test
	fun aShortPressIsOneSmallStep() {
		for (n in 1..4) assertEquals(PointerMotion.STEP, steps(n).sum(), 0.001f)
		assertTrue(steps(1).size > 3) // seen moving, not jumping
		assertEquals(PointerMotion.STEP, steps(2, 50f).sum(), 0.001f)
	}

	@Test
	fun holdingGetsFasterWithoutJumps() {
		val s = steps(90)
		assertTrue(s.zipWithNext().all { (a, b) -> b >= a - 0.001f && b - a < 0.6f })
		assertTrue("0.3 s: ${s.take(18).sum()}", s.take(18).sum() in 30f..60f)
		assertTrue("1.5 s: ${s.sum()}", s.sum() in 800f..1100f)
		// the same way on a slower screen
		assertEquals(s.sum(), steps(75, 50f).sum(), 15f)
	}

	@Test
	fun itStops() {
		m.press()
		repeat(40) { m.next(1 / 60f) }
		m.release()
		assertFalse(m.moving)
		assertEquals(0f, m.next(1 / 60f), 0f)
		m.press()
		m.stop()
		assertFalse(m.moving)
		// a picture that came late makes no jump
		m.press()
		assertTrue(m.next(2f) < 5f)
		// further than a small step, for a short press
		m.press()
		m.atLeast(17f)
		m.release()
		var way = 0f
		while (m.moving) way += m.next(1 / 60f)
		assertEquals(17f, way, 0.001f)
	}
}
