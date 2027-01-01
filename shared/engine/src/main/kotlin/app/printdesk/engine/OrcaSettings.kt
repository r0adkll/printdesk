package app.printdesk.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * OrcaSlicer's names for settings Bambu Studio has since renamed (D114). OrcaSlicer's own presets use
 * them already; settings that came from Bambu Studio, as a filament or process moved over by hand can,
 * may not. It ignores a name it does not know and goes by its default, which for the clearance around
 * the nozzle makes it place parts anew that were laid out right.
 */
object OrcaSettings {
  fun translated(settings: JsonObject): JsonObject {
    val out = LinkedHashMap<String, JsonElement>(settings)
    out.remove(BAMBU_CLEARANCE)?.let { out.putIfAbsent(CLEARANCE, it) }
    out.remove(BAMBU_RETRACTION)?.let { mode ->
      out.putIfAbsent(RETRACTION, JsonPrimitive(if (mode.first() == "Disabled") "0" else "1"))
    }
    return JsonObject(out)
  }

  private fun JsonElement.first(): String? = ((this as? JsonArray)?.firstOrNull() ?: this).let { (it as? JsonPrimitive)?.contentOrNull }

  private const val CLEARANCE = "extruder_clearance_radius"
  private const val BAMBU_CLEARANCE = "extruder_clearance_max_radius"
  private const val RETRACTION = "reduce_infill_retraction"
  private const val BAMBU_RETRACTION = "reduce_infill_retraction_mode"
}
