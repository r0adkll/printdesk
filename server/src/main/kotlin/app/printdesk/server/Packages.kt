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

  /** Null when the project's latest version has no job with that id. Refused when the job is not ready. */
  fun build(project: Project, jobId: String, request: ResolveRequest): JobPackage? {
    val version = project.versions.last()
    val job = version.jobs.firstOrNull { it.id == jobId } ?: return null
    val resolution = options.resolve(project, request)
    val resolved = resolution.jobs.firstOrNull { it.jobId == jobId }
      ?: throw InvalidException("these choices leave plate '${job.name}' out")
    val slotColors = resolution.slots.associateBy { it.slotId }

    val printer = resolved.printer
    val machine = resolved.machine
    val process = resolved.process
    val complete = printer != null && machine != null && process != null &&
      resolved.filaments.all { it.preset != null && slotColors[it.slotId]?.color != null }
    if (!complete) {
      val reasons = (resolution.problems + resolution.settingsProblems).ifEmpty { listOf("its settings are incomplete") }
      throw InvalidException("plate '${job.name}' is not ready: ${reasons.joinToString("; ")}")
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

    return JobPackage(job.id, job.name, files.put(ZipIo.write(painted)), job.plateIndex, printer, machine, process, filaments, warnings)
  }

  private fun flattened(ref: PresetRef): JsonObject =
    settings.presetVersion(ref.presetId, ref.version)?.flattened ?: error("preset ${ref.name} v${ref.version} is missing")

  private fun firstNumber(value: JsonElement?): Double? = when (value) {
    is JsonArray -> (value.firstOrNull() as? JsonPrimitive)?.doubleOrNull
    is JsonPrimitive -> value.doubleOrNull
    else -> null
  }
}
