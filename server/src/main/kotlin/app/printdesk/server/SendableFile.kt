package app.printdesk.server

import app.printdesk.status.NeededFilament
import app.printdesk.status.PrintFilament
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.Xml
import app.printdesk.threemf.XmlElement
import java.io.File
import java.util.zip.ZipFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * What has to be known of a sliced file to have a printer print it (D116). Read from the file itself,
 * as that is what the printer goes by, and not from what the print was meant to be.
 */
class SendableFile(
  /** Where its one plate's G-code is. */
  val gcode: String,
  /** The printer it is sliced for, such as `Bambu Lab P1S`. */
  val printerModel: String,
  /** In millimeters. */
  val nozzle: Double?,
  /** Those it prints with. */
  val used: List<PrintFilament>,
  /** How many it lists, used or not. */
  val filamentCount: Int,
) {
  companion object {
    private val GCODE = Regex("Metadata/plate_([0-9]+)\\.gcode")
    private const val MOST_TEXT = 16L shl 20

    /** Null when [file] is not a sliced file of one plate that says all of this. */
    fun read(file: File): SendableFile? = try {
      ZipFile(file).use(::read)
    } catch (_: Exception) {
      null
    }

    private fun read(zip: ZipFile): SendableFile? {
      val gcode = zip.entries().asSequence().filter { it.size > 0 }.mapNotNull { GCODE.matchEntire(it.name) }.singleOrNull() ?: return null
      val settings = Json.parseToJsonElement(zip.text(ThreeMfArchive.PROJECT_SETTINGS) ?: return null) as? JsonObject ?: return null
      val plate = Xml.parse(zip.text(ThreeMfArchive.SLICE_INFO) ?: return null).elements("plate").firstOrNull { it.metadata("index") == gcode.groupValues[1] } ?: return null
      val used = plate.elements("filament").map { filament ->
        val number = filament.attributes["id"]?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val needs = NeededFilament(filament.attributes["type"] ?: return null, filament.attributes["color"] ?: return null, filament.attributes["tray_info_idx"]?.ifBlank { null })
        PrintFilament(number, needs, filament.attributes["used_g"]?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 })
      }
      if (used.isEmpty() || used.distinctBy { it.number }.size != used.size) return null
      val listed = (settings["filament_colour"] as? JsonArray)?.size ?: 0
      return SendableFile(
        gcode.value,
        settings.first("printer_model") ?: return null,
        settings.first("nozzle_diameter")?.toDoubleOrNull(),
        used.sortedBy { it.number },
        maxOf(listed, used.maxOf { it.number }),
      )
    }

    private fun ZipFile.text(path: String): String? = getEntry(path)?.takeIf { it.size <= MOST_TEXT }?.let { entry -> getInputStream(entry).use { it.readBytes().decodeToString() } }

    private fun JsonObject.first(key: String): String? = this[key].let { if (it is JsonArray) it.firstOrNull() else it }.let { it as? JsonPrimitive }?.contentOrNull?.trim()?.ifEmpty { null }

    private fun XmlElement.metadata(key: String): String? = elements("metadata").firstOrNull { it.attributes["key"] == key }?.attributes?.get("value")
  }
}
