package app.printdesk.model

import kotlinx.serialization.Serializable

/** A shade that can fill a slot. A material will be attached once materials exist. */
@Serializable
data class Color(val id: String, val name: String, val hex: String)

@Serializable
data class SaveColor(val name: String, val hex: String)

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
  /** COLOR: ids of the colors offered, in display order. */
  val allowedColors: List<String> = emptyList(),
  /** COLOR: the color used when a run does not choose. */
  val defaultColor: String? = null,
  /** SHAPE: the alternatives; picking one includes its jobs and leaves the others' out. */
  val choices: List<ShapeChoice> = emptyList(),
  /** SHAPE: the choice used when a run does not choose. */
  val defaultChoice: String? = null,
)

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
data class ResolveRequest(val colorway: String? = null, val choices: Map<String, String> = emptyMap())

/** What would print: which jobs, and the color in each slot those jobs use. */
@Serializable
data class Resolution(
  val versionId: String,
  val jobs: List<ResolvedJob>,
  val slots: List<ResolvedSlot>,
  /** Reasons this cannot print as it stands, such as a used slot with no color. Empty means ready. */
  val problems: List<String>,
)

@Serializable
data class ResolvedJob(val jobId: String, val name: String)

@Serializable
data class ResolvedSlot(val slotId: String, val name: String, val color: Color?)
