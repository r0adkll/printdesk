package app.printdesk.status

import kotlinx.serialization.Serializable

/** A filament a sliced file prints with. */
data class PrintFilament(
  /** As the sliced file numbers it, from 1. */
  val number: Int,
  val needs: NeededFilament,
)

/** Where a spool is: [unit] and [position] as in [Tray]. */
@Serializable
data class TrayPlace(val unit: Int?, val position: Int)

val Tray.place get() = TrayPlace(unit, position)

/** What a person calls the place: `A1` to `D4`, `HT-A` for a unit that holds one spool, or the external spool. */
val TrayPlace.label: String
  get() = when (unit) {
    null -> "the external spool"
    in FOUR_SPOOL_UNITS -> "${'A' + unit}${position + 1}"
    in ONE_SPOOL_UNITS -> "HT-${'A' + (unit - ONE_SPOOL_UNITS.first)}"
    else -> "AMS $unit slot ${position + 1}"
  }

/** Which tray a filament is taken from, or why none can be. */
sealed interface TrayChoice {
  data class Chosen(
    val tray: Tray,
    /** Something a person may want to know, though it is not held against the choice. */
    val warning: String? = null,
  ) : TrayChoice

  data class Refused(val reason: String) : TrayChoice
}

/**
 * Chooses a tray for each filament of a print that nobody will look at before it starts (D116), so it
 * is stricter than [compareFilaments], which only informs. Answers in the order of [needed].
 *
 * A filament gets a tray with the same plastic in a color that passes for the same. One with the same
 * filament id goes before others. When several are as good and not alike, or two different filaments
 * would come from one spool, nothing is chosen. The external spool is only for a print with one filament.
 *
 * [byHand] is a person's choice by filament number. It can be another color, or a spool the printer
 * does not know, but not a plastic that is known to be another: the file is sliced for its temperatures.
 */
fun chooseTrays(needed: List<PrintFilament>, state: PrinterState, byHand: Map<Int, TrayPlace> = emptyMap()): List<TrayChoice> {
  val inUnits = state.traysInUnits
  val choices = needed.map { filament ->
    val place = byHand[filament.number]
    if (place == null) {
      val fromUnit = choose(filament, inUnits)
      if (fromUnit is TrayChoice.Chosen || needed.size > 1) fromUnit else choose(filament, state.externalSpools).takeIf { it is TrayChoice.Chosen } ?: fromUnit
    } else {
      chosenByHand(filament, place, (inUnits + state.externalSpools).firstOrNull { it.place == place }, isOnly = needed.size == 1)
    }
  }
  return choices.mapIndexed { at, choice ->
    val other = needed.indices.firstOrNull { it != at && choice is TrayChoice.Chosen && (choices[it] as? TrayChoice.Chosen)?.tray?.place == choice.tray.place && !needed[it].isLike(needed[at]) }
    if (other == null) choice else TrayChoice.Refused("${needed[at].label} and ${needed[other].label.replaceFirstChar(Char::lowercase)} would both come from ${(choice as TrayChoice.Chosen).tray.place.label}.")
  }
}

/** What each tray would be as a person's choice for [filament], which is one of [count] in the print. */
fun trayOptions(filament: PrintFilament, count: Int, state: PrinterState): List<TrayOption> = (state.traysInUnits + state.externalSpools).map { tray ->
  val choice = chosenByHand(filament, tray.place, tray, isOnly = count == 1)
  TrayOption(
    tray.place, tray.place.label, if (tray.isEmpty) null else tray.subBrand?.ifBlank { null } ?: tray.materialType?.ifBlank { null }, tray.colorHex, tray.isEmpty,
    canUse = choice is TrayChoice.Chosen, warning = (choice as? TrayChoice.Chosen)?.warning,
  )
}

private val PrinterState.traysInUnits get() = amsUnits.flatMap { it.trays }.filter { it.unit in FOUR_SPOOL_UNITS || it.unit in ONE_SPOOL_UNITS }

private fun choose(filament: PrintFilament, trays: List<Tray>): TrayChoice {
  val needs = filament.needs
  val plastic = materialKey(needs.materialType) ?: return TrayChoice.Refused("${filament.label} has no material in the sliced file.")
  val loaded = trays.filterNot { it.isEmpty }
  val samePlastic = loaded.filter { tray -> tray.materialType?.let(::materialKey) == plastic }
  val close = samePlastic.filter { colorDistance(needs.colorHex, it.colorHex) <= CLOSE_COLOR }
  val best = close.filter { needs.filamentId != null && it.filamentId == needs.filamentId }.ifEmpty { close }
  if (best.isEmpty()) {
    val why = when {
      samePlastic.isNotEmpty() -> "in another color: " + samePlastic.joinToString { "${it.colorHex ?: "no color"} in ${it.place.label}" }
      loaded.any { it.materialType == null } -> "nowhere known: ${loaded.filter { it.materialType == null }.joinToString { it.place.label }} does not say what it holds"
      else -> "not loaded"
    }
    return TrayChoice.Refused("${filament.label} is $why.")
  }
  // Spools that are alike are for the printer to go through one after the other, so the first will do.
  val kinds = best.groupBy { it.filamentId to it.colorHex }
  val nearest = kinds.values.filter { colorDistance(needs.colorHex, it.first().colorHex) <= SAME_COLOR }
  val only = kinds.values.singleOrNull() ?: nearest.singleOrNull()
    ?: return TrayChoice.Refused("${filament.label} could be ${best.joinToString(" or ") { it.place.label }}. Say which.")
  return TrayChoice.Chosen(only.first())
}

private fun chosenByHand(filament: PrintFilament, place: TrayPlace, tray: Tray?, isOnly: Boolean): TrayChoice {
  val needs = filament.needs
  val type = tray?.materialType
  return when {
    tray == null -> TrayChoice.Refused("${filament.label} is to come from ${place.label}, which the machine does not have.")
    tray.isEmpty -> TrayChoice.Refused("${filament.label} is to come from ${place.label}, which is empty.")
    place.unit == null && !isOnly -> TrayChoice.Refused("${filament.label} is to come from the external spool, which only a print with one filament can use.")
    type == null -> TrayChoice.Chosen(tray, "The machine does not know what is in ${place.label}.")
    materialKey(type) != materialKey(needs.materialType) -> TrayChoice.Refused("${filament.label} is to come from ${place.label}, which holds $type.")
    colorDistance(needs.colorHex, tray.colorHex) > CLOSE_COLOR -> TrayChoice.Chosen(tray, "${place.label} is another color: ${tray.colorHex ?: "unknown"}.".replaceFirstChar(Char::uppercase))
    else -> TrayChoice.Chosen(tray)
  }
}

/** Such as `Filament 2 (PLA #101010)`. */
val PrintFilament.label get() = "Filament $number (${needs.materialType} ${needs.colorHex})"

private fun PrintFilament.isLike(other: PrintFilament) =
  materialKey(needs.materialType) == materialKey(other.needs.materialType) && colorDistance(needs.colorHex, other.needs.colorHex) <= SAME_COLOR

/** The least difference a person can see, about. */
private const val SAME_COLOR = 2.3

private val FOUR_SPOOL_UNITS = 0..3
private val ONE_SPOOL_UNITS = 128..135

/** How the printer is told of a tray in its plain list of them: one number for each. Null for an external spool, which it has no number for. */
val TrayPlace.wireNumber: Int?
  get() = when (unit) {
    null -> null
    in FOUR_SPOOL_UNITS -> unit * 4 + position
    else -> unit
  }
