package app.printdesk.status

import kotlin.math.roundToInt
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

enum class ReportKind {
  /** Looks like the whole state: what the printer is doing, how far along it is, and its spools. */
  FULL,

  /** Some fields of the state. */
  PARTIAL,

  /** Readable, but about something else, such as the answer to a command. */
  NOT_STATUS,

  /** Not JSON, or not an object. */
  UNREADABLE,
}

/**
 * Builds a printer's state from its report messages, taken one at a time.
 *
 * Some printers send everything once and then only what changed, so each message is merged into
 * what is already known. A message that cannot be read leaves the state as it was. Use one merger
 * per connection, from one coroutine at a time.
 */
class PrinterStateMerger {
  private var merged = JsonObject(emptyMap())

  /** Null until a first status report has been merged. */
  var state: PrinterState? = null
    private set

  /** As of the same reports as [state]. */
  var control = PrinterControl()
    private set

  /** The answer in the last message, when that is what it was. */
  var answer: CommandAnswer? = null
    private set

  fun accept(message: String, receivedAtEpochMillis: Long): ReportKind {
    answer = null
    val root = try {
      Json.parseToJsonElement(message) as? JsonObject
    } catch (_: SerializationException) {
      null
    } ?: return ReportKind.UNREADABLE
    val report = root["print"] as? JsonObject ?: return ReportKind.NOT_STATUS
    if (report.isCommandResult()) {
      answer = readAnswer(report)
      return ReportKind.NOT_STATUS
    }

    merged = mergeObject(merged, report)
    state = readState(merged, receivedAtEpochMillis)
    control = readControl(merged)
    return if (report.looksFull()) ReportKind.FULL else ReportKind.PARTIAL
  }
}

/** Answers to commands arrive under `print` too, with fields that describe the command, not the printer. */
private fun JsonObject.isCommandResult() = "result" in this && text("command") != "push_status"

private fun JsonObject.looksFull() =
  "gcode_state" in this && "mc_percent" in this && ("ams" in this || "vt_tray" in this || "vir_slot" in this)

// ---- Merging ----------------------------------------------------------------

private val TRAY_KEYS = setOf("tray", "vir_slot", "vt_tray")

private fun mergeObject(old: JsonObject, new: JsonObject): JsonObject {
  val out = LinkedHashMap<String, JsonElement>(old)
  for ((key, value) in new) out[key] = mergeValue(key, old[key], value)
  return JsonObject(out)
}

private fun mergeValue(key: String, old: JsonElement?, new: JsonElement): JsonElement = when (old) {
  is JsonObject -> when (new) {
    is JsonObject -> mergeItem(key, old, new)
    JsonNull -> new
    else -> old // not the shape this field has; keep what was understood
  }
  is JsonArray -> when (new) {
    is JsonArray -> mergeList(key, old, new)
    JsonNull -> new
    else -> old
  }
  else -> new
}

/** A tray that arrives with nothing but its id has been emptied, so its earlier values must go. */
private fun mergeItem(key: String, old: JsonObject, new: JsonObject): JsonObject =
  if (key in TRAY_KEYS && new.keys == setOf("id")) new else mergeObject(old, new)

/** Lists whose items have ids are matched by id, keeping items not mentioned. Any other list is replaced. */
private fun mergeList(key: String, old: JsonArray, new: JsonArray): JsonArray {
  val oldById = old.byId() ?: return new
  val newById = new.byId() ?: return new
  if (newById.isEmpty()) return new
  val out = LinkedHashMap(oldById)
  for ((id, item) in newById) out[id] = oldById[id]?.let { mergeItem(key, it, item) } ?: item
  return JsonArray(out.values.toList())
}

private fun JsonArray.byId(): Map<String, JsonObject>? =
  associate { item ->
    val found = item as? JsonObject ?: return null
    (found.text("id") ?: return null) to found
  }

// ---- Reading ----------------------------------------------------------------

private fun readState(print: JsonObject, at: Long): PrinterState {
  val activityName = print.text("gcode_state")
  val activity = activityName?.let(::activityOf)
  return PrinterState(
    activity = activity,
    activityName = activityName,
    progressPercent = print.int("mc_percent")?.takeIf { it in 0..100 },
    remainingMinutes = print.int("mc_remaining_time")?.takeIf { it >= 0 },
    layer = print.int("layer_num"),
    totalLayers = print.int("total_layer_num"),
    jobName = print.text("subtask_name")?.withEndingOnce(),
    nozzles = readNozzles(print),
    amsUnits = readAms(print.obj("ams")),
    externalSpools = readExternal(print),
    updatedAtEpochMillis = at,
    fileName = print.text("gcode_file")?.withEndingOnce(),
    nozzleTemperature = print.temperature("nozzle"),
    bedTemperature = print.temperature("bed"),
    error = print.number("print_error")?.toLong()?.let(::printerError)
      // That a print was cancelled is nothing wrong with the printer once that print is out of the way.
      ?.takeUnless { it.isCancelled && activity != PrinterActivity.FAILED },
  )
}

