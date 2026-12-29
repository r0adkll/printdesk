package app.printdesk.threemf

/** What a slicer project file says about itself, read without a slicer. */
data class ThreeMfProject(
  val plates: List<Plate>,
  val objects: List<PrintObject>,
  val filaments: List<Filament>,
  val printerPreset: String?,
  val processPreset: String?,
  val bedType: String?,
  val slicerVersion: String?,
) {
  fun objectById(id: String): PrintObject? = objects.firstOrNull { it.id == id }

  /** The objects placed on [plate], in the file's order. */
  fun objectsOn(plate: Plate): List<PrintObject> = plate.objectIds.mapNotNull(::objectById)
}

data class Plate(
  val index: Int,
  val name: String,
  val objectIds: List<String>,
  /** Plate-level settings such as `bed_type` or `print_sequence`; file bookkeeping is left out. */
  val settings: Map<String, String>,
)

data class PrintObject(
  val id: String,
  val name: String,
  /** 1-based filament slot; null when the file leaves it to the default. */
  val slot: Int?,
  val overrides: Map<String, String>,
  val parts: List<Part>,
)

data class Part(
  val id: String,
  val name: String,
  val subtype: String,
  /** 1-based filament slot; null means the part follows its object. */
  val slot: Int?,
  val overrides: Map<String, String>,
)

data class Filament(
  /** 1-based, as slicers and `extruder` values count. */
  val slot: Int,
  val preset: String,
  val colour: String?,
  val type: String?,
)
