package app.printdesk.status

import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.sqrt

/** A filament a job prints with. */
data class NeededFilament(
  /** Such as `PLA` or `PETG-CF`. */
  val materialType: String,
  /** `#RRGGBB`. */
  val colorHex: String,
  /** A filament preset's `filament_id`, when known. */
  val filamentId: String? = null,
)

/** How a [NeededFilament] compares with what a machine has loaded. */
sealed interface FilamentFit {
  /**
   * [tray] has the material in a close enough color. [isSameFilament] says that the filament ids
   * agree as well, which makes it surer; without that it is still a match.
   */
  data class Match(val tray: Tray, val isSameFilament: Boolean) : FilamentFit

  /** [trays] have the material, closest color first. Those that give no color, or an unreadable one, are last. */
  data class SameMaterialOtherColor(val trays: List<Tray>) : FilamentFit

  data object NotFound : FilamentFit

  /** The machine reported no trays, or none that fit while a loaded one does not say what it holds. */
  data object Unknown : FilamentFit
}

/**
 * Compares each of a job's filaments with everything [state] has loaded, in the AMS or on an
 * external spool, and answers in the order of [needed]. Positions play no part.
 *
 * Each filament is looked at by itself, so two that are alike can both match the same tray. That
 * is right for two slots printed in one color, but it is not a count of spools.
 */
fun compareFilaments(needed: List<NeededFilament>, state: PrinterState): List<FilamentFit> {
  val trays = state.amsUnits.flatMap { it.trays } + state.externalSpools
  return needed.map { fitOf(it, trays) }
}

private fun fitOf(needed: NeededFilament, trays: List<Tray>): FilamentFit {
  val loaded = trays.filterNot { it.isEmpty }
  val material = materialKey(needed.materialType)
  val candidates = loaded
    .filter { tray -> material != null && tray.materialType?.let(::materialKey) == material }
    .map { Candidate(it, colorDistance(needed.colorHex, it.colorHex), needed.filamentId != null && it.filamentId == needed.filamentId) }

  // Among colors close enough to pass for the right one, the same product comes before the nearest shade.
  val best = candidates.filter { it.distance <= CLOSE_COLOR }.minWithOrNull(compareBy({ !it.isSameFilament }, { it.distance }))
  return when {
    best != null -> FilamentFit.Match(best.tray, best.isSameFilament)
    candidates.isNotEmpty() -> FilamentFit.SameMaterialOtherColor(candidates.sortedBy { it.distance }.map { it.tray })
    trays.isEmpty() || loaded.any { it.materialType == null } -> FilamentFit.Unknown
    else -> FilamentFit.NotFound
  }
}

private class Candidate(val tray: Tray, val distance: Double, val isSameFilament: Boolean)

/**
 * How far apart two colors may be, as CIE76 distance in Lab, and still count as the same.
 *
 * About 2.3 is the least a person can see. The two hex values compared are both approximations of
 * one plastic, one from a catalog or picked by eye, the other from the spool's tag or typed on the
 * printer, and they commonly differ by several units. 10 allows for that. It keeps apart colors
 * sold as different ones, such as white and ivory or black and dark gray, but not every pair of
 * neighboring shades; the closest tray is the one given, and this only informs a person.
 */
internal const val CLOSE_COLOR = 10.0

private val WORD_BREAK = Regex("[^A-Z0-9+-]+")
private val FIBERS = setOf("CF", "GF")

/**
 * The plastic without the words for its finish or line: `PLA Matte` and `PLA+` are `PLA`. A
 * hyphenated type is a plastic of its own, and so is one filled with fiber however it is
 * written: `PLA-CF` and `PLA CF` are not `PLA`. Null when nothing is named.
 */
internal fun materialKey(type: String): String? {
  val words = type.uppercase().split(WORD_BREAK).filter { it.isNotEmpty() }
  val plastic = words.firstOrNull()?.trimEnd('+')?.ifEmpty { null } ?: return null
  val fiber = words.drop(1).firstOrNull { it in FIBERS } ?: return plastic
  return "$plastic-$fiber"
}

/** Infinite when either is missing or unreadable. */
internal fun colorDistance(a: String?, b: String?): Double {
  val first = a?.let(::rgbOf) ?: return Double.POSITIVE_INFINITY
  val second = b?.let(::rgbOf) ?: return Double.POSITIVE_INFINITY
  return sqrt(labOf(first).zip(labOf(second)) { x, y -> (x - y).pow(2) }.sum())
}

private val HEX = Regex("#?([0-9A-Fa-f]{6})([0-9A-Fa-f]{2})?")

private fun rgbOf(hex: String): Int? = HEX.matchEntire(hex.trim())?.groupValues?.get(1)?.toInt(16)

/** sRGB to CIE Lab with the D65 white point. */
private fun labOf(rgb: Int): List<Double> {
  val (r, g, b) = listOf(16, 8, 0).map { shift ->
    val channel = ((rgb shr shift) and 0xFF) / 255.0
    if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
  }
  val x = curve((0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047)
  val y = curve(0.2126 * r + 0.7152 * g + 0.0722 * b)
  val z = curve((0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883)
  return listOf(116 * y - 16, 500 * (x - y), 200 * (y - z))
}

private fun curve(t: Double) = if (t > 0.008856) cbrt(t) else 7.787 * t + 16.0 / 116
