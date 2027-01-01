package app.printdesk.model

import kotlinx.serialization.Serializable

/** One thing that gets printed. See the glossary. */
@Serializable
data class Project(
  val id: String,
  val name: String,
  val createdAtEpochMillis: Long,
  /** Oldest first. */
  val versions: List<ProjectVersion>,
  val options: List<ProjectOption> = emptyList(),
  val colorways: List<Colorway> = emptyList(),
  /** Recipe id per job name. */
  val jobRecipes: Map<String, String> = emptyMap(),
  /** The corner each object's seam is hidden at, for the objects one was chosen for (D103). */
  val seams: List<JobSeam> = emptyList(),
)

@Serializable
data class ProjectVersion(
  val id: String,
  /** 1 for a project's first version, counting up. */
  val number: Int,
  /** Content hash of the settings-free plate template all of this version's jobs print from. */
  val templateFile: String,
  val createdAtEpochMillis: Long,
  val slots: List<Slot>,
  val jobs: List<Job>,
)

/** A colour role. [filamentSlot] is the 1-based filament number the template's parts refer to. */
@Serializable
data class Slot(val id: String, val filamentSlot: Int, val name: String)

/** One plate of the template that prints as a unit. */
@Serializable
data class Job(
  val id: String,
  val plateIndex: Int,
  val name: String,
  /** Plate-level settings from the file, such as bed type or print order. */
  val settings: Map<String, String>,
  val parts: List<JobPart>,
  /** The objects its parts make up, in the file's order. */
  val objects: List<JobObject> = emptyList(),
)

@Serializable
data class JobPart(
  val id: String,
  /** The ids the template gives the object and the part; used to address it when building a job file. */
  val objectId: String,
  val partId: String,
  val objectName: String,
  val name: String,
  val slotId: String,
  val overrides: Map<String, String>,
)

/** The user's answers to an import draft (D3). Nothing is created until this is sent. */
@Serializable
data class ConfirmImport(
  val projectName: String,
  /** A name for every filament slot the chosen plates use. */
  val slots: List<SlotChoice>,
  /** The plates to keep, each becoming a job. Plates not listed are left out. */
  val jobs: List<JobChoice>,
)

/**
 * Confirms a draft as the next version of an existing project. Options, colorways and recipes
 * refer to slots and jobs by name, so reusing the previous version's names carries them over.
 */
@Serializable
data class AddVersion(val draftId: String, val slots: List<SlotChoice>, val jobs: List<JobChoice>)

@Serializable
data class AddedVersion(
  val project: Project,
  /** What no longer lines up with the new version, such as an option for a slot it does not have. Empty means nothing to fix. */
  val toFix: List<String>,
)

@Serializable
data class SlotChoice(val filamentSlot: Int, val name: String)

@Serializable
data class JobChoice(val plateIndex: Int, val name: String)

/** A new name for a project. */
@Serializable
data class SaveProjectName(val name: String)

/** Every project there is, by id, in the order to list them in. */
@Serializable
data class SaveProjectOrder(val ids: List<String>)
