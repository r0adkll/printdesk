package app.printdesk.engine

import app.printdesk.model.JobPackage
import app.printdesk.model.PresetRef
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** What a slicer does about a plate that does not fit its printer as it is laid out. */
enum class Arranging {
  /** It can place the parts again, and is asked to once the layout the plate came with has failed. */
  ON_FAILURE,

  /** It cannot be trusted to, so the plate fails and says so. */
  UNSUPPORTED,
}

/** The preset files a slicer is run with. [filaments] are in the order of the job file's. */
class PresetFiles(val machine: File, val process: File, val filaments: List<File>)

/**
 * What the slicers descended from Bambu Studio have in common: how they are run, and what is made of
 * what they leave. Each says what is its own: the presets as it wants them, its flags, whether it can
 * arrange, and how it tells of an error.
 */
abstract class CommandLineSlicer(protected val install: SlicerInstall, private val runner: ProcessRunner) : SlicerEngine {
  /** What [identity] begins with, and what it ends with: that changes when what is handed to the slicer does, so that slices made the old way are not reused. Last for D123: before it, parts could be sliced in the wrong filament. */
  protected abstract val program: String
  protected abstract val handoff: String
  protected abstract val arranging: Arranging

  final override val identity: String get() = "$program ${install.version ?: "${install.binary.length()} ${install.binary.lastModified()}"} $handoff"

  /** Writes the package's presets in [workDir] as this slicer wants them. */
  protected abstract fun writePresets(job: JobPackage, source: SliceSource, workDir: File): PresetFiles

  /** Options that come before all others. */
  protected open fun options(workDir: File): List<String> = emptyList()

  /** What went wrong in a run that gave no sliced file, in words for a person. */
  protected abstract fun reason(exit: Int, error: String?, log: File): String

  /** What to add to [reason], for the person whose plate it is. */
  protected open fun advice(exit: Int, job: JobPackage): String = ""

  /** Called when the slicer has run for the last time, whether or not it made anything. */
  protected open fun finished(workDir: File) {}

  final override fun slice(job: JobPackage, source: SliceSource, workDir: File): SlicedJob {
    workDir.mkdirs()
    val input = File(workDir, "job.3mf").apply { writeBytes(source.file(job.file)) }
    val presets = writePresets(job, source, workDir)
    val output = File(workDir, "${safeFileName(job.jobName).ifEmpty { "plate" }}.gcode.3mf")

    /** Null when it worked, and else why not. */
    fun attempt(arrange: Boolean): String? {
      SliceReport.file(workDir).delete()
      output.delete()
      val command = buildList {
        add(install.binary.path)
        addAll(options(workDir))
        add("--slice"); add(job.plateIndex.toString())
        if (arrange) { add("--arrange"); add("1") }
        add("--load-settings"); add("${presets.machine.path};${presets.process.path}")
        add("--load-filaments"); add(presets.filaments.joinToString(";") { it.path })
        add("--export-3mf"); add(output.name)
        add("--outputdir"); add(workDir.path)
        add(input.path)
      }
      val log = File(workDir, if (arrange) "slicer-arranged.log" else "slicer.log")
      val exit = runner.run(command, log)
      val report = SliceReport.read(workDir)
      val code = report?.code ?: exit
      return if (code == 0 && output.isFile) null else reason(exit, report?.error, log) + advice(exit, job)
    }

    // A plate laid out for one printer does not always fit another. The layout the file came with
    // is tried first, because someone chose it; only if that fails is the slicer asked to place
    // the parts itself.
    val (error, rearranged) = try {
      val error = attempt(arrange = false)
      error to (error != null && arranging == Arranging.ON_FAILURE && attempt(arrange = true) == null)
    } finally {
      finished(workDir)
    }
    if (error != null && !rearranged) throw SliceFailed("${job.jobName} could not be sliced for ${job.printer.name}: $error")

    val made = SliceOutput.read(output, job.plateIndex) ?: throw SliceFailed("${job.jobName} was sliced but the slicer's result could not be read")
    requireWhole(job, made, SliceOutput.expectedObjects(input, job.plateIndex), SliceOutput.expectedFilaments(input, job.plateIndex))
    val said = disagreement(made, SliceReport.read(workDir))
    return SlicedJob(
      if (said == null) job else job.copy(warnings = job.warnings + said),
      output, made.seconds.toLong(), job.filaments.sortedBy { it.position }.map { made.grams[it.position] ?: 0.0 }, rearranged,
    )
  }

  /** Writes one preset file: the preset with everything it inherits filled in, and [change] made to it. */
  protected fun write(file: File, source: SliceSource, ref: PresetRef, change: (JsonObject) -> JsonObject = { it }): File = write(file, change(source.flattenedPreset(ref)))

  protected fun write(file: File, settings: JsonObject): File = file.apply { writeText(Json.encodeToString(JsonObject.serializer(), settings)) }
}
