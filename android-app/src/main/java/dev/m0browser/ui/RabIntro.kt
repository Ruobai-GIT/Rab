package dev.m0browser.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.geometry.Offset
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Keep the shared timeline in milliseconds. A layer reads this state at draw
 * time and gets the final pose even when a frame skips the whole interval. */
@Composable
internal fun State<Float>.introWindow(start: Float, end: Float): State<Float> =
    remember(this, start, end) {
        derivedStateOf(structuralEqualityPolicy()) { value.coerceIn(start, end) }
    }

/** One clock, in animator-scaled milliseconds. Coordinates are fractions of
 * the dial, so the same path fits the compact and landscape layouts. */
internal object RabIntro {
    const val Duration = 1760
    const val Launch = 96f
    private const val Stride = 80f
    private const val SpanCount = 14
    const val Dock = Launch + SpanCount * Stride
    const val StepTolerance = .003f

    const val TitleStart = 880f
    const val TitleEnd = 1280f
    const val SubtitleStart = 976f
    const val SubtitleEnd = 1424f
    const val ActionsStart = 1120f
    const val ActionsAvailable = 1488f
    const val ActionsEnd = 1552f

    const val NeedleStart = 64f
    const val NeedleVisible = 176f
    const val NeedleFade = 1264f
    const val NeedleEnd = 1344f
    const val FlightStart = 128f
    const val UnfoldStart = 16f
    const val UnfoldEnd = 352f
    const val GleamStart = 80f
    const val GleamEnd = 432f
    const val WakeDuration = 280f
    const val GlassStart = 400f
    const val GlassEnd = 896f
    const val ShineStart = 1040f
    const val ShineEnd = 1456f

    const val TiltStart = 480f
    const val TiltEnd = 1120f
    const val SweepStart = 192f
    const val SweepRelease = 784f
    const val SweepEnd = 984f
    const val DialStart = 240f
    const val DialEnd = 944f
    const val LightStart = 320f
    const val LightFull = 608f
    const val LightFade = 1008f
    const val LockStart = 976f
    const val PulseStart = 1024f
    const val PulseEnd = 1536f

    const val SkyEnd = 784f
    const val DriftStart = 112f
    const val DriftEnd = 1280f
    const val PullbackStart = 128f
    const val PullbackEnd = 1152f
    const val PullbackZoom = .054f
    const val SettleStart = 1104f
    const val SettlePeak = 1232f
    const val SettleEnd = 1472f
    const val Tile = .56f
    const val Crop = 1.19f
    const val Artwork = 1254f
    const val UnitScale = Tile * Crop / Artwork
    val pivot = Offset(335f, 648f)
    private val socket = (pivot - Offset(Artwork / 2f, Artwork / 2f)) * UnitScale
    private val start = Offset(0f, .175f)

    // Each span takes 80 ms. Spacing the controls closer around the last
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
    init {
        check(path.size - 3 == SpanCount) { "Intro controls must match the timeline" }
    }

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

    const val Pitch = 38f
    const val Roll = -7f
    fun tilt(ms: Float) = 1f - ease(ms, TiltStart, TiltEnd)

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
        val release = ease(ms, SweepRelease, SweepEnd)
        return tracked + (ease(ms, SweepStart, Dock) - tracked) * release
    }
}
