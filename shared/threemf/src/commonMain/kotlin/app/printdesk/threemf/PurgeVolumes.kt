package app.printdesk.threemf

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How much filament to purge when changing from one colour to another, in mm3.
 *
 * Ported from Bambu Studio's `FlushVolCalculator::calc_flush_vol_rgb` and `calc_flush_vol`
 * (src/libslic3r/FlushVolCalc.cpp, AGPL-3.0, copyright Bambu Lab), the calculation behind its
 * "auto-calc" button. Arithmetic is kept in single precision and truncated the way the original
 * does, so the numbers match what the slicer writes. Not ported: the slicer's tables of measured
 * volumes for particular filament pairs, which can raise a value above the one calculated here.
 */
object PurgeVolumes {
  /** The slicer's ceiling for a calculated value. */
  const val MAX_MM3 = 900

  /** Used when a printer's preset does not say how much its nozzle holds. */
  const val DEFAULT_NOZZLE_MM3 = 107

  /**
   * The matrix for filaments of these colours ("#RRGGBB" or "#RRGGBBAA"), row = from, column = to,
   * before any multiplier. [nozzleVolume] is the printer's `nozzle_volume`: what must be pushed out
   * before any new colour arrives at all.
   */
  fun matrix(colours: List<String>, nozzleVolume: Int): List<List<Int>> =
    colours.map { from -> colours.map { to -> if (from === to) 0 else between(from, to, nozzleVolume) } }

  fun between(from: String, to: String, nozzleVolume: Int): Int {
    val source = rgb(from)
    val target = rgb(to)
    return min((mixing(source, target).toInt() + nozzleVolume.toFloat()).toInt(), MAX_MM3)
  }

  /** Red, green, blue as 0..1. A fully transparent colour counts as white, as in the slicer. */
  private fun rgb(colour: String): FloatArray {
    val hex = colour.removePrefix("#")
    require(hex.length == 6 || hex.length == 8) { "'$colour' is not a colour like #1B1B1D" }
    val value = hex.toLongOrNull(16) ?: throw IllegalArgumentException("'$colour' is not a colour like #1B1B1D")
    if (hex.length == 8 && value and 0xFF == 0L) return floatArrayOf(1f, 1f, 1f)
    val rgb = if (hex.length == 8) value shr 8 else value
    return floatArrayOf((rgb shr 16 and 0xFF) / 255f, (rgb shr 8 and 0xFF) / 255f, (rgb and 0xFF) / 255f)
  }

  /** The part that depends on the two colours: more when going lighter, or to a distant hue. */
  private fun mixing(from: FloatArray, to: FloatArray): Float {
    val fromHsv = hsv(from)
    val toHsv = hsv(to)
    var hueDistance = hueSaturationDistance(fromHsv, toHsv)

    val fromLuminance = luminance(from)
    val toLuminance = luminance(to)
    val luminancePart = if (toLuminance >= fromLuminance) {
      (toLuminance - fromLuminance).pow(0.7f) * 560f
    } else {
      hueDistance = min((0.67 * toHsv[2] + 0.33 * fromHsv[2]).toFloat(), hueDistance)
      (fromLuminance - toLuminance) * 80f
    }
    val huePart = 230f * hueDistance

    // The two parts as sides of a triangle with 120 degrees between them; the volume is the third side.
    val third = sqrt(huePart * huePart + luminancePart * luminancePart - 2 * huePart * luminancePart * cos(radians(120f)))
    return max(third, 60f)
  }

  private fun luminance(c: FloatArray): Float = (c[0] * 0.3 + c[1] * 0.59 + c[2] * 0.11).toFloat()

  private fun radians(degrees: Float): Float = (degrees / 180f * PI).toFloat()

  private fun hueSaturationDistance(a: FloatArray, b: FloatArray): Float {
    val ha = radians(a[0])
    val hb = radians(b[0])
    val dx = cos(ha) * a[1] * a[2] - cos(hb) * b[1] * b[2]
    val dy = sin(ha) * a[1] * a[2] - sin(hb) * b[1] * b[2]
    return min(1.2f, sqrt(dx * dx + dy * dy))
  }

  /** Hue in degrees, saturation and value as 0..1. */
  private fun hsv(c: FloatArray): FloatArray {
    val high = max(c[0], max(c[1], c[2]))
    val low = min(c[0], min(c[1], c[2]))
    val delta = high - low
    if (delta <= 0f || high <= 0f) return floatArrayOf(0f, 0f, high)
    var hue = when (high) {
      c[0] -> (c[1] - c[2]) / delta
      c[1] -> 2f + (c[2] - c[0]) / delta
      else -> 4f + (c[0] - c[1]) / delta
    } * 60f
    if (hue < 0f) hue += 360f
    return floatArrayOf(hue, delta / high, high)
  }
}
