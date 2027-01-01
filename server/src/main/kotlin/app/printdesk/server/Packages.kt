package app.printdesk.server

import app.printdesk.model.AdjustmentValue
import app.printdesk.model.Adjustments
import app.printdesk.model.Color
import app.printdesk.model.Job
import app.printdesk.model.JobPackage
import app.printdesk.model.JobPrint
import app.printdesk.model.PackageFilament
import app.printdesk.model.PresetRef
import app.printdesk.model.PrintJob
import app.printdesk.model.Project
import app.printdesk.model.ProjectVersion
import app.printdesk.model.ResolveRequest
import app.printdesk.model.ResolvedJob
import app.printdesk.model.machineSettings
import app.printdesk.server.db.PrintdeskDb
import app.printdesk.threemf.Carrier
import app.printdesk.threemf.JobFile
import app.printdesk.threemf.PartRef
import app.printdesk.threemf.PurgeVolumes
import app.printdesk.threemf.ZipIo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject

/** Turns a resolved job into the file and presets a slicer is run with (D13, D50). */
class Packages(
  private val db: PrintdeskDb,
  private val files: FileStore,
  private val options: Options,
  private val settings: Settings,
  private val seams: Seams,
) {

  /** Null when the project's latest version has no job with that id. Refused when the job is not ready. Adjustments are at their defaults. */
  fun build(project: Project, jobId: String, request: ResolveRequest): JobPackage? {
    val version = project.versions.last()
    val job = version.jobs.firstOrNull { it.id == jobId } ?: return null
    val resolution = options.resolve(project, request)
    val resolved = resolution.jobs.firstOrNull { it.jobId == jobId }
      ?: throw InvalidException("these choices leave plate '${job.name}' out")
    val colors = resolution.slots.mapNotNull { slot -> slot.color?.let { slot.slotId to it } }.toMap()
    return build(project, version, job, resolved, colors, resolution.problems + resolution.settingsProblems, emptyMap())
  }

  /**
   * What a print of a job is sliced with: the version, plate and colors the job was made with (D105),
   * for the printer the print has now. The options and colorways the project has by now play no part.
   * Presets are today's, as tuning one is meant to reach what is sliced next. Refused, saying what,
   * when something it was made with is gone.
   */
  fun build(project: Project, made: PrintJob, print: JobPrint): JobPackage {
    val version = project.versions.firstOrNull { it.id == made.versionId } ?: throw InvalidException("the version of the project that job ${made.code} was made from no longer exists")
    val plate = version.jobs.firstOrNull { it.id == print.plateId } ?: throw InvalidException("plate '${print.plateName}' no longer exists in version ${made.versionNumber}")
    if (settings.printer(print.printerId) == null) throw InvalidException("printer '${print.printerName}' no longer exists: choose another machine for ${print.code}")
    val known = options.colors().associateBy { it.id }
    val used = plate.parts.map { it.slotId }.toSet()
    val colors = version.slots.filter { it.id in used }.associate { slot ->
      val kept = made.slots.firstOrNull { it.slot == slot.name } ?: throw InvalidException("job ${made.code} has no color for slot '${slot.name}'")
      val color = known[kept.colorId] ?: throw InvalidException("color '${kept.colorName}', which slot '${slot.name}' of this job is printed in, no longer exists")
      // Named and shaded as the job has it; what it is printed with comes from the material it is a color of now.
      slot.id to color.copy(name = kept.colorName, hex = kept.hex)
    }
    val problems = mutableListOf<String>()
    val resolved = settings.resolveJob(project.id, plate, version.slots, colors, print.printerId, problems)
    return build(project, version, plate, resolved, colors, problems, made.adjustments)
  }

  private fun build(project: Project, version: ProjectVersion, job: Job, resolved: ResolvedJob, colors: Map<String, Color>, problems: List<String>, chosen: Map<String, AdjustmentValue>): JobPackage {
    val printer = resolved.printer
    val machine = resolved.machine
    val process = resolved.process
    val complete = printer != null && machine != null && process != null &&
      resolved.filaments.all { it.preset != null && it.slotId in colors }
    if (!complete) {
      val reasons = problems.ifEmpty { listOf("its settings are incomplete") }
      throw InvalidException("plate '${job.name}' is not ready: ${reasons.joinToString("; ")}")
    }

    // The job file holds only the filaments this job prints with, in the order of the template's
    // filament numbers, so position 1..n here is filament 1..n in the file.
    val usedSlots = version.slots.filter { slot -> resolved.filaments.any { it.slotId == slot.id } }.sortedBy { it.filamentSlot }
    val position = usedSlots.withIndex().associate { (index, slot) -> slot.id to index + 1 }
    val filaments = usedSlots.map { slot ->
      val filament = resolved.filaments.first { it.slotId == slot.id }
      PackageFilament(position.getValue(slot.id), slot.name, colors.getValue(slot.id), filament.material!!, filament.preset!!)
    }

    // The job file has the adjusted settings too, but what the slicer goes by are the presets it is
    // given beside it. So the package says what to lay over them (D112).
    val processSettings = flattened(process)
    val adjustments = Adjustments.settle(processSettings, chosen)
    val carrier = Carrier.generate(
      JsonObject(flattened(machine) + adjustments.machineSettings),
      processSettings,
      filaments.map { flattened(it.preset) },
      filaments.map { it.color.hex },
    )
    val layout = Json.parseToJsonElement(db.projectQueries.versionById(version.id).executeAsOne().layout_json).jsonObject
    val template = ZipIo.read(files.get(version.templateFile) ?: error("template ${version.templateFile} is missing from the file store"))

    var archive = JobFile.withCarrier(template, Json.encodeToString(JsonObject.serializer(), carrier).encodeToByteArray(), layout)
    // Purge volumes are calculated from the colours the way the slicer's own button does (D60).
    // The multiplier is whatever the imported file had: someone chose it for this model.
    val nozzleVolume = firstNumber(carrier["nozzle_volume"])?.toInt() ?: PurgeVolumes.DEFAULT_NOZZLE_MM3
    val multiplier = firstNumber(layout["flush_multiplier"])?.takeIf { it > 0 } ?: 1.0
    archive = JobFile.withPurge(archive, PurgeVolumes.matrix(filaments.map { it.color.hex }, nozzleVolume), multiplier)
    archive = JobFile.withPlateFilamentCount(archive, filaments.size)
    archive = JobFile.withEverySlot(archive, 1)
    val (withSlots, unmatched) = JobFile.withPartSlots(archive, job.parts.associate { PartRef(it.objectId, it.partId) to position.getValue(it.slotId) })
    check(unmatched.isEmpty()) { "the template no longer has parts $unmatched of plate '${job.name}'" }

    val (painted, warnings) = seams.paint(withSlots, project, job)

    return JobPackage(job.id, job.name, files.put(ZipIo.write(painted)), job.plateIndex, printer, machine, process, filaments, warnings, adjustments)
  }

  private fun flattened(ref: PresetRef): JsonObject =
    settings.presetVersion(ref.presetId, ref.version)?.flattened ?: error("preset ${ref.name} v${ref.version} is missing")

  private fun firstNumber(value: JsonElement?): Double? = when (value) {
    is JsonArray -> (value.firstOrNull() as? JsonPrimitive)?.doubleOrNull
    is JsonPrimitive -> value.doubleOrNull
    else -> null
  }
}
