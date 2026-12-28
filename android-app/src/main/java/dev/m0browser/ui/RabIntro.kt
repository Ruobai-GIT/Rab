package dev.m0browser.ui

import androidx.compose.ui.geometry.Offset
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** One clock, in animator-scaled milliseconds. All coordinates are fractions
 * of the dial, so the same path fits the compact and landscape layouts. */
internal object RabIntro {
    const val Duration = 1968
    const val Dock = 1440f
    const val Tile = .56f
    const val Crop = 1.19f
    const val Artwork = 1254f
    const val UnitScale = Tile * Crop / Artwork
    val pivot = Offset(335f, 648f)
    private val socket = (pivot - Offset(Artwork / 2f, Artwork / 2f)) * UnitScale

    fun ease(time: Float, from: Float, to: Float) = SafariMotion.smooth((time - from) / (to - from))
    fun progress(time: Float) = ease(time, 160f, Dock)

    // Quintic blending keeps curvature continuous where the foreshortened
    // ellipse peels away from the bezel into the straight stroke of the R.
    private fun blend(t: Float): Float {
        val u = t.coerceIn(0f, 1f)
        return u * u * u * (10f + u * (-15f + 6f * u))
    }

    fun point(u: Float): Offset {
        val a = 6.2831855f * u
        val x = sin(a)
        val orbit = Offset(.47f * x, .31f * cos(a) - .088f * x - .045f - .09f * (1f - blend(u / .26f)))
        val approach = socket + Offset(140f, -91f) * (.011f * (u - 1f))
        val mix = blend((u - .695f) / .305f)
        return orbit * (1f - mix) + approach * mix
    }

    // Average the bearing over a short arc. A point tangent would whip the tip
    // around the tight inside turn. The final bearing matches the artwork.
    fun bearing(u: Float): Float {
        val reach = .108f * (1f - ease(u, .81f, 1f)) + .001f
        val tangent = point(u + reach) - point(u - reach)
        return atan2(tangent.y, tangent.x) * 57.29578f
    }
}
