package app.printdesk.threemf

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Builds the settings document a job file carries (D45, D46) from the flattened presets the job
 * will be sliced with, so no settings ever come from an imported file. Bambu Studio 2.9.2 fills
 * every key these presets do not define with its defaults; slicing a file with a generated
 * document produced the same toolpaths as slicing the file as Bambu Studio saved it (D50).
 */
object Carrier {

  /** Keys that identify a preset rather than configure anything. */
  private val IDENTITY = setOf("type", "name", "from", "inherits", "version", "setting_id", "instantiation", "filament_id")

  /**
   * [filaments] and [colours] are in filament order: the first is filament 1 in the job file.
   * Purge volumes and plate layout are not set here; see [JobFile.withPurge] and [JobFile.withCarrier].
   */
  fun generate(machine: JsonObject, process: JsonObject, filaments: List<JsonObject>, colours: List<String>): JsonObject {
    require(filaments.isNotEmpty()) { "a job prints with at least one filament" }
    require(filaments.size == colours.size) { "${filaments.size} filaments but ${colours.size} colours" }

    val out = LinkedHashMap<String, JsonElement>()
    for (preset in listOf(machine, process)) {
      for ((key, value) in preset) if (key !in IDENTITY) out[key] = value
    }

    // A filament setting is a list with one entry per nozzle variant; the document holds every
    // filament's entries end to end, and filament_self_index says which filament each belongs to.
    val keys = filaments.flatMap { it.keys }.toSet() - IDENTITY
    for (key in keys) {
      val values = filaments.map { it[key] }
      if (values.all { it is JsonArray }) {
        out[key] = JsonArray(values.flatMap { it as JsonArray })
      } else {
        values.firstOrNull { it != null }?.let { out[key] = it }
      }
    }
    out["filament_self_index"] = JsonArray(
      filaments.flatMapIndexed { index, filament ->
        val variants = (filament["filament_extruder_variant"] as? JsonArray)?.size ?: 1
        List(variants) { JsonPrimitive((index + 1).toString()) }
      },
    )

    out["filament_ids"] = JsonArray(filaments.map { it["filament_id"] ?: JsonPrimitive("") })
    out["filament_settings_id"] = JsonArray(filaments.map { it["name"] ?: JsonPrimitive("") })
    out["filament_colour"] = JsonArray(colours.map(::JsonPrimitive))
    machine["name"]?.let { out["printer_settings_id"] = it }
    process["name"]?.let { out["print_settings_id"] = it }
    out["from"] = JsonPrimitive("project")
    out["name"] = JsonPrimitive("project_settings")
    (machine["version"] ?: process["version"])?.let { out["version"] = it }
    return JsonObject(out)
  }
}
