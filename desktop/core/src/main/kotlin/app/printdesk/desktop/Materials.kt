package app.printdesk.desktop

import app.printdesk.model.Color
import app.printdesk.model.Material
import app.printdesk.model.Preset
import app.printdesk.model.PresetKind
import app.printdesk.model.Printer
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveMaterial
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The part of the server that holds materials and colors. The real one speaks HTTP; tests use a fake. */
interface MaterialServer {
  fun colors(): List<Color>
  /** Adds a color, or changes the one with [id]. Throws [ServerRefusal] with the server's reason. */
  fun saveColor(id: String?, color: SaveColor): Color
  fun deleteColor(id: String)
  fun materials(): List<Material>
  fun saveMaterial(id: String?, material: SaveMaterial): Material
  fun deleteMaterial(id: String)
  fun printers(): List<Printer>
  fun presets(): List<Preset>
}

/** One shade a filament maker sells. */
data class CatalogColor(val name: String, val hex: String)

/** One product line of a filament maker, such as Bambu's PLA Basic, with the colors it comes in. */
data class CatalogLine(
  val name: String,
  val colors: List<CatalogColor>,
  /** How many of the line's filaments were left out because they are two colors in one spool. */
  val twoTone: Int,
) {
  /** The name a material made from this line gets. */
  val material: String get() = "Bambu $name"

  /** The plastic, read off the line's name: "PLA" for "PLA Basic". */
  val type: String get() = name.substringBefore(' ')
}

/**
 * Bambu Lab's filament colors, read from the list Bambu Studio ships with. Reading it from the
 * installed slicer keeps it as current as the slicer is, and keeps the shades exactly Bambu's.
 * A color here is one shade, so the two-tone spools are counted and left out.
 */
fun bambuCatalog(app: File = File("/Applications/BambuStudio.app")): List<CatalogLine> {
  val file = File(app, "Contents/Resources/profiles/BBL/filament/filaments_color_codes.json")
  if (!file.isFile) throw SlicerNotFound("Bambu Studio's list of filament colors was not found in ${app.path}.")
  return parseBambuCatalog(file.readText())
}

internal fun parseBambuCatalog(text: String): List<CatalogLine> {
  class Row(val line: String, val name: String, val shades: List<String>, val code: String)
  val rows = Json.parseToJsonElement(text).jsonObject.getValue("data").jsonArray.mapNotNull { item ->
    val entry = item.jsonObject
    val line = entry["fila_type"]?.jsonPrimitive?.content?.trim().orEmpty()
    val name = entry["fila_color_name"]?.jsonObject?.get("en")?.jsonPrimitive?.content?.trim().orEmpty()
    val shades = entry["fila_color"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
    if (line.isEmpty() || name.isEmpty() || shades.isEmpty()) null else Row(line, name, shades, entry["fila_color_code"]?.jsonPrimitive?.content.orEmpty())
  }
  return rows.groupBy { it.line }.map { (line, entries) ->
    val single = entries.filter { it.shades.size == 1 && HEX.matches(it.shades.single().take(7)) }
    CatalogLine(
      line,
      // Bambu's codes run white, black and greys, then round the color wheel, which reads better than the alphabet.
      single.sortedBy { it.code }.distinctBy { it.name.lowercase() }.map { CatalogColor(it.name, it.shades.single().take(7).uppercase()) },
      twoTone = entries.size - single.size,
    )
  }.filter { it.colors.isNotEmpty() }.sortedWith(compareBy({ FIRST.indexOf(it.name).let { at -> if (at < 0) FIRST.size else at } }, { it.name }))
}

private val HEX = Regex("#[0-9A-Fa-f]{6}")

/** The lines most people stock, ahead of the rest. */
private val FIRST = listOf("PLA Basic", "PLA Matte")

/** What adding a catalog line would do, worked out before anything is sent. */
class CatalogPlan(
  val line: CatalogLine,
  /** The material on the server this line already is, if any. */
  val material: Material?,
  val entries: List<Entry>,
  /** The filament profile each printer would print this material with, by printer id. */
  val profiles: Map<String, String>,
  /** Printers the server has no profile of this line for. */
  val withoutProfile: List<Printer>,
) {
  /** [name] is what the color will be called here; [existing] is set when the server already has it. */
  data class Entry(val color: CatalogColor, val name: String, val existing: Color?)
}

/**
 * Works out what adding [line] means against what the server has.
 * - The material is found by its name, "Bambu PLA Basic".
 * - A color is already there when the material has one by Bambu's name.
 * - Color names are unique on the server. When another material already has a "Black", this
 *   line's becomes "Black (PETG Basic)".
 * - Each printer gets the line's own profile for it, when the server has one: a filament preset
 *   named "Bambu PLA Basic @…" that says it fits the printer's machine preset.
 */
fun planCatalog(line: CatalogLine, materials: List<Material>, colors: List<Color>, printers: List<Printer>, presets: List<Preset>): CatalogPlan {
  val material = materials.firstOrNull { it.name.equals(line.material, ignoreCase = true) }
  val byName = colors.associateBy { it.name.lowercase() }
  val entries = line.colors.map { color ->
    val longName = "${color.name} (${line.name})"
    val plain = byName[color.name.lowercase()]
    val existing = listOfNotNull(plain, byName[longName.lowercase()]).firstOrNull { material != null && it.materialId == material.id }
    CatalogPlan.Entry(color, existing?.name ?: if (plain == null) color.name else longName, existing)
  }
  val machineNames = presets.filter { it.kind == PresetKind.MACHINE }.associate { it.id to it.name }
  val ofLine = presets.filter { it.kind == PresetKind.FILAMENT && it.name.startsWith("${line.material} @", ignoreCase = true) }.sortedBy { it.name }
  val profiles = printers.mapNotNull { printer ->
    val kept = material?.presets?.get(printer.id)
    val machine = machineNames[printer.machinePreset]
    val found = kept ?: ofLine.firstOrNull { machine != null && machine in it.compatiblePrinters }?.id
    found?.let { printer.id to it }
  }.toMap()
  return CatalogPlan(line, material, entries, profiles, printers.filter { it.id !in profiles })
}

class CatalogResult(val material: Material, val added: List<Color>, val failures: List<String>)

/**
 * Adds the [chosen] colors of a plan (by Bambu's names), making the material first when it is not
 * there. A color the server refuses is reported and the rest still go.
 */
fun addFromCatalog(server: MaterialServer, plan: CatalogPlan, chosen: Set<String>): CatalogResult {
  val existing = plan.material
  val material = when {
    existing == null -> server.saveMaterial(null, SaveMaterial(plan.line.material, plan.line.type, plan.profiles))
    existing.presets != plan.profiles -> server.saveMaterial(existing.id, SaveMaterial(existing.name, existing.type, plan.profiles))
    else -> existing
  }
  val added = mutableListOf<Color>()
  val failures = mutableListOf<String>()
  for (entry in plan.entries) {
    if (entry.existing != null || entry.color.name !in chosen) continue
    try {
      added += server.saveColor(null, SaveColor(entry.name, entry.color.hex, material.id))
    } catch (e: ServerRefusal) {
      failures += "${entry.name} was not added: ${e.message}"
    }
  }
  return CatalogResult(material, added, failures)
}