/** Some of what sends files to a printer adds the ending to a name that has it, and the printer then says `Part.gcode.3mf.3mf`. */
private fun String.withEndingOnce() = replace(REPEATED_ENDING, "$1")

private val REPEATED_ENDING = Regex("(\\.gcode\\.3mf|\\.3mf)(?:\\1|\\.3mf)+$", RegexOption.IGNORE_CASE)

private fun JsonObject.temperature(of: String): Temperature? =
  number("${of}_temper")?.let { Temperature(it.roundToInt(), number("${of}_target_temper")?.roundToInt()) }

private fun activityOf(name: String) = when (name.uppercase()) {
  "IDLE" -> PrinterActivity.IDLE
  "PREPARE" -> PrinterActivity.PREPARING
  "RUNNING" -> PrinterActivity.PRINTING
  "PAUSE" -> PrinterActivity.PAUSED
  "FINISH" -> PrinterActivity.FINISHED
  "FAILED" -> PrinterActivity.FAILED
  else -> PrinterActivity.OTHER
}

/** Newer firmware lists its nozzles; older firmware has one, described at the top level. */
private fun readNozzles(print: JsonObject): List<Nozzle> {
  val listed = print.obj("device")?.obj("nozzle")?.objects("info").orEmpty().mapNotNull { nozzle ->
    nozzle.int("id")?.let { Nozzle(it, nozzle.diameter("diameter"), nozzle.text("type")) }
  }
  if (listed.isNotEmpty()) return listed
  val diameter = print.diameter("nozzle_diameter")
  val type = print.text("nozzle_type")
  return if (diameter == null && type == null) emptyList() else listOf(Nozzle(0, diameter, type))
}

private fun readAms(ams: JsonObject?): List<AmsUnit> {
  if (ams == null) return emptyList()
  val filled = ams.text("tray_exist_bits")?.toLongOrNull(16)
  return ams.objects("ams").mapNotNull { unit ->
    val id = unit.int("id") ?: return@mapNotNull null
    AmsUnit(
      id = id,
      humidity = unit.int("humidity"),
      temperatureCelsius = unit.number("temp"),
      trays = unit.objects("tray").mapNotNull { tray ->
        tray.int("id")?.let { position -> readTray(tray, id, position, filled?.trayBit(id, position)) }
      },
    )
  }
}

/** One bit per tray, four trays to a unit. Units numbered beyond that scheme are not covered by it. */
private fun Long.trayBit(unit: Int, position: Int): Boolean? =
  if (unit in 0..3 && position in 0..3) (this shr (unit * 4 + position)) and 1L == 1L else null

private fun readExternal(print: JsonObject): List<Tray> {
  val spools = if (print["vir_slot"] is JsonArray) print.objects("vir_slot") else listOfNotNull(print.obj("vt_tray"))
  return spools.mapNotNull { spool ->
    spool.int("id")?.let { readTray(spool, unit = null, position = it, isFilled = null) }
  }
}

/** [isFilled] is what the printer's own sensor says, when it says anything. */
private fun readTray(tray: JsonObject, unit: Int?, position: Int, isFilled: Boolean?): Tray {
  val type = tray.text("tray_type")
  val isBare = tray.keys == setOf("id")
  if (isBare || !(isFilled ?: (type != null))) return Tray(unit, position, isEmpty = true)
  return Tray(
    unit = unit,
    position = position,
    isEmpty = false,
    materialType = type,
    colorHex = colorHex(tray.text("tray_color") ?: (tray["cols"] as? JsonArray)?.firstOrNull()?.asText()),
    filamentId = tray.text("tray_info_idx"),
    subBrand = tray.text("tray_sub_brands"),
    remainingPercent = tray.int("remain")?.takeIf { it in 0..100 },
  )
}

private val COLOR = Regex("[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?")

private fun colorHex(value: String?): String? =
  value?.takeIf(COLOR::matches)?.let { "#" + it.take(6).uppercase() }

// Numbers and strings are used interchangeably by the firmware, so both are read as either.

private fun JsonElement.asText(): String? = (this as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonObject.text(key: String): String? = this[key]?.asText()

private fun JsonObject.number(key: String): Double? = text(key)?.toDoubleOrNull()?.takeIf { it.isFinite() }

private fun JsonObject.diameter(key: String): Double? = number(key)?.takeIf { it > 0 }

private fun JsonObject.int(key: String): Int? = number(key)?.toInt()

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

private fun JsonObject.objects(key: String): List<JsonObject> =
  (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
