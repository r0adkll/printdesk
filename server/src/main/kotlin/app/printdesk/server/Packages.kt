package app.printdesk.server

import app.printdesk.model.JobPackage
import app.printdesk.model.PackageFilament
import app.printdesk.model.PresetRef
import app.printdesk.model.Project
import app.printdesk.model.ResolveRequest
import app.printdesk.server.db.PrintdeskDb
import app.printdesk.threemf.Carrier
import app.printdesk.threemf.JobFile
import app.printdesk.threemf.PartRef
import app.printdesk.threemf.ZipIo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Turns a resolved job into the file and presets a slicer is run with (D13, D50). */
class Packages(
  private val db: PrintdeskDb,
  private val files: FileStore,
  private val options: Options,
  private val settings: Settings,
) {

  /** Null when the project's latest version has no job with that id. Refused when the job is not ready. */
  fun build(project: Project, jobId: String, request: ResolveRequest): JobPackage? {
    val version = project.versions.last()
    val job = version.jobs.firstOrNull { it.id == jobId } ?: return null
    val resolution = options.resolve(project, request)
    val resolved = resolution.jobs.firstOrNull { it.jobId == jobId }
      ?: throw InvalidException("these choices leave job '${job.name}' out")
    val slotColors = resolution.slots.associateBy { it.slotId }

    val printer = resolved.printer
    val machine = resolved.machine
    val process = resolved.process
    val complete = printer != null && machine != null && process != null &&
      resolved.filaments.all { it.preset != null && slotColors[it.slotId]?.color != null }
    if (!complete) {
      val reasons = (resolution.problems + resolution.settingsProblems).ifEmpty { listOf("its settings are incomplete") }
      throw InvalidException("job '${job.name}' is not ready: ${reasons.joinToString("; ")}")
    }

    // The job file holds only the filaments this job prints with, in the order of the template's
    // filament numbers, so position 1..n here is filament 1..n in the file.
    val usedSlots = version.slots.filter { slot -> resolved.filaments.any { it.slotId == slot.id } }.sortedBy { it.filamentSlot }
    val position = usedSlots.withIndex().associate { (index, slot) -> slot.id to index + 1 }
    val filaments = usedSlots.map { slot ->
      val filament = resolved.filaments.first { it.slotId == slot.id }
      PackageFilament(position.getValue(slot.id), slot.name, slotColors.getValue(slot.id).color!!, filament.material!!, filament.preset!!)
    }

    val carrier = Carrier.generate(
      flattened(machine),
      flattened(process),
      filaments.map { flattened(it.preset) },
      filaments.map { it.color.hex },
    )
    val layout = Json.parseToJsonElement(db.projectQueries.versionById(version.id).executeAsOne().layout_json).jsonObject
    val template = ZipIo.read(files.get(version.templateFile) ?: error("template ${version.templateFile} is missing from the file store"))

    var archive = JobFile.withCarrier(template, Json.encodeToString(JsonObject.serializer(), carrier).encodeToByteArray(), layout)
    archive = JobFile.withPurge(archive, List(filaments.size) { from -> List(filaments.size) { to -> if (from == to) 0 else PLACEHOLDER_PURGE_MM3 } }, 1.0)
    archive = JobFile.withPlateFilamentCount(archive, filaments.size)
    archive = JobFile.withEverySlot(archive, 1)
    val (withSlots, unmatched) = JobFile.withPartSlots(archive, job.parts.associate { PartRef(it.objectId, it.partId) to position.getValue(it.slotId) })
    check(unmatched.isEmpty()) { "the template no longer has parts $unmatched of job '${job.name}'" }

    val warnings = buildList {
      if (filaments.size > 1) add("purge volumes are a fixed $PLACEHOLDER_PURGE_MM3 mm3 per colour change until Printdesk computes them")
    }
    return JobPackage(job.id, job.name, files.put(ZipIo.write(withSlots)), job.plateIndex, printer, machine, process, filaments, warnings)
  }

  private fun flattened(ref: PresetRef): JsonObject =
    settings.presetVersion(ref.presetId, ref.version)?.flattened ?: error("preset ${ref.name} v${ref.version} is missing")

  private companion object {
    /** Stands in until purge volumes are computed from the colours (D31, OQ2). Generous, to avoid colour bleed. */
    const val PLACEHOLDER_PURGE_MM3 = 500
  }
}
