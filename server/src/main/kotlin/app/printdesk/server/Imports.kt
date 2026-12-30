package app.printdesk.server

import app.printdesk.model.DraftFilament
import app.printdesk.model.DraftObject
import app.printdesk.model.DraftPart
import app.printdesk.model.DraftPlate
import app.printdesk.model.ImportDraft
import app.printdesk.server.db.Import_draft
import app.printdesk.server.db.PrintdeskDb
import app.printdesk.threemf.JobFile
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.ThreeMfProject
import app.printdesk.threemf.ThreeMfReader
import app.printdesk.threemf.ZipIo
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

class NotASlicerFileException(message: String) : Exception(message)

/** First step of import (D3): read an uploaded slicer file and keep it as a draft for review. */
class Imports(
  private val db: PrintdeskDb,
  private val files: FileStore,
  private val clock: () -> Long,
  private val newId: () -> String = { UUID.randomUUID().toString() },
) {

  fun create(sourceName: String, upload: ByteArray): ImportDraft {
    val archive = try {
      ZipIo.read(upload)
    } catch (e: Exception) {
      throw NotASlicerFileException("the upload is not a 3mf (zip) file")
    }
    if (archive[ThreeMfArchive.MODEL_SETTINGS] == null) {
      throw NotASlicerFileException("the 3mf has no slicer project data; bare meshes are not supported yet")
    }
    val project = try {
      ThreeMfReader.read(archive)
    } catch (e: Exception) {
      throw NotASlicerFileException("the 3mf's project data could not be read: ${e.message}")
    }

    val original = files.put(upload)
    val template = files.put(ZipIo.write(JobFile.toTemplate(archive)))
    val layout = JobFile.layoutSettings(archive)
    val draft = project.toDraft(newId(), sourceName, original, template, clock())

    db.importDraftQueries.insert(
      id = draft.id,
      source_name = sourceName,
      original_file = original,
      template_file = template,
      layout_json = Json.encodeToString(JsonObject.serializer(), layout),
      draft_json = Json.encodeToString(ImportDraft.serializer(), draft),
      created_at = draft.createdAtEpochMillis,
    )
    return draft
  }

  fun get(id: String): ImportDraft? = db.importDraftQueries.byId(id).executeAsOneOrNull()?.let(::toModel)

  fun list(): List<ImportDraft> = db.importDraftQueries.newestFirst().executeAsList().map(::toModel)

  private fun toModel(row: Import_draft): ImportDraft =
    Json.decodeFromString(ImportDraft.serializer(), row.draft_json).copy(confirmed = row.confirmed_version != null)

  private fun ThreeMfProject.toDraft(id: String, sourceName: String, original: String, template: String, now: Long): ImportDraft {
    val draftPlates = plates.map { plate ->
      DraftPlate(
        index = plate.index,
        name = plate.name,
        settings = plate.settings,
        objects = objectsOn(plate).map { obj ->
          DraftObject(
            id = obj.id,
            name = obj.name,
            slot = obj.slot,
            overrides = obj.overrides,
            parts = obj.parts.map { DraftPart(it.id, it.name, it.slot ?: obj.slot, it.overrides) },
          )
        },
      )
    }
    val usedSlots = draftPlates.flatMap { it.objects }.flatMap { obj -> obj.parts.map { it.slot } + obj.slot }.filterNotNull().toSet()
    return ImportDraft(
      id = id,
      sourceName = sourceName,
      originalFile = original,
      templateFile = template,
      createdAtEpochMillis = now,
      plates = draftPlates,
      filaments = filaments.map { DraftFilament(it.slot, it.preset, it.colour, it.type, used = it.slot in usedSlots) },
      printerPreset = printerPreset,
      processPreset = processPreset,
      bedType = bedType,
      slicerVersion = slicerVersion,
    )
  }

  /** The slicer's own picture of plate [plate] in the uploaded file, if it saved one. */
  fun thumbnail(draftId: String, plate: Int): ByteArray? {
    val row = db.importDraftQueries.byId(draftId).executeAsOneOrNull() ?: return null
    return plateThumbnail(files.get(row.original_file) ?: return null, plate)
  }
}

/** Bambu Studio and Orca store one picture per plate at this path. */
fun plateThumbnail(threeMf: ByteArray, plate: Int): ByteArray? = ZipIo.read(threeMf)["Metadata/plate_$plate.png"]
