package app.printdesk.model

import kotlinx.serialization.Serializable

/**
 * What the server read from an uploaded slicer file, before the user has confirmed anything (D3).
 * A draft creates no project; it is the input to the import wizard.
 */
@Serializable
data class ImportDraft(
  val id: String,
  val sourceName: String,
  /** Content hash of the file exactly as uploaded. */
  val originalFile: String,
  /** Content hash of the settings-free plate template made from it. */
  val templateFile: String,
  val createdAtEpochMillis: Long,
  val plates: List<DraftPlate>,
  val filaments: List<DraftFilament>,
  val printerPreset: String?,
  val processPreset: String?,
  val bedType: String?,
  val slicerVersion: String?,
  /** True once the draft has become a project or a version; it cannot be confirmed again. */
  val confirmed: Boolean = false,
)

@Serializable
data class DraftPlate(
  val index: Int,
  val name: String,
  val settings: Map<String, String>,
  val objects: List<DraftObject>,
)

@Serializable
data class DraftObject(
  val id: String,
  val name: String,
  val slot: Int?,
  val overrides: Map<String, String>,
  val parts: List<DraftPart>,
)

@Serializable
data class DraftPart(
  val id: String,
  val name: String,
  /** The slot this part prints in, after falling back to its object's slot. */
  val slot: Int?,
  val overrides: Map<String, String>,
)

@Serializable
data class DraftFilament(
  val slot: Int,
  val preset: String,
  val colour: String?,
  val type: String?,
  /** True when some part on some plate prints with this slot. */
  val used: Boolean,
)

@Serializable
data class ApiError(val error: String)
