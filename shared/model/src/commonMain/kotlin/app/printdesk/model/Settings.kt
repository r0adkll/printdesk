package app.printdesk.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

enum class PresetKind { MACHINE, PROCESS, FILAMENT }

/** A slicer-native settings document with history (D4). */
@Serializable
data class Preset(
  val id: String,
  val kind: PresetKind,
  val name: String,
  /** Which slicer family the document is for, e.g. "bambu". */
  val flavor: String,
  val latestVersion: Int,
  /** The slicer release whose system presets the latest version was flattened against. */
  val systemBase: String,
  val updatedAtEpochMillis: Long,
  /**
   * The machine presets a filament or process preset says it is for, by name. Empty means it
   * names none, which slicers read as "any".
   */
  val compatiblePrinters: List<String> = emptyList(),
  /**
   * For a machine preset: the names other presets may know it by, which are its own name and the
   * built-in preset it was made from. Empty for other kinds.
   */
  val answersTo: List<String> = emptyList(),
)

@Serializable
data class PresetVersion(
  val number: Int,
  val systemBase: String,
  val createdAtEpochMillis: Long,
  /** As the slicer stores it: overrides plus the name of the preset it inherits from. */
  val document: JsonObject,
  /** Every key resolved; what a slicer's command line is given. */
  val flattened: JsonObject,
)

/** Sent by the desktop app when it pulls presets from a slicer (D29). */
@Serializable
data class SavePreset(
  val kind: PresetKind,
  val name: String,
  val flavor: String,
  val systemBase: String,
  val document: JsonObject,
  val flattened: JsonObject,
)

@Serializable
data class SavedPreset(
  val preset: Preset,
  /** False when the upload matched the latest version and nothing new was stored. */
  val newVersion: Boolean,
)

@Serializable
data class Printer(val id: String, val name: String, val model: String, val machinePreset: String? = null)

@Serializable
data class SavePrinter(val name: String, val model: String, val machinePreset: String? = null)

/** A filament that is stocked, with the tuned filament preset for each printer it may run on. */
@Serializable
data class Material(val id: String, val name: String, val type: String, val presets: Map<String, String> = emptyMap())

@Serializable
data class SaveMaterial(val name: String, val type: String, val presets: Map<String, String> = emptyMap())

/** Process settings for a kind of job, with the process preset for each printer. */
@Serializable
data class Recipe(val id: String, val name: String, val presets: Map<String, String> = emptyMap())

@Serializable
data class SaveRecipe(val name: String, val presets: Map<String, String> = emptyMap())

/** Which recipe each job of a project prints with, by job name. */
@Serializable
data class SaveJobRecipes(val jobs: Map<String, String>)

/** One exact preset version. */
@Serializable
data class PresetRef(val presetId: String, val name: String, val version: Int)

@Serializable
data class ResolvedFilament(val slotId: String, val material: String?, val preset: PresetRef?)

/** Everything a slicer needs to produce one job: the file to open and the presets to load with it. */
@Serializable
data class JobPackage(
  val jobId: String,
  val jobName: String,
  /** Content hash of the job file; fetch it from /files. */
  val file: String,
  /** The plate of the file to slice. */
  val plateIndex: Int,
  val printer: Printer,
  val machine: PresetRef,
  val process: PresetRef,
  /** In filament order: the first is filament 1 of the job file. */
  val filaments: List<PackageFilament>,
  /** Things that work but are not yet right, such as placeholder purge volumes. */
  val warnings: List<String> = emptyList(),
  /** What became of every adjustment there is. Whoever slices lays the settings of the applied ones over the presets. */
  val adjustments: List<PackageAdjustment> = emptyList(),
  /** The slicer the file and the presets are for. A package from before there was a choice is for Bambu Studio. */
  val engine: SlicerId = SlicerId.BAMBU,
)

@Serializable
data class PackageFilament(val position: Int, val slot: String, val color: Color, val material: String, val preset: PresetRef)
