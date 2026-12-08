package app.loltab.browser

import android.graphics.Color

/**
 * The Lolish looks, with the exact colours of Lolish's Project and Loltube (userscript theme.js):
 * Lolish amber, Glass, Li'Server purple and YouTube night.
 */
class Palette(
	val id: String,
	val name: String,
	val bg: Int,
	val bar: Int,
	val surface: Int,
	val surface2: Int,
	val border: Int,
	val accent: Int,
	val accentDim: Int,
	val text: Int,
	val text2: Int,
	val text3: Int,
	val onAccent: Int,
	val green: Int,
	val red: Int,
) {
	companion object {
		private fun c(hex: String) = Color.parseColor(hex)

		val AMBER = Palette(
			"amber", "Lolish amber", c("#131110"), c("#171412"), c("#1D1A16"), c("#27221C"), c("#3B342A"),
			c("#F0A63A"), c("#382A18"), c("#F5EDDD"), c("#B3A895"), c("#7A7166"), c("#131110"), c("#8ED3A2"), c("#E5675A"),
		)
		val GLASS = Palette(
			"glass", "Glass", c("#0C0E0D"), c("#121413"), c("#222524"), c("#2C302E"), c("#3A3E3C"),
			c("#FFFFFF"), c("#2E3230"), c("#F7F7F7"), c("#BDC2BF"), c("#8B918E"), c("#101211"), c("#46D369"), c("#FF6B6B"),
		)
		val PURPLE = Palette(
			"purple", "Li'Server purple", c("#120F1A"), c("#15111E"), c("#1A1625"), c("#221D2F"), c("#322B44"),
			c("#B48CFF"), c("#2A2140"), c("#ECE8F6"), c("#A39CB8"), c("#7D7592"), c("#1A0F33"), c("#3FD6C0"), c("#FF6B84"),
		)
		val YOUTUBE = Palette(
			"youtube", "YouTube night", c("#0F0F0F"), c("#121212"), c("#1C1C1C"), c("#272727"), c("#333333"),
			c("#FF0033"), c("#3A1018"), c("#F1F1F1"), c("#AAAAAA"), c("#717171"), c("#FFFFFF"), c("#2BA640"), c("#FF4E45"),
		)

		val ALL = listOf(AMBER, GLASS, PURPLE, YOUTUBE)

		fun of(id: String?): Palette = ALL.firstOrNull { it.id == id } ?: AMBER
	}
}
