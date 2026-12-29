package app.printdesk.server

import app.printdesk.model.ConfirmImport
import app.printdesk.model.ImportDraft
import app.printdesk.model.Job
import app.printdesk.model.JobPart
import app.printdesk.model.Project
import app.printdesk.model.ProjectVersion
import app.printdesk.model.Slot
import app.printdesk.server.db.PrintdeskDb
import java.util.UUID
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** The answers do not fit the draft. The message says which one and why. */
class InvalidConfirmationException(message: String) : Exception(message)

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
   */
  fun confirm(draftId: String, answers: ConfirmImport): Project? {
    val row = db.importDraftQueries.byId(draftId).executeAsOneOrNull() ?: return null
    if (row.confirmed_version != null) throw AlreadyConfirmedException()
    val draft = Json.decodeFromString(ImportDraft.serializer(), row.draft_json)
    validate(draft, answers)

    val projectId = newId()
    val versionId = newId()
    val now = clock()
    db.transaction {
      db.projectQueries.insertProject(projectId, answers.projectName.trim(), now)
      db.projectQueries.insertVersion(versionId, projectId, 1, row.template_file, row.layout_json, now)

      val slotIds = answers.slots.associate { choice ->
        val id = newId()
        db.projectQueries.insertSlot(id, versionId, choice.filamentSlot.toLong(), choice.name.trim())
        choice.filamentSlot to id
      }
      for (choice in answers.jobs) {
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
      db.importDraftQueries.markConfirmed(versionId, draftId)
    }
    return get(projectId)
  }

  private fun validate(draft: ImportDraft, answers: ConfirmImport) {
    if (answers.projectName.isBlank()) throw InvalidConfirmationException("the project needs a name")
    if (answers.jobs.isEmpty()) throw InvalidConfirmationException("choose at least one plate to keep")

    requireDistinct(answers.jobs.map { it.plateIndex }, "plate")
    requireDistinctNames(answers.jobs.map { it.name }, "job")
    requireDistinct(answers.slots.map { it.filamentSlot }, "filament slot")
    requireDistinctNames(answers.slots.map { it.name }, "slot")

    val named = answers.slots.map { it.filamentSlot }.toSet()
    for (choice in answers.jobs) {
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

  fun list(): List<Project> = db.projectQueries.projects().executeAsList().map { load(it.id, it.name, it.created_at) }

  fun get(id: String): Project? =
    db.projectQueries.projectById(id).executeAsOneOrNull()?.let { load(it.id, it.name, it.created_at) }

  /** Set by the graph once Options exists; projects then carry their options and colorways. */
  var options: Options? = null
  var settings: Settings? = null

  private fun load(id: String, name: String, createdAt: Long) = Project(
    options = options?.optionsOf(id).orEmpty(),
    colorways = options?.colorwaysOf(id).orEmpty(),
    jobRecipes = settings?.jobRecipesOf(id).orEmpty(),
    id = id,
    name = name,
    createdAtEpochMillis = createdAt,
    versions = db.projectQueries.versionsOf(id).executeAsList().map { version ->
      ProjectVersion(
        id = version.id,
        number = version.number.toInt(),
        templateFile = version.template_file,
        createdAtEpochMillis = version.created_at,
        slots = db.projectQueries.slotsOf(version.id).executeAsList().map { Slot(it.id, it.filament_slot.toInt(), it.name) },
        jobs = db.projectQueries.jobsOf(version.id).executeAsList().map { job ->
          Job(
            id = job.id,
            plateIndex = job.plate_index.toInt(),
            name = job.name,
            settings = Json.decodeFromString(stringMap, job.settings_json),
            parts = db.projectQueries.partsOf(job.id).executeAsList().map {
              JobPart(
                id = it.id,
                objectId = it.object_id,
                partId = it.part_id,
                objectName = it.object_name,
                name = it.name,
                slotId = it.slot_id,
                overrides = Json.decodeFromString(stringMap, it.overrides_json),
              )
            },
          )
        },
      )
    },
  )

  private companion object {
    /** A part with no slot of its own or its object's prints with the first filament. */
    const val DEFAULT_FILAMENT_SLOT = 1
  }
}
