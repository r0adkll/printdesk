package app.printdesk.threemf

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

object ThreeMfReader {

  /** Per-part metadata that records where a mesh came from; never a print setting. */
  private val PART_BOOKKEEPING = setOf(
    "name", "extruder", "matrix", "source_file", "source_object_id", "source_volume_id",
    "source_offset_x", "source_offset_y", "source_offset_z", "mesh_shared",
  )
  private val OBJECT_BOOKKEEPING = setOf("name", "extruder")
  private val PLATE_BOOKKEEPING = setOf(
    "plater_id", "plater_name", "locked", "thumbnail_file", "thumbnail_no_light_file", "top_file",
    "pick_file", "pattern_bbox_file", "gcode_file", "filament_map_mode", "filament_maps",
    "filament_volume_maps",
  )

  fun read(archive: ThreeMfArchive): ThreeMfProject {
    val settings = archive.text(ThreeMfArchive.PROJECT_SETTINGS)
      ?.let { Json.parseToJsonElement(it).jsonObject }
      ?: JsonObject(emptyMap())
    val model = archive.text(ThreeMfArchive.MODEL_SETTINGS)?.let(Xml::parse)

    return ThreeMfProject(
      plates = model?.elements("plate").orEmpty().mapIndexed(::readPlate),
      objects = model?.elements("object").orEmpty().map(::readObject),
      filaments = readFilaments(settings),
      printerPreset = settings.string("printer_settings_id"),
      processPreset = settings.string("print_settings_id"),
      bedType = settings.string("curr_bed_type"),
      slicerVersion = settings.string("version"),
    )
  }

  private fun readPlate(position: Int, plate: XmlElement): Plate {
    val metadata = plate.metadata()
    return Plate(
      index = metadata["plater_id"]?.toIntOrNull() ?: (position + 1),
      name = metadata["plater_name"].orEmpty(),
      objectIds = plate.elements("model_instance").mapNotNull { it.metadata()["object_id"] },
      settings = metadata.filterKeys { it !in PLATE_BOOKKEEPING },
    )
  }

  private fun readObject(element: XmlElement): PrintObject {
    val metadata = element.metadata()
    return PrintObject(
      id = element.attributes["id"].orEmpty(),
      name = metadata["name"].orEmpty(),
      slot = metadata["extruder"]?.toIntOrNull(),
      overrides = metadata.filterKeys { it !in OBJECT_BOOKKEEPING },
      parts = element.elements("part").map { part ->
        val partMetadata = part.metadata()
        Part(
          id = part.attributes["id"].orEmpty(),
          name = partMetadata["name"].orEmpty(),
          subtype = part.attributes["subtype"].orEmpty(),
          slot = partMetadata["extruder"]?.toIntOrNull(),
          overrides = partMetadata.filterKeys { it !in PART_BOOKKEEPING },
        )
      },
    )
  }

  private fun readFilaments(settings: JsonObject): List<Filament> {
    val presets = settings.strings("filament_settings_id")
    val colours = settings.strings("filament_colour")
    val types = settings.strings("filament_type")
    return presets.mapIndexed { index, preset ->
      Filament(slot = index + 1, preset = preset, colour = colours.getOrNull(index), type = types.getOrNull(index))
    }
  }

  /** `<metadata key="k" value="v"/>` children as a map, in file order. */
  private fun XmlElement.metadata(): Map<String, String> = buildMap {
    for (child in elements("metadata")) {
      val key = child.attributes["key"] ?: continue
      put(key, child.attributes["value"].orEmpty())
    }
  }

  private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

  private fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray).orEmpty().map { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }

  private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
}
