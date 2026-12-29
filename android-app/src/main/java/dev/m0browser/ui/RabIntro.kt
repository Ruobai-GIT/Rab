package dev.m0browser.ui

import androidx.compose.ui.geometry.Offset
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** One clock, in animator-scaled milliseconds. Coordinates are fractions of
 * the dial, so the same path fits the compact and landscape layouts. */
internal object RabIntro {
    const val Duration = 1968
    const val Launch = 96f
    private const val Stride = 96f
    const val Tile = .56f
    const val Crop = 1.19f
    const val Artwork = 1254f
    const val UnitScale = Tile * Crop / Artwork
    val pivot = Offset(335f, 648f)
    private val socket = (pivot - Offset(Artwork / 2f, Artwork / 2f)) * UnitScale
    private val start = Offset(0f, .175f)

    // Each span takes 96 ms. Spacing the controls closer around the last
    // turn makes the needle slow down *before* it changes direction. Three
    // coincident controls at each end give zero velocity and acceleration.
    private val path = arrayOf(
        start, start, start,
        Offset(.097f, .180f), Offset(.262f, .134f), Offset(.432f, -.013f),
        Offset(.438f, -.257f), Offset(.245f, -.392f), Offset(-.010f, -.400f),
        Offset(-.274f, -.315f), Offset(-.466f, -.142f), Offset(-.453f, .018f),
        Offset(-.352f, .107f), socket - Offset(140f, -91f) * .000707f,
        socket, socket, socket,
    )
    val Dock = Launch + (path.size - 3) * Stride

    fun ease(time: Float, from: Float, to: Float) = SafariMotion.smooth((time - from) / (to - from))

    // Uniform cubic B-spline. Neighbouring spans share position, speed and
    // acceleration. The wake and the two facets use the very same curve.
    fun point(ms: Float): Offset {
        if (ms <= Launch) return start
        if (ms >= Dock) return socket
        val span = (ms - Launch) / Stride
        val i = span.toInt().coerceAtMost(path.size - 4)
        val t = span - i
        val v = 1f - t
        val a = v * v * v
        val b = 4f + t * t * (3f * t - 6f)
        val d = t * t * t
        return (path[i] * a + path[i + 1] * b + path[i + 2] * (6f - a - b - d) + path[i + 3] * d) / 6f
    }

    // Look one span ahead and behind. The final chord lies exactly on the
    // artwork's axis and stays well-defined even when the point is at rest.
    fun bearing(ms: Float): Float {
        val t = ms.coerceIn(Launch, Dock)
        val chord = point(t + Stride) - point(t - Stride)
        return atan2(chord.y, chord.x) * 57.29578f
    }

    const val Pitch = 47f
    const val Roll = -10f
    fun tilt(ms: Float) = 1f - ease(ms, 570f, 1330f)

    // Read the bearing in the tilted dial's plane. Zero is six o'clock.
    // As the needle cuts inside the rim, let its reflection carry on around
    // the glass. Both arrive together, without retracing the final markings.
    fun sweep(ms: Float): Float {
        if (ms >= Dock) return 1f
        val flat = tilt(ms)
        val roll = -Roll * flat * .017453292f
        val p = point(ms)
        val c = cos(roll)
        val s = sin(roll)
        val x = p.x * c - p.y * s
        val y = (p.y * c + p.x * s) / cos(Pitch * flat * .017453292f)
        val turns = atan2(x, y) / 6.2831855f
        val tracked = if (turns < 0f && p.x < 0f) turns + 1f else turns.coerceAtLeast(0f)
        val release = ease(ms, 936f, 1168f)
        return tracked + (ease(ms, 225f, Dock) - tracked) * release
    }
}
