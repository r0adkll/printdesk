package app.printdesk.threemf

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** A part named within an object, e.g. "Stripe 1" of "Lid_Standard_Mesh". */
data class PartRef(val objectName: String, val partName: String)

/**
 * Turns slicer files into stored plate templates and plate templates into job files (D2, D45).
 * Every function returns a new archive; inputs are never changed.
 */
object JobFile {

  private val prettyJson = Json { prettyPrint = true; prettyPrintIndent = "    " }

  /**
   * The stored form of a job: geometry, arrangement and per-object overrides, with the settings
   * document and anything produced by slicing removed.
   */
  fun toTemplate(archive: ThreeMfArchive): ThreeMfArchive = archive.without { path ->
    path == ThreeMfArchive.PROJECT_SETTINGS ||
      path == ThreeMfArchive.SLICE_INFO ||
      path.endsWith(".gcode") ||
      path.endsWith(".gcode.md5") ||
      (path.startsWith("Metadata/process_settings_") && path.endsWith(".config")) ||
      (path.startsWith("Metadata/filament_settings_") && path.endsWith(".config"))
  }

  /**
   * Adds the settings document a slicer needs to open the file at all. Bambu Studio's command line
   * crashes without one even when every preset is supplied from outside, so the caller provides a
   * carrier for the target printer and overrides it with loaded presets.
   */
  fun withCarrier(template: ThreeMfArchive, carrierSettings: ByteArray): ThreeMfArchive =
    template.with(ThreeMfArchive.PROJECT_SETTINGS, carrierSettings)

  /** Sets the colour of each listed filament slot (1-based). Slots not listed keep their colour. */
  fun withColours(archive: ThreeMfArchive, colours: Map<Int, String>): ThreeMfArchive {
    val text = archive.text(ThreeMfArchive.PROJECT_SETTINGS)
      ?: throw IllegalArgumentException("the archive has no settings document; add a carrier first")
    val settings = Json.parseToJsonElement(text).jsonObject
    val current = (settings["filament_colour"] as? JsonArray)?.toMutableList()
      ?: throw IllegalArgumentException("the settings document has no filament_colour list")
    for ((slot, colour) in colours) {
      require(slot in 1..current.size) { "slot $slot is outside the file's ${current.size} filaments" }
      current[slot - 1] = JsonPrimitive(colour)
    }
    val updated = JsonObject(settings + ("filament_colour" to JsonArray(current)))
    return archive.with(
      ThreeMfArchive.PROJECT_SETTINGS,
      prettyJson.encodeToString(JsonObject.serializer(), updated).encodeToByteArray(),
    )
  }

  /**
   * Assigns parts to filament slots. Returns the new archive and the references that matched no
   * part, so a caller can refuse to slice a job whose mapping silently did nothing.
   */
  fun withPartSlots(archive: ThreeMfArchive, slots: Map<PartRef, Int>): Pair<ThreeMfArchive, Set<PartRef>> {
    val text = archive.text(ThreeMfArchive.MODEL_SETTINGS)
      ?: throw IllegalArgumentException("the archive has no model settings")
    val root = Xml.parse(text)
    val unmatched = slots.keys.toMutableSet()

    for (obj in root.elements("object")) {
      val objectName = obj.metadataValue("name") ?: continue
      for (part in obj.elements("part")) {
        val ref = PartRef(objectName, part.metadataValue("name") ?: continue)
        val slot = slots[ref] ?: continue
        val existing = part.elements("metadata").firstOrNull { it.attributes["key"] == "extruder" }
        if (existing != null) {
          existing.attributes["value"] = slot.toString()
        } else {
          part.children.add(
            0,
            XmlElement("metadata", linkedMapOf("key" to "extruder", "value" to slot.toString())),
          )
        }
        unmatched -= ref
      }
    }
    return archive.with(ThreeMfArchive.MODEL_SETTINGS, Xml.write(root).encodeToByteArray()) to unmatched
  }

  private fun XmlElement.metadataValue(key: String): String? =
    elements("metadata").firstOrNull { it.attributes["key"] == key }?.attributes?.get("value")
}
