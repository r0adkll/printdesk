package app.printdesk.model

import kotlinx.serialization.Serializable

/** A shade that can fill a slot: a material plus a shade. A color without a material cannot be printed. */
@Serializable
data class Color(val id: String, val name: String, val hex: String, val materialId: String? = null)

@Serializable
data class SaveColor(val name: String, val hex: String, val materialId: String? = null)

enum class OptionKind { SHAPE, COLOR }

/**
 * A choice made per run (see the glossary). Options belong to the project, not to one version, so
 * they name slots and jobs instead of pointing at ids: a new version that keeps the names keeps
 * its options.
 */
@Serializable
data class ProjectOption(
  val name: String,
  val kind: OptionKind,
  /** COLOR: the slot this option fills. */
  val slot: String? = null,
  /**
   * COLOR: ids of the materials the slot is printed in. The slot offers every color of them,
   * including colors added to them later (D76).
   */
  val materials: List<String> = emptyList(),
  /** COLOR: ids of colors of those materials that this project leaves out. */
  val excludedColors: List<String> = emptyList(),
  /** COLOR: ids of colors offered one by one, beyond the materials. How every option was made before slots took materials. */
  val allowedColors: List<String> = emptyList(),
  /** COLOR: the color used when a run does not choose. */
  val defaultColor: String? = null,
  /** SHAPE: the alternatives; picking one includes its jobs and leaves the others' out. */
  val choices: List<ShapeChoice> = emptyList(),
  /** SHAPE: the choice used when a run does not choose. */
  val defaultChoice: String? = null,
)

/** The colors a color option offers, out of all there are: its materials' colors less the ones left out, and the ones named one by one. */
fun ProjectOption.offered(colors: List<Color>): List<Color> =
  colors.filter { (it.materialId != null && it.materialId in materials && it.id !in excludedColors) || it.id in allowedColors }

@Serializable
data class ShapeChoice(val name: String, val jobs: List<String>)

@Serializable
data class SaveOptions(val options: List<ProjectOption>)

/** A saved, named set of option choices. Keys are option names; values are a color id or a shape choice name. */
@Serializable
data class Colorway(val id: String, val name: String, val choices: Map<String, String>)

@Serializable
data class SaveColorway(val name: String, val choices: Map<String, String>)

/** Ask what a set of choices means. Start from a colorway, override with [choices], defaults fill the rest. */
@Serializable
data class ResolveRequest(
  val colorway: String? = null,
  val choices: Map<String, String> = emptyMap(),
  /** Printer id per job name, to override the suggestion (D34). */
  val printers: Map<String, String> = emptyMap(),
  /** Slicer per plate name, where it is not to be the recipe's (D114). */
  val engines: Map<String, SlicerId> = emptyMap(),
)

/** What would print: which jobs, and the color in each slot those jobs use. */
@Serializable
data class Resolution(
  val versionId: String,
  val jobs: List<ResolvedJob>,
  val slots: List<ResolvedSlot>,
  /** Gaps in the project's setup, such as a used slot with no color. */
  val problems: List<String>,
  /** Gaps in print settings, such as a job with no recipe or a material with no profile for the printer. */
  val settingsProblems: List<String> = emptyList(),
  /** True when nothing is missing and every job can be sliced. Sent, so every client reads the same answer. */
  val ready: Boolean = problems.isEmpty() && settingsProblems.isEmpty(),
)

@Serializable
data class ResolvedJob(
  val jobId: String,
  val name: String,
  /** The printer chosen in the request, else the first that has every setting the job needs. */
  val printer: Printer? = null,
  val recipe: String? = null,
  val machine: PresetRef? = null,
  val process: PresetRef? = null,
  val filaments: List<ResolvedFilament> = emptyList(),
  /** The slicer all these presets are for: the one in the request, else the recipe's. */
  val engine: SlicerId = SlicerId.BAMBU,
)

@Serializable
data class ResolvedSlot(val slotId: String, val name: String, val color: Color?)

/** Ask for a picture of a job, or of the project, in the colours some choices give. */
@Serializable
data class PreviewRequest(
  /** "top" or "bottom"; left out, the side that shows more slots is used. */
  val face: String? = null,
  val colorway: String? = null,
  val choices: Map<String, String> = emptyMap(),
)
