package app.printdesk.threemf

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * A part addressed by the ids the file gives its object and the part itself. Names are not used:
 * the same lid often sits on several plates under one name, and each copy has its own slots.
 */
data class PartRef(val objectId: String, val partId: String)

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
   * carrier for the target printer and overrides it with loaded presets. Presets replace
   * everything a machine, process or filament preset defines; the carrier still decides the
   * number of filament slots, their colours, purge volumes and the [layout] keys (D46).
   */
  fun withCarrier(
    template: ThreeMfArchive,
    carrierSettings: ByteArray,
    layout: JsonObject = JsonObject(emptyMap()),
  ): ThreeMfArchive {
    if (layout.isEmpty()) return template.with(ThreeMfArchive.PROJECT_SETTINGS, carrierSettings)
    val carrier = Json.parseToJsonElement(carrierSettings.decodeToString()).jsonObject
    val merged = JsonObject(carrier + layout.filterKeys { it in LAYOUT_KEYS })
    return template.with(
      ThreeMfArchive.PROJECT_SETTINGS,
      prettyJson.encodeToString(JsonObject.serializer(), merged).encodeToByteArray(),
    )
  }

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
   * Assigns parts to filament slots. An object gets the slot of its first part too: of an object with
   * one part, Bambu Studio and OrcaSlicer go by the object's and drop the part's (D123). Returns the new archive and the references that matched no
   * part, so a caller can refuse to slice a job whose mapping silently did nothing.
   */
  fun withPartSlots(archive: ThreeMfArchive, slots: Map<PartRef, Int>): Pair<ThreeMfArchive, Set<PartRef>> {
    val text = archive.text(ThreeMfArchive.MODEL_SETTINGS)
      ?: throw IllegalArgumentException("the archive has no model settings")
    val root = Xml.parse(text)
    val unmatched = slots.keys.toMutableSet()

    for (obj in root.elements("object")) {
      val objectId = obj.attributes["id"] ?: continue
      for ((at, part) in obj.elements("part").withIndex()) {
        val ref = PartRef(objectId, part.attributes["id"] ?: continue)
        val slot = slots[ref] ?: continue
        setSlot(part, slot)
        if (at == 0) setSlot(obj, slot)
        unmatched -= ref
      }
    }
    return archive.with(ThreeMfArchive.MODEL_SETTINGS, Xml.write(root).encodeToByteArray()) to unmatched
  }

  /** Of an object or a part. */
  private fun setSlot(holder: XmlElement, slot: Int) {
    val existing = holder.elements("metadata").firstOrNull { it.attributes["key"] == "extruder" }
    if (existing != null) {
      existing.attributes["value"] = slot.toString()
    } else {
      holder.children.add(0, XmlElement("metadata", linkedMapOf("key" to "extruder", "value" to slot.toString())))
    }
  }

  /**
   * Settings that belong to the plate's layout but live in the settings document, so they are lost
   * when a template is made. Read them before stripping and pass them back to [withCarrier].
   */
  fun layoutSettings(archive: ThreeMfArchive): JsonObject {
    val text = archive.text(ThreeMfArchive.PROJECT_SETTINGS) ?: return JsonObject(emptyMap())
    val settings = Json.parseToJsonElement(text).jsonObject
    return JsonObject(settings.filterKeys { it in LAYOUT_KEYS })
  }

  /**
   * Sets the purge volumes between filament slots. [matrix] is square, row = from slot, column =
   * to slot, in mm3 before [multiplier] is applied. A slicer takes these from the settings
   * document and from nowhere else, so a job must always set them (D46).
   */
  fun withPurge(archive: ThreeMfArchive, matrix: List<List<Int>>, multiplier: Double): ThreeMfArchive {
    require(matrix.all { it.size == matrix.size }) { "the purge matrix must be square" }
    val text = archive.text(ThreeMfArchive.PROJECT_SETTINGS)
      ?: throw IllegalArgumentException("the archive has no settings document; add a carrier first")
    val settings = Json.parseToJsonElement(text).jsonObject
    val slots = (settings["filament_colour"] as? JsonArray)?.size
    require(slots == null || slots == matrix.size) { "the file has $slots filaments but the matrix is for ${matrix.size}" }
    val updated = JsonObject(
      settings +
        ("flush_volumes_matrix" to JsonArray(matrix.flatten().map { JsonPrimitive(it.toString()) })) +
        ("flush_multiplier" to JsonArray(listOf(JsonPrimitive(multiplier.toString())))),
    )
    return archive.with(
      ThreeMfArchive.PROJECT_SETTINGS,
      prettyJson.encodeToString(JsonObject.serializer(), updated).encodeToByteArray(),
    )
  }

  /**
   * Points every object and part at filament [slot]. A job file holds fewer filaments than the
   * file it was imported from, and plates the job does not print still sit in the template, so
   * nothing may be left referring to a filament that is no longer there. Follow with
   * [withPartSlots] for the parts the job does print.
   */
  fun withEverySlot(archive: ThreeMfArchive, slot: Int = 1): ThreeMfArchive {
    val text = archive.text(ThreeMfArchive.MODEL_SETTINGS)
      ?: throw IllegalArgumentException("the archive has no model settings")
    val root = Xml.parse(text)
    for (obj in root.elements("object")) {
      for (holder in listOf(obj) + obj.elements("part")) {
        holder.elements("metadata").filter { it.attributes["key"] == "extruder" }.forEach { it.attributes["value"] = slot.toString() }
      }
    }
    return archive.with(ThreeMfArchive.MODEL_SETTINGS, Xml.write(root).encodeToByteArray())
  }

  /**
   * Makes each plate's per-filament lists [count] long. A plate remembers one entry per filament
   * of the file it was saved in; left alone, the slicer goes looking for filaments the job file
   * no longer has.
   */
  fun withPlateFilamentCount(archive: ThreeMfArchive, count: Int): ThreeMfArchive {
    val text = archive.text(ThreeMfArchive.MODEL_SETTINGS)
      ?: throw IllegalArgumentException("the archive has no model settings")
    val root = Xml.parse(text)
    for (plate in root.elements("plate")) {
      for (metadata in plate.elements("metadata")) {
        if (metadata.attributes["key"] !in PLATE_FILAMENT_LISTS) continue
        val values = metadata.attributes["value"].orEmpty().split(' ').filter { it.isNotEmpty() }
        val fill = values.firstOrNull() ?: continue
        metadata.attributes["value"] = List(count) { values.getOrElse(it) { fill } }.joinToString(" ")
      }
    }
    return archive.with(ThreeMfArchive.MODEL_SETTINGS, Xml.write(root).encodeToByteArray())
  }

  private val PLATE_FILAMENT_LISTS = setOf("filament_maps", "filament_volume_maps")

  /**
   * Keys the slicer reads from the settings document that describe the plates, not a preset:
   * where each plate's prime tower stands and which build plate the file was set up for.
   */
  val LAYOUT_KEYS = setOf("wipe_tower_x", "wipe_tower_y", "curr_bed_type", "flush_multiplier")

  /**
   * Has [objectIds] not printed with plate [plateIndex], and everything else stay as and where it is (D125).
   * They are switched off where the plate places them, as a person would in the slicer, and taken off
   * the plate's list: with only the first OrcaSlicer still names them as printed. They stay in the file, since
   * layer heights and the like are kept by an object's number in it, and would go to another one.
   */
  fun withoutObjects(archive: ThreeMfArchive, plateIndex: Int, objectIds: Set<String>): ThreeMfArchive {
    if (objectIds.isEmpty()) return archive
    val root = Xml.parse(archive.text(ThreeMfArchive.MODEL_SETTINGS) ?: throw IllegalArgumentException("the archive has no model settings"))
    val plate = root.elements("plate").firstOrNull { it.metadata("plater_id") == plateIndex.toString() } ?: throw IllegalArgumentException("the archive has no plate $plateIndex")
    val gone = plate.elements("model_instance").filter { it.metadata("object_id") in objectIds }
    // An object can be on other plates too. Its places are numbered in the order the model has them.
    val places = gone.map { it.metadata("object_id")!! to (it.metadata("instance_id")?.toIntOrNull() ?: 0) }.toMutableSet()
    require(places.map { it.first }.toSet() == objectIds) { "plate $plateIndex does not have all of the objects $objectIds" }
    plate.children.removeAll { child -> gone.any { it === child } }

    val model = archive.text(ThreeMfMeshes.ROOT_MODEL) ?: throw IllegalArgumentException("the archive has no model")
    val build = model.lastIndexOf("<build").coerceAtLeast(0)
    val seen = HashMap<String, Int>()
    val switched = ITEM.replace(model.substring(build)) { item ->
      val id = OBJECT_ID.find(item.value)?.groupValues?.get(1) ?: return@replace item.value
      val number = seen.getOrElse(id) { 0 }.also { seen[id] = it + 1 }
      if (!places.remove(id to number)) return@replace item.value
      item.value.replace(PRINTABLE, "").replaceFirst("<item", "<item printable=\"0\"")
    }
    require(places.isEmpty()) { "the model does not place $places" }
    return archive
      .with(ThreeMfMeshes.ROOT_MODEL, (model.substring(0, build) + switched).encodeToByteArray())
      .with(ThreeMfArchive.MODEL_SETTINGS, Xml.write(root).encodeToByteArray())
  }

  private fun XmlElement.metadata(key: String): String? = elements("metadata").firstOrNull { it.attributes["key"] == key }?.attributes?.get("value")

  private val ITEM = Regex("<item\\s[^>]*>")
  private val OBJECT_ID = Regex("\\sobjectid=\"([^\"]*)\"")
  private val PRINTABLE = Regex("\\sprintable=\"[^\"]*\"")
}
