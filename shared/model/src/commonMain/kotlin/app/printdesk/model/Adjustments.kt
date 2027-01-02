package app.printdesk.model

import kotlin.jvm.JvmInline
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * What an adjustment is set to. Plain text when sent and stored, so that one with a number or a
 * choice can come later and an older app still reads the job that has it.
 */
@JvmInline
@Serializable
value class AdjustmentValue(val text: String) {
  companion object {
    val ON = AdjustmentValue("ON")
    val OFF = AdjustmentValue("OFF")
  }
}

/** One setting of a slicer's preset, and the value it is looked at for. */
@Serializable
data class SettingIs(val key: String, val value: String)

/**
 * Something Printdesk sets on top of the presets when a plate is sliced (D112). It is all data, so
 * an app can show and weigh one it was not built with.
 */
@Serializable
data class Adjustment(
  /** Kept by jobs, so it never changes. */
  val id: String,
  val label: String,
  /** What it does and what it costs, for the person deciding. */
  val explanation: String,
  /** What it is set to where a job does not say. */
  val default: AdjustmentValue,
  /** It does something only for a plate whose process settings have this. */
  val needs: SettingIs,
  /** Which plates those are, to be read after "for". */
  val appliesTo: String,
  /** Why it does nothing for the others. */
  val notApplicable: String,
  /** What it sets in the printer's settings when on. */
  val machineSettings: JsonObject,
  /** The slicers it is for. With another one it is still applied where the printer's preset does not have what it sets. */
  val engines: List<SlicerId> = listOf(SlicerId.BAMBU),
  /** Why it does nothing with another slicer whose printer preset has what it sets. */
  val notNeeded: String = "",
)

/** Why this does nothing for a plate sliced by [engine] with these [process] and [machine] settings, every inherited one filled in. Null when it does something. */
fun Adjustment.idle(engine: SlicerId, process: JsonObject, machine: JsonObject): String? = when {
  process[needs.key].text() != needs.value -> notApplicable
  engine !in engines && machineSettings.all { (key, value) -> machine[key].text() == value.text() } -> notNeeded
  else -> null
}

/** A setting's own value, or that of its first nozzle where there is one for each. */
private fun JsonElement?.text(): String? = when (this) {
  is JsonPrimitive -> contentOrNull
  is JsonArray -> firstOrNull().text()
  else -> null
}

enum class AdjustmentOutcome { APPLIED, OFF, NOT_APPLICABLE }

/** What became of one adjustment in a job package. */
@Serializable
data class PackageAdjustment(
  val id: String,
  val outcome: AdjustmentOutcome,
  /** To be laid over the machine preset before the slicer gets it. Empty unless applied. */
  val machineSettings: JsonObject = JsonObject(emptyMap()),
  /** Why it does nothing here, when it is not applicable. */
  val reason: String? = null,
)

/** Every adjustment there is. This is the only list: the server sends it to the apps. */
object Adjustments {
  val all: List<Adjustment> = listOf(
    Adjustment(
      id = "route-layer-starts",
      label = "Route layer starts around walls",
      explanation = "Bambu Studio forgets where the nozzle is at every layer change, so the first move of each layer flies straight over open space and can leave strings, even with Avoid crossing walls on. " +
        "This moves its timelapse command into the layer, and the first move then goes around. " +
        "If you record timelapses, the picture is taken partway along a wall and may leave a small mark on each layer.",
      default = AdjustmentValue.ON,
      needs = SettingIs("reduce_crossing_wall", "1"),
      appliesTo = "plates whose recipe avoids crossing walls",
      notApplicable = "Avoid crossing walls is off in this recipe",
      machineSettings = JsonObject(mapOf("farthest_point_timelapse" to JsonPrimitive("1"))),
      engines = listOf(SlicerId.BAMBU),
      notNeeded = "Not needed: Orca's printer presets already do this",
    ),
  )

  /** What becomes of each for a plate sliced by [engine] with these [process] and [machine] settings, as [chosen] by its id or else by default. */
  fun settle(
    process: JsonObject,
    machine: JsonObject,
    engine: SlicerId,
    chosen: Map<String, AdjustmentValue> = emptyMap(),
    from: List<Adjustment> = all,
  ): List<PackageAdjustment> = from.map { each ->
    val idle = each.idle(engine, process, machine)
    when {
      idle != null -> PackageAdjustment(each.id, AdjustmentOutcome.NOT_APPLICABLE, reason = idle)
      (chosen[each.id] ?: each.default) == AdjustmentValue.ON -> PackageAdjustment(each.id, AdjustmentOutcome.APPLIED, each.machineSettings)
      else -> PackageAdjustment(each.id, AdjustmentOutcome.OFF)
    }
  }

  /** Why [chosen] cannot be kept with a job, or null when it can. */
  fun problem(chosen: Map<String, AdjustmentValue>): String? = chosen.firstNotNullOfOrNull { (id, value) ->
    when {
      all.none { it.id == id } -> "there is no adjustment '$id'"
      value != AdjustmentValue.ON && value != AdjustmentValue.OFF -> "adjustment '$id' can be ON or OFF, not '${value.text}'"
      else -> null
    }
  }
}

/**
 * What became of [adjustment] in a job, to be read after its label: one line when it is the same for
 * every plate, and otherwise one for each way it went, saying for which. A plate that has been sliced
 * says what was done. For another only what the job has it set to is known, as presets may yet change.
 */
fun PrintJob.became(adjustment: Adjustment): List<String> {
  val own = adjustments[adjustment.id]
  val isOn = (own ?: adjustment.default) == AdjustmentValue.ON
  fun JobPrint.done() = slice?.adjustments?.firstOrNull { it.id == adjustment.id }
  fun JobPrint.fate(): String {
    // A copy that is still to be sliced goes the way of those that have been.
    val done = done() ?: prints.firstOrNull { it.plateId == plateId && it.printerId == printerId && it.done() != null }?.done()
    return when {
      done?.outcome == AdjustmentOutcome.APPLIED -> "Applied"
      done?.outcome == AdjustmentOutcome.OFF -> "Off"
      done != null -> done.reason ?: "Not applicable"
      !isOn -> "Off" + if (own == null) " by default" else ""
      else -> "On" + (if (own == null) " by default" else "") + ", for ${adjustment.appliesTo}" +
        if (engine in adjustment.engines) "" else ", unless the printer's preset already has it"
    }
  }
  val fates = prints.groupBy { it.fate() }
  if (fates.size < 2) return fates.keys.toList()
  // A plate that went both ways did so on different printers, as a rule, or was sliced again in part.
  val split = prints.groupBy { it.plateName }.filterValues { copies -> copies.distinctBy { it.fate() }.size > 1 }.keys
  return fates.map { (fate, of) -> of.map { if (it.plateName in split) "${it.plateName} on ${it.printerName}" else it.plateName }.distinct().joinToString(", ") + ": " + fate }
}

/** What the applied ones set in the printer's settings, all together. */
val List<PackageAdjustment>.machineSettings: JsonObject get() = JsonObject(flatMap { it.machineSettings.entries }.associate { it.key to it.value })
