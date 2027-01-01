package app.printdesk.desktop

import app.printdesk.model.AddedCatalogColors
import app.printdesk.model.CatalogBrand
import app.printdesk.model.CatalogLine
import app.printdesk.model.CatalogLinePlan
import app.printdesk.model.CatalogStatus
import app.printdesk.model.CatalogType
import app.printdesk.model.Color
import app.printdesk.model.Material
import app.printdesk.model.Preset
import app.printdesk.model.Printer
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveMaterial

/**
 * The part of the server that holds materials and colors, and its filament catalog: a public list
 * of makers, their lines and colors (D72). The real one speaks HTTP; tests use a fake.
 */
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

  /** What the server has of the catalog. A server from before the catalog answers with a [ServerRefusal] of 404. */
  fun catalogStatus(): CatalogStatus
  /** Has the server fetch the catalog now. */
  fun refreshCatalog(): CatalogStatus
  /** Makers, with what each has of [type] when given. */
  fun catalogBrands(type: String?): List<CatalogBrand>
  /** Kinds of plastic, among one maker's lines when [brand] is given. */
  fun catalogTypes(brand: String?): List<CatalogType>
  fun catalogLines(brand: String?, type: String?, search: String? = null): List<CatalogLine>
  /** One line's colors, set against what the server already has. */
  fun catalogLine(id: String): CatalogLinePlan
  /** Adds the named colors of a line, making its material when there is none. */
  fun addCatalogColors(lineId: String, colors: List<String>): AddedCatalogColors
}

/** Whether a preset says it is for the printer that has this [machine] preset. One that names no printers fits any, and so does every one when there is no machine preset to go by. */
fun app.printdesk.model.Preset.fits(machine: app.printdesk.model.Preset?): Boolean =
  machine == null || compatiblePrinters.isEmpty() || machine.name in compatiblePrinters || machine.answersTo.any { it in compatiblePrinters }
