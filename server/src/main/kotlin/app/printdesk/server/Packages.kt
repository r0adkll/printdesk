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
import app.printdesk.model.PlatePart
import app.printdesk.model.PlateParts
import app.printdesk.model.Project
import app.printdesk.model.ProjectVersion
import app.printdesk.model.ResolveRequest
import app.printdesk.model.ResolvedJob
import app.printdesk.model.asPart
import app.printdesk.model.machineSettings
import app.printdesk.model.only
import app.printdesk.server.db.PrintdeskDb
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
  private val seams: Seams,
) {

  /** A package whose job file has yet to be made, which is most of the work. Until then [about] has none, and no warnings. */
  class Draft(val about: JobPackage, private val make: () -> Pair<ByteArray, List<String>>) {
    /** The package, with its file given to [keep], which answers the file's hash. */
    fun finish(keep: (ByteArray) -> String): JobPackage = make().let { (file, warnings) -> about.copy(file = keep(file), warnings = warnings) }
  }

  /** Null when the project's latest version has no job with that id. Refused when the job is not ready. Adjustments are at their defaults. */
  fun build(project: Project, jobId: String, request: ResolveRequest): JobPackage? = draft(project, jobId, request)?.finish(files::put)

  /** As [build], with the adjustments as [chosen], only the parts [asked] for, and its file still to be made. */
  fun draft(project: Project, jobId: String, request: ResolveRequest, chosen: Map<String, AdjustmentValue> = emptyMap(), asked: List<PlatePart>? = null): Draft? {
    val version = project.versions.last()
    val whole = version.jobs.firstOrNull { it.id == jobId } ?: return null
    val parts = whole.choose(asked)
    val job = whole.only(parts)
    val used = job.parts.map { it.slotId }.toSet()
    val resolution = options.resolve(project, request)
    val resolved = resolution.jobs.firstOrNull { it.jobId == jobId }?.let { found -> found.copy(filaments = found.filaments.filter { it.slotId in used }) }
      ?: throw InvalidException("these choices leave plate '${job.name}' out")
    val colors = resolution.slots.mapNotNull { slot -> slot.color?.let { slot.slotId to it } }.toMap()
    return draft(project, version, job, resolved, colors, resolution.problems + resolution.settingsProblems, chosen, parts)
  }

  /**
   * What a print of a job is sliced with: the version, plate and colors the job was made with (D105),
   * for the printer the print has now. The options and colorways the project has by now play no part.
   * Presets are today's, as tuning one is meant to reach what is sliced next. Refused, saying what,
   * when something it was made with is gone.
   */
  fun build(project: Project, made: PrintJob, print: JobPrint): JobPackage {
    val version = project.versions.firstOrNull { it.id == made.versionId } ?: throw InvalidException("the version of the project that job ${made.code} was made from no longer exists")
    val whole = version.jobs.firstOrNull { it.id == print.plateId } ?: throw InvalidException("plate '${print.plateName}' no longer exists in version ${made.versionNumber}")
    val plate = whole.only(print.parts)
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
    val resolved = settings.resolveJob(project.id, plate, version.slots, colors, print.printerId, print.engine, problems)
    return draft(project, version, plate, resolved, colors, problems, made.adjustments, print.parts).finish(files::put)
  }

  /** [job] is the plate with no more than [parts] has printed. */
  private fun draft(project: Project, version: ProjectVersion, job: Job, resolved: ResolvedJob, colors: Map<String, Color>, problems: List<String>, chosen: Map<String, AdjustmentValue>, parts: PlateParts?): Draft {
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
    val machineSettings = flattened(machine)
    val engine = resolved.engine
    val adjustments = Adjustments.settle(processSettings, machineSettings, engine, chosen)
    val about = JobPackage(job.id, job.name, "", job.plateIndex, printer, machine, process, filaments, emptyList(), adjustments, engine, parts)
    return Draft(about) {
      val layout = Json.parseToJsonElement(db.projectQueries.versionById(version.id).executeAsOne().layout_json).jsonObject
      val template = ZipIo.read(files.get(version.templateFile) ?: error("template ${version.templateFile} is missing from the file store"))
      val builder = JobFileBuilder.of(engine) ?: throw InvalidException("this server cannot make a file for ${engine.label}")
      val (withSlots, unmatched) = builder.build(
        JobFileParts(
          JobFile.withoutObjects(template, job.plateIndex, parts?.leftOut.orEmpty().mapNotNull { it.objectId }.toSet()), layout,
          machine = JsonObject(machineSettings + adjustments.machineSettings),
          process = processSettings,
          filaments = filaments.map { flattened(it.preset) },
          colors = filaments.map { it.color.hex },
          parts = job.parts.associate { PartRef(it.objectId, it.partId) to position.getValue(it.slotId) },
        ),
      )
      check(unmatched.isEmpty()) { "the template no longer has parts $unmatched of plate '${job.name}'" }

      val (painted, warnings) = seams.paint(withSlots, project, job)

      ZipIo.write(painted) to warnings
    }
  }

  private fun flattened(ref: PresetRef): JsonObject =
    settings.presetVersion(ref.presetId, ref.version)?.flattened ?: error("preset ${ref.name} v${ref.version} is missing")
}

/**
 * What [asked] for comes to on this plate (D125), or null when that is all of it. Refused when there is
 * none, or when the plate does not have one.
 */
internal fun Job.choose(asked: List<PlatePart>?): PlateParts? {
  if (asked == null) return null
  if (asked.isEmpty()) throw InvalidException("choose at least one part of plate '$name' to print, or leave the plate out")
  val all = objects.map { it.asPart }
  for (part in asked) if (all.none { it.isSameAs(part) }) {
    throw InvalidException("plate '$name' has no part${if (part.occurrence == 1) "" else " number ${part.occurrence}"} named '${part.name}'")
  }
  val (printed, leftOut) = all.partition { part -> asked.any { it.isSameAs(part) } }
  return if (leftOut.isEmpty()) null else PlateParts(printed, leftOut)
}

private fun PlatePart.isSameAs(other: PlatePart) = name == other.name && occurrence == other.occurrence
