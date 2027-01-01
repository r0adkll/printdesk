package app.printdesk.server

import app.printdesk.model.AddVersion
import app.printdesk.model.ConfirmImport
import app.printdesk.model.ImportDraft
import app.printdesk.model.Job
import app.printdesk.model.JobChoice
import app.printdesk.model.JobPart
import app.printdesk.model.Project
import app.printdesk.model.ProjectVersion
import app.printdesk.model.SaveProjectName
import app.printdesk.model.SaveProjectOrder
import app.printdesk.model.Slot
import app.printdesk.model.SlotChoice
import app.printdesk.server.db.Import_draft
import app.printdesk.server.db.PrintdeskDb
import java.util.UUID
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** The answers do not fit the draft. The message says which one and why. */
class InvalidConfirmationException(message: String) : Exception(message)

/** A new order was made from a list of projects that is no longer the one there is. */
class ProjectsChangedException : Exception("the list of projects has changed since, so the new order was not saved")

class AlreadyConfirmedException : Exception("this import has already been confirmed")

class Projects(
  private val db: PrintdeskDb,
  private val clock: () -> Long,
  private val newId: () -> String = { UUID.randomUUID().toString() },
) {
  private val stringMap = MapSerializer(String.serializer(), String.serializer())

  /**
   * Second step of import (D3): turn a reviewed draft into a project with its first version.
   * Returns null when there is no such draft. Either everything is created or nothing is.
   * No other project may have the name (D102).
   */
  fun confirm(draftId: String, answers: ConfirmImport): Project? {
    val (row, draft) = openDraft(draftId) ?: return null
    if (answers.projectName.isBlank()) throw InvalidConfirmationException("the project needs a name")
    validate(draft, answers.slots, answers.jobs)

    val projectId = newId()
    val name = answers.projectName.trim()
    db.transaction {
      requireFreeName(name)
      db.projectQueries.insertProject(projectId, name, clock())
      insertVersion(projectId, 1, row, draft, answers.slots, answers.jobs)
    }
    return get(projectId)
  }

  /**
   * Confirms a draft as the next version of an existing project: new geometry, the same project.
   * Earlier versions are kept as they were (D30). Returns null when there is no such draft.
   */
  fun addVersion(project: Project, answers: AddVersion): Project? {
    val (row, draft) = openDraft(answers.draftId) ?: return null
    validate(draft, answers.slots, answers.jobs)
    db.transaction {
      val next = db.projectQueries.versionsOf(project.id).executeAsList().maxOf { it.number } + 1
      insertVersion(project.id, next, row, draft, answers.slots, answers.jobs)
    }
    return get(project.id)
  }

  private fun openDraft(draftId: String): Pair<Import_draft, ImportDraft>? {
    val row = db.importDraftQueries.byId(draftId).executeAsOneOrNull() ?: return null
    if (row.confirmed_version != null) throw AlreadyConfirmedException()
    return row to Json.decodeFromString(ImportDraft.serializer(), row.draft_json)
  }

  /** Call inside a transaction. */
  private fun insertVersion(projectId: String, number: Long, row: Import_draft, draft: ImportDraft, slots: List<SlotChoice>, jobs: List<JobChoice>) {
    val versionId = newId()
    db.projectQueries.insertVersion(versionId, projectId, number, row.template_file, row.layout_json, clock())
    val slotIds = slots.associate { choice ->
      val id = newId()
      db.projectQueries.insertSlot(id, versionId, choice.filamentSlot.toLong(), choice.name.trim())
      choice.filamentSlot to id
    }
    for (choice in jobs) {
      val plate = draft.plates.first { it.index == choice.plateIndex }
      val jobId = newId()
      db.projectQueries.insertJob(
        jobId, versionId, plate.index.toLong(), choice.name.trim(), Json.encodeToString(stringMap, plate.settings),
      )
      var position = 0L
      for (obj in plate.objects) {
        for (part in obj.parts) {
          db.projectQueries.insertPart(
            id = newId(),
            job_id = jobId,
            position = position++,
            object_id = obj.id,
            part_id = part.id,
            object_name = obj.name,
            name = part.name,
            slot_id = slotIds.getValue(part.slot ?: DEFAULT_FILAMENT_SLOT),
            overrides_json = Json.encodeToString(stringMap, obj.overrides + part.overrides),
          )
        }
      }
    }
    db.importDraftQueries.markConfirmed(versionId, row.id)
  }

  private fun validate(draft: ImportDraft, slots: List<SlotChoice>, jobs: List<JobChoice>) {
    if (jobs.isEmpty()) throw InvalidConfirmationException("choose at least one plate to keep")

    requireDistinct(jobs.map { it.plateIndex }, "plate")
    requireDistinctNames(jobs.map { it.name }, "plate")
    requireDistinct(slots.map { it.filamentSlot }, "filament slot")
    requireDistinctNames(slots.map { it.name }, "slot")

    val named = slots.map { it.filamentSlot }.toSet()
    for (choice in jobs) {
      val plate = draft.plates.firstOrNull { it.index == choice.plateIndex }
        ?: throw InvalidConfirmationException("the file has no plate ${choice.plateIndex}")
      if (plate.objects.isEmpty()) throw InvalidConfirmationException("plate ${plate.index} has nothing on it")
      val used = plate.objects.flatMap { obj -> obj.parts.map { it.slot ?: DEFAULT_FILAMENT_SLOT } }.toSet()
      val missing = (used - named).sorted()
      if (missing.isNotEmpty()) {
        throw InvalidConfirmationException(
          "plate ${plate.index} prints with filament ${missing.joinToString(", ")}, which has no slot name",
        )
      }
    }
    val known = draft.filaments.map { it.slot }.toSet()
    val unknown = (named - known).sorted()
    if (known.isNotEmpty() && unknown.isNotEmpty()) {
      throw InvalidConfirmationException("the file has no filament ${unknown.joinToString(", ")}")
    }
  }

  private fun requireDistinct(values: List<Int>, what: String) {
    val repeated = values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
    if (repeated.isNotEmpty()) throw InvalidConfirmationException("$what ${repeated.first()} is listed more than once")
  }

  private fun requireDistinctNames(names: List<String>, what: String) {
    if (names.any { it.isBlank() }) throw InvalidConfirmationException("every $what needs a name")
    val repeated = names.groupingBy { it.trim().lowercase() }.eachCount().filterValues { it > 1 }.keys
    if (repeated.isNotEmpty()) throw InvalidConfirmationException("two ${what}s are both named '${repeated.first()}'")
  }

  /**
   * Gives a project another name (D102). No other project may have it; its own name again changes
   * nothing.
   */
  fun rename(project: Project, request: SaveProjectName): Project {
    val name = request.name.trim()
    if (name.isEmpty()) throw InvalidException("the project needs a name")
    if (name == project.name) return project
    if (name.length > MAX_NAME) throw InvalidException("a project's name can be at most $MAX_NAME characters")
    db.transaction {
      requireFreeName(name, except = project.id)
      db.projectQueries.renameProject(name, project.id)
    }
    return get(project.id)!!
  }

  /**
   * Refuses a name another project has, ignoring case, since the command line and the desktop core
   * find a project by name (D102). [except] is the project that is taking the name. Call inside a
   * transaction.
   */
  private fun requireFreeName(name: String, except: String? = null) {
    val other = db.projectQueries.projects().executeAsList().firstOrNull { it.id != except && it.name.equals(name, ignoreCase = true) }
    if (other != null) throw InvalidException("there is already a project named '${other.name}'")
  }

  /**
   * Puts the projects in another order, the same for everyone (D104). [request] names each project
   * there is once. One that was added or deleted meanwhile refuses it, so that the list is read again.
   */
  fun reorder(request: SaveProjectOrder): List<Project> {
    db.transaction {
      val names = db.projectQueries.projects().executeAsList().associate { it.id to it.name }
      val repeated = request.ids.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.firstOrNull()
      if (repeated != null) throw InvalidException("project '${names[repeated] ?: repeated}' is listed more than once")
      if (request.ids.toSet() != names.keys) throw ProjectsChangedException()
      request.ids.forEachIndexed { at, id -> db.projectQueries.placeProject(at.toLong(), id) }
    }
    return list()
  }

  /**
   * Removes a project with its versions, options, colorways and recipe choices (D64), and the jobs
   * that were made from it (D105). Colors,
   * materials, recipes and printers are shared and stay. Stored files stay too: other projects
   * and import drafts may use the same bytes.
   */
  fun delete(id: String): Boolean = db.transactionWithResult {
    if (db.projectQueries.projectNameById(id).executeAsOneOrNull() == null) return@transactionWithResult false
    db.printJobQueries.deletePrintsOfProject(id)
    db.printJobQueries.deletePrintJobsOfProject(id)
    db.projectQueries.deleteJobRecipesOfProject(id)
    db.seamsQueries.deleteSeamsOfProject(id)
    db.projectQueries.deleteColorwaysOfProject(id)
    db.projectQueries.deleteOptionsOfProject(id)
    db.projectQueries.deletePartsOfProject(id)
    db.projectQueries.deleteJobsOfProject(id)
    db.projectQueries.deleteSlotsOfProject(id)
    db.projectQueries.deleteVersionsOfProject(id)
    db.projectQueries.deleteProject(id)
    true
  }

  /** The slicer's picture of the plate a job of the latest version prints, taken from its template. */
  fun thumbnail(project: Project, jobId: String, files: FileStore): ByteArray? {
    val version = project.versions.last()
    val job = version.jobs.firstOrNull { it.id == jobId } ?: return null
    return plateThumbnail(files.get(version.templateFile) ?: return null, job.plateIndex)
  }

  fun list(): List<Project> = db.projectQueries.projects().executeAsList().map { load(it.id, it.name, it.created_at) }

  fun get(id: String): Project? =
    db.projectQueries.projectById(id).executeAsOneOrNull()?.let { load(it.id, it.name, it.created_at) }

  /** Set by the graph once Options exists; projects then carry their options and colorways. */
  var options: Options? = null
  var settings: Settings? = null
  var seams: Seams? = null

  private fun load(id: String, name: String, createdAt: Long) = Project(
    seams = seams?.of(id).orEmpty(),
    options = options?.optionsOf(id).orEmpty(),
    colorways = options?.colorwaysOf(id).orEmpty(),
    jobRecipes = settings?.jobRecipesOf(id).orEmpty(),
    id = id,
    name = name,
    createdAtEpochMillis = createdAt,
    versions = db.projectQueries.versionsOf(id).executeAsList().let { rows -> rows.map { version ->
      ProjectVersion(
        id = version.id,
        number = version.number.toInt(),
        templateFile = version.template_file,
        createdAtEpochMillis = version.created_at,
        slots = db.projectQueries.slotsOf(version.id).executeAsList().map { Slot(it.id, it.filament_slot.toInt(), it.name) },
        jobs = db.projectQueries.jobsOf(version.id).executeAsList().map { job ->
          val parts = db.projectQueries.partsOf(job.id).executeAsList().map {
            JobPart(
              id = it.id,
              objectId = it.object_id,
              partId = it.part_id,
              objectName = it.object_name,
              name = it.name,
              slotId = it.slot_id,
              overrides = Json.decodeFromString(stringMap, it.overrides_json),
            )
          }
          Job(
            id = job.id,
            plateIndex = job.plate_index.toInt(),
            name = job.name,
            settings = Json.decodeFromString(stringMap, job.settings_json),
            parts = parts,
            // Only the latest version is printed, so only it has corners to choose and needs outlines.
            objects = seams?.objects(version.template_file.takeIf { version.id == rows.last().id }, parts).orEmpty(),
          )
        },
      )
    } },
  )

  private companion object {
    /** A part with no slot of its own or its object's prints with the first filament. */
    const val DEFAULT_FILAMENT_SLOT = 1
    const val MAX_NAME = 100
  }
}
