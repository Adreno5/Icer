package adreno.turneler.client

import adreno.turneler.navigation.Point2
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Clip the first pass through the rendered boat, even when an outgoing stroke starts behind it. */
fun visibleStart(points: List<Point2>, skip: Double, boat: Point2, radius: Double): Double {
    if (points.size < 2) return 0.0
    val r2 = radius * radius
    val start = skip.coerceIn(0.0, points.lastIndex.toDouble())
    val first = start.toInt()
    if (first == points.lastIndex) return start
    val p = points[first] + (points[first + 1] - points[first]) * (start - first)
    if ((p - boat).lengthSquared() >= r2 && (0..first).any { (points[it] - boat).lengthSquared() < r2 }) {
        // Already clipped the outbound pass. Keep the return leg of a loop intact.
        return start
    }
    var entered = false
    for (i in first until points.lastIndex) {
        val d = points[i + 1] - points[i]
        val rel = points[i] - boat
        val n = d.lengthSquared()
        if (n == 0.0) continue
        val dot = d.dot(rel)
        val t = maxOf(0.0, start - i)
        if (!entered) {
            // Stop at the first local minimum. A later return leg may run beside this one.
            val closest = (-dot / n).coerceIn(t, 1.0)
            if ((rel + d * closest).lengthSquared() >= r2) {
                if (closest < 1.0) return start
                continue
            }
            entered = true
        }
        if ((points[i + 1] - boat).lengthSquared() < r2) continue
        val exit = (sqrt(maxOf(0.0, dot * dot + n * (r2 - rel.lengthSquared()))) - dot) / n
        return i + exit.coerceIn(t, 1.0)
    }
    return if (entered) points.lastIndex.toDouble() else start
}

/** Immutable readout. Animation never advances the driver or obtains its next input. */
data class PilotDisplay(
    val status: String,
    val speed: Double,
    val keys: String,
    val support: String,
    val plan: String,
    val candidates: List<TrialDisplay> = emptyList(),
)

data class TrialDisplay(val key: String, val support: String, val rms: String)

/** Cap elapsed time after a suspended window so a transition still gets intermediate frames. */
class FrameClock {
    private var last = 0L

    fun step(now: Long = System.nanoTime()): Double {
        val elapsed = if (last == 0L) 0.0 else (now - last) / 1e9
        last = now
        return elapsed.coerceIn(0.0, 0.035)
    }
}

internal fun ease(t: Double) = t.coerceIn(0.0, 1.0).let { it * it * (3 - 2 * it) }

internal fun mixPixel(a: Int, b: Int, t: Double) = a + ((b - a) * t).roundToInt()

internal fun blend(a: Int, b: Int, t: Double): Int {
    fun channel(shift: Int) = mixPixel((a ushr shift) and 255, (b ushr shift) and 255, t) shl shift
    return channel(24) or channel(16) or channel(8) or channel(0)
}

/** A pulse which returns to rest at both ends of a transition. */
fun stretch(t: Double) = 4.0 * t * (1.0 - t)

/** Opposite keys share a single actuator. A reversal passes through neutral within one boat tick. */
class KeyAxis(private val positive: Char, private val negative: Char) {
    private var position = 0.0

    fun step(keys: String, seconds: Double) {
        val target = when {
            positive in keys -> 1.0
            negative in keys -> -1.0
            else -> 0.0
        }
        val reach = seconds * 40.0
        position += (target - position).coerceIn(-reach, reach)
    }

    fun pressure(key: Char) = ease(if (key == positive) position else -position)
}

class Phase(open: Boolean = false) {
    private var time = if (open) 1.0 else 0.0
    val value get() = ease(time)

    fun step(open: Boolean, seconds: Double, duration: Double = 0.18): Double {
        time = (time + (if (open) seconds else -seconds) / duration).coerceIn(0.0, 1.0)
        return value
    }
}

/** A continuous target such as a scroll offset, drag coordinate or slider value. */
class Follow(var value: Double) {
    fun step(target: Double, seconds: Double, response: Double = 24.0): Double {
        val remaining = (target - value) * exp(-seconds * response)
        value = if (abs(remaining) < 0.05) target else target - remaining
        return value
    }
}

/** Reverse in place on backtracking. Queue a third value until the current transition ends. */
class Reveal<T : Any>(initial: T) {
    var current = initial
        private set
    var incoming: T? = null
        private set
    private var time = 0.0
    val fraction get() = ease(time)
    /** A measurement is indivisible. Exchange it at the crest of its highlight. */
    val visible get() = if (time < 0.5) current else incoming ?: current

    fun step(target: T, seconds: Double, duration: Double) {
        if (incoming == null) {
            if (target == current) return
            incoming = target
        }
        time += (if (target == current) -seconds else seconds) / duration
        if (time <= 0.0 && target == current || time >= 1.0) {
            if (time >= 1.0) current = checkNotNull(incoming)
            time = 0.0
            incoming = null
        }
    }
}
