package app.printdesk.model

import kotlinx.serialization.Serializable

/** What the server has of the filament catalog: a copy of a public list of makers, their lines and colors. */
@Serializable
data class CatalogStatus(
  /** The catalog's own release, such as "2026.12.29". Null when it has never been fetched. */
  val version: String?,
  val refreshedAtEpochMillis: Long?,
  val brands: Int,
  val lines: Int,
  val colors: Int,
  /** Whose data it is, to show wherever the catalog is shown. */
  val attribution: String,
)

@Serializable
data class CatalogBrand(val id: String, val name: String, val lines: Int, val colors: Int)

/** A kind of plastic, such as PLA, with how many lines are made of it. */
@Serializable
data class CatalogType(val name: String, val lines: Int)

/** One product line of a maker, such as Bambu Lab's PLA Basic. */
@Serializable
data class CatalogLine(val id: String, val brand: String, val name: String, val type: String, val colors: Int, val discontinued: Boolean = false)

/** A line's colors, set against what this server already has. */
@Serializable
data class CatalogLinePlan(
  val line: CatalogLine,
  /** The material these colors go into: its name, and its id when it already exists. */
  val materialName: String,
  val materialId: String? = null,
  val colors: List<CatalogLineColor>,
  /** Printers the server has no filament profile of this line for, by name. */
  val printersWithoutProfile: List<String> = emptyList(),
  /** Colors of the line the catalog gives no single shade for. */
  val leftOut: Int = 0,
)

@Serializable
data class CatalogLineColor(
  /** The maker's name for the color. */
  val name: String,
  val hex: String,
  /** What it is, or would be, called on this server, where color names are unique. */
  val nameHere: String,
  /** Set when the material already has this color. */
  val colorId: String? = null,
  val discontinued: Boolean = false,
)

/** Which of a line's colors to add, by the maker's names. */
@Serializable
data class AddCatalogColors(val colors: List<String>)

@Serializable
data class AddedCatalogColors(val material: Material, val added: List<Color>, val failures: List<String> = emptyList())
