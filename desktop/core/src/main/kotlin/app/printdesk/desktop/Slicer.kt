package app.printdesk.desktop

import app.printdesk.model.JobPackage
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/** One job, sliced and ready to send to a printer. */
data class SlicedJob(
  val job: JobPackage,
  /** The sliced file a printer accepts (a `.gcode.3mf`). */
  val file: File,
  val printSeconds: Long,
  /** Grams of each filament, in the package's filament order. */
  val grams: List<Double>,
  /** True when the plate did not fit as laid out and the slicer placed the parts again. */
  val rearranged: Boolean,
  /** True when this is an earlier slice of exactly the same job, found on disk instead of sliced again. */
  val reused: Boolean = false,
)

class SliceFailed(message: String) : Exception(message)

/** Turns a job package into a sliced file. One implementation per slicer (D5). */
fun interface SlicerEngine {
  fun slice(job: JobPackage, api: PrintdeskApi, workDir: File): SlicedJob

  /** Changes when the slicer itself does, so that slices made by an older one are not reused. */
  val identity: String get() = ""
}

/** Runs a program and waits for it. Returns its exit code. Replaced in tests. */
fun interface ProcessRunner {
  fun run(command: List<String>, log: File): Int
}

/**
 * Slices with Bambu Studio's command line. The job file carries a full settings document, and
 * every setting that matters is loaded on top from the package's presets (D45, D50).
 */
class BambuStudioCli(
  private val binary: File = File("/Applications/BambuStudio.app/Contents/MacOS/BambuStudio"),
  private val runner: ProcessRunner = ProcessRunner { command, log ->
    ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log).start().waitFor()
  },
) : SlicerEngine {
  override val identity: String get() = "bambu-studio ${binary.length()} ${binary.lastModified()}"

  override fun slice(job: JobPackage, api: PrintdeskApi, workDir: File): SlicedJob {
    workDir.mkdirs()
    val input = File(workDir, "job.3mf").apply { writeBytes(api.file(job.file)) }
    fun preset(name: String, ref: app.printdesk.model.PresetRef) =
      File(workDir, name).apply { writeText(Json.encodeToString(JsonObject.serializer(), api.flattenedPreset(ref))) }
    val machine = preset("machine.json", job.machine)
    val process = preset("process.json", job.process)
    val filaments = job.filaments.sortedBy { it.position }.map { preset("filament${it.position}.json", it.preset) }
    val output = File(workDir, "${safeName(job.jobName)}.gcode.3mf")

    fun attempt(arrange: Boolean): String? {
      File(workDir, "result.json").delete()
      output.delete()
      val command = buildList {
        add(binary.path)
        add("--slice"); add(job.plateIndex.toString())
        if (arrange) { add("--arrange"); add("1") }
        add("--load-settings"); add("${machine.path};${process.path}")
        add("--load-filaments"); add(filaments.joinToString(";") { it.path })
        add("--export-3mf"); add(output.name)
        add("--outputdir"); add(workDir.path)
        add(input.path)
      }
      val exit = runner.run(command, File(workDir, if (arrange) "slicer-arranged.log" else "slicer.log"))
      val result = readResult(workDir)
      val code = (result?.get("return_code") as? JsonPrimitive)?.intOrNull ?: exit
      if (code == 0 && output.isFile) return null
      return (result?.get("error_string") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "Success." }
        ?: "the slicer stopped with code $exit and wrote no result"
    }

    // A plate laid out for one printer does not always fit another. The layout the file came with
    // is tried first, because someone chose it; only if that fails is the slicer asked to place
    // the parts itself.
    var rearranged = false
    val firstError = attempt(arrange = false)
    if (firstError != null) {
      val secondError = attempt(arrange = true)
      if (secondError != null) throw SliceFailed("${job.jobName} could not be sliced for ${job.printer.name}: $firstError")
      rearranged = true
    }

    val plate = (readResult(workDir)?.get("sliced_plates") as? JsonArray)?.firstOrNull()?.jsonObject
      ?: throw SliceFailed("${job.jobName} was sliced but the slicer's result could not be read")
    val seconds = (plate["main_predication"] as? JsonPrimitive)?.doubleOrNull
      ?: (plate["feature_type_times"] as? JsonObject)?.values?.sumOf { (it as? JsonPrimitive)?.doubleOrNull ?: 0.0 }
      ?: 0.0
    val used = (plate["filaments"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
      .associate { ((it["id"] as? JsonPrimitive)?.intOrNull ?: 0) to ((it["total_used_g"] as? JsonPrimitive)?.doubleOrNull ?: 0.0) }
    return SlicedJob(job, output, seconds.toLong(), job.filaments.sortedBy { it.position }.map { used[it.position] ?: 0.0 }, rearranged)
  }

  private fun readResult(workDir: File): JsonObject? = try {
    File(workDir, "result.json").takeIf { it.isFile }?.let { Json.parseToJsonElement(it.readText()).jsonObject }
  } catch (e: Exception) {
    null
  }

  private fun safeName(name: String) = name.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().ifEmpty { "job" }
}
