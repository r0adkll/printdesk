package app.printdesk.status

import kotlinx.serialization.Serializable

/** A filament a sliced file prints with. */
data class PrintFilament(
  /** As the sliced file numbers it, from 1. */
  val number: Int,
  val needs: NeededFilament,
  /** How much of it the print takes, when the file says. */
  val grams: Double? = null,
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

  data class Refused(
    val reason: String,
    /** The same said of the tray alone, when it is about one a person chose. */
    val ofTray: String? = null,
  ) : TrayChoice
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
 * Where one chosen by hand and one that is not would share a spool, only the latter is refused.
 */
fun chooseTrays(needed: List<PrintFilament>, state: PrinterState, byHand: Map<Int, TrayPlace> = emptyMap()): List<TrayChoice> {
  val inUnits = state.traysInUnits
  val choices = needed.map { filament ->
    val place = byHand[filament.number]
    if (place == null) {
      val fromUnit = choose(filament, inUnits)
      if (fromUnit is TrayChoice.Chosen || needed.size > 1) fromUnit else choose(filament, state.externalSpools).takeIf { it is TrayChoice.Chosen } ?: fromUnit
    } else {
      chosenByHand(filament, place, state.usableTrays.firstOrNull { it.place == place }, isOnly = needed.size == 1)
    }
  }
  return choices.mapIndexed { at, choice ->
    val other = needed.indices.firstOrNull {
      it != at && choice is TrayChoice.Chosen && choices[it].place == choice.tray.place && !needed[it].isLike(needed[at]) &&
        (needed[at].number !in byHand || needed[it].number in byHand)
    }
    if (other == null) choice else TrayChoice.Refused("${needed[at].label} and ${needed[other].label.replaceFirstChar(Char::lowercase)} would both come from ${(choice as TrayChoice.Chosen).tray.place.label}.")
  }
}

/**
 * What a person is shown of each filament before sending: what [chooseTrays] found for it, and what
 * every tray would be as their own choice for it. [choices] is its answer, or empty when there was no
 * machine to ask. [nameOf] knows what a color is called.
 */
fun planFilaments(needed: List<PrintFilament>, choices: List<TrayChoice>, state: PrinterState?, nameOf: (String) -> String? = { null }): List<PlannedFilament> {
  val toLoad = if (state == null || choices.isEmpty()) emptySet() else withoutTray(needed, choices, state)
  return needed.mapIndexed { at, filament ->
    val choice = choices.getOrNull(at)
    PlannedFilament(
      filament.number, filament.needs.materialType, filament.needs.colorHex, choice?.place, choice?.place?.label,
      options = if (state == null || choices.isEmpty()) emptyList() else trayOptions(at, needed, choices, state),
      colorName = nameOf(filament.needs.colorHex), grams = filament.grams, problem = (choice as? TrayChoice.Refused)?.reason, needsLoading = filament.number in toLoad,
    )
  }
}

private fun trayOptions(at: Int, needed: List<PrintFilament>, choices: List<TrayChoice>, state: PrinterState): List<TrayOption> {
  val filament = needed[at]
  fun othersIn(place: TrayPlace, than: Int) = needed.indices.filter { it != than && choices[it].place == place && !needed[it].isLike(needed[than]) }
  return state.usableTrays.map { tray ->
    val choice = chosenByHand(filament, tray.place, tray, isOnly = needed.size == 1)
    val holders = if (choice is TrayChoice.Chosen) othersIn(tray.place, at) else emptyList()
    val mine = (choices[at] as? TrayChoice.Chosen)?.tray
    val swap = holders.singleOrNull()?.takeIf { other ->
      mine != null && chosenByHand(needed[other], mine.place, mine, isOnly = false) is TrayChoice.Chosen && othersIn(mine.place, other).all { it == at }
    }
    TrayOption(
      tray.place, tray.place.label, tray.holds, tray.colorHex, tray.isEmpty, canUse = choice is TrayChoice.Chosen && holders.isEmpty(), warning = (choice as? TrayChoice.Chosen)?.warning,
      reason = (choice as? TrayChoice.Refused)?.ofTray ?: holders.ifEmpty { null }?.let { all -> "${tray.place.label} is taken by filament ${all.joinToString(" and ") { "${needed[it].number}" }}.".replaceFirstChar(Char::uppercase) },
      swapWith = swap?.let { needed[it].number },
    )
  }
}

/**
 * The filaments for which no tray is left, however the others are moved about: something has to be
 * loaded for them. Those that have a tray are never among them. Filaments that are alike can share one.
 */
private fun withoutTray(needed: List<PrintFilament>, choices: List<TrayChoice>, state: PrinterState): Set<Int> {
  val kinds = mutableListOf<MutableList<Int>>()
  for (at in needed.indices.sortedBy { choices[it] !is TrayChoice.Chosen }) {
    (kinds.firstOrNull { needed[it.first()].isLike(needed[at]) } ?: mutableListOf<Int>().also { kinds += it }) += at
  }
  val usable = kinds.map { kind -> state.usableTrays.filter { chosenByHand(needed[kind.first()], it.place, it, isOnly = needed.size == 1) is TrayChoice.Chosen }.map { it.place } }
  val holder = mutableMapOf<TrayPlace, Int>()
  // Takes a free tray, or one whose holder can go elsewhere.
  fun place(kind: Int, tried: MutableSet<TrayPlace>): Boolean {
    val found = usable[kind].firstOrNull { tray -> tried.add(tray) && holder[tray]?.let { place(it, tried) } != false } ?: return false
    holder[found] = kind
    return true
  }
  return kinds.indices.filterNot { place(it, mutableSetOf()) }.flatMap { kinds[it] }.map { needed[it].number }.toSet()
}

/** What is loaded, unit by unit as it stands in the machine, and the external spools after that. */
fun loadedUnits(state: PrinterState, nameOf: (String) -> String? = { null }): List<LoadedUnit> {
  fun slots(trays: List<Tray>) = trays.map { LoadedSlot(it.place, it.place.label, it.holds, it.colorHex, it.colorHex?.let(nameOf), it.remainingPercent, it.isEmpty) }
  val units = state.amsUnits.filter { it.id.isKnownUnit }.map { LoadedUnit(it.id, if (it.id in FOUR_SPOOL_UNITS) "AMS ${it.id + 1}" else "AMS HT ${it.id - ONE_SPOOL_UNITS.first + 1}", slots(it.trays)) }
  return units + if (state.externalSpools.isEmpty()) emptyList() else listOf(LoadedUnit(null, "External spool", slots(state.externalSpools)))
}

private val TrayChoice.place get() = (this as? TrayChoice.Chosen)?.tray?.place

private val Tray.holds get() = if (isEmpty) null else subBrand?.ifBlank { null } ?: materialType?.ifBlank { null }

private val PrinterState.usableTrays get() = traysInUnits + externalSpools

private val Int.isKnownUnit get() = this in FOUR_SPOOL_UNITS || this in ONE_SPOOL_UNITS

private val PrinterState.traysInUnits get() = amsUnits.flatMap { it.trays }.filter { it.unit?.isKnownUnit == true }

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
  val spot = place.label.replaceFirstChar(Char::uppercase)
  return when {
    tray == null -> TrayChoice.Refused("${filament.label} is to come from ${place.label}, which the machine does not have.")
    tray.isEmpty -> TrayChoice.Refused("${filament.label} is to come from ${place.label}, which is empty.", "$spot is empty.")
    place.unit == null && !isOnly -> TrayChoice.Refused("${filament.label} is to come from the external spool, which only a print with one filament can use.", "$spot can only be used by a print with one filament.")
    type == null -> TrayChoice.Chosen(tray, "The machine does not know what is in ${place.label}.")
    materialKey(type) != materialKey(needs.materialType) -> TrayChoice.Refused("${filament.label} is to come from ${place.label}, which holds $type.", "$spot holds $type, not ${needs.materialType}.")
    colorDistance(needs.colorHex, tray.colorHex) > CLOSE_COLOR -> TrayChoice.Chosen(tray, "$spot is another color: ${tray.colorHex ?: "unknown"}.")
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
