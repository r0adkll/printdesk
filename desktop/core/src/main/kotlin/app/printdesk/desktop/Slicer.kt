package app.printdesk.desktop

import app.printdesk.model.JobPackage
import app.printdesk.model.PackageFilament
import app.printdesk.model.machineSettings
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
  /** A hash of [file] as it was sliced; empty when none was taken. See [requireIntact]. */
  val fingerprint: String = "",
) {
  /** What to load, in the printer's order, each with its grams. They are paired up before sorting, since [grams] is in the package's order. */
  fun toLoad(): List<Pair<PackageFilament, Double>> =
    job.filaments.mapIndexed { index, filament -> filament to grams.getOrElse(index) { 0.0 } }.sortedBy { it.first.position }
}

/** The sliced file is no longer what was sliced: something wrote over it since. The message says what to do. */
class SliceChanged(message: String) : Exception(message)

/** [name] with only what every program along the way takes in a file's name. */
internal fun safeFileName(name: String): String = name.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim()

internal fun sha256(text: String): String =
  java.security.MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }

/** A hash of a file's bytes, or nothing when there is no such file. */
fun fingerprintOf(file: File): String {
  if (!file.isFile) return ""
  val digest = java.security.MessageDigest.getInstance("SHA-256")
  file.inputStream().use { input ->
    val buffer = ByteArray(1 shl 16)
    while (true) { val read = input.read(buffer); if (read < 0) break; digest.update(buffer, 0, read) }
  }
  return digest.digest().joinToString("") { "%02x".format(it) }
}

/** True while the sliced file is still byte for byte what the slicer wrote. */
fun SlicedJob.isIntact(): Boolean = fingerprint.isEmpty() || fingerprintOf(file) == fingerprint

/**
 * Refuses to go on with a sliced file that has changed since it was sliced (D87). Opening one in
 * Bambu Studio and saving writes a project over it, with no G-code and other settings; that must
 * never reach a printer as if it were the slice.
 */
fun SlicedJob.requireIntact() {
  if (!isIntact()) throw SliceChanged("${file.name} was changed after it was sliced, so it is no longer the slice. Slice ${job.jobName} again before sending it.")
}

class SliceFailed(message: String) : Exception(message)

/** Turns a job package into a sliced file. One implementation per slicer (D5). */
fun interface SlicerEngine {
  fun slice(job: JobPackage, api: PrintdeskApi, workDir: File): SlicedJob

  /** Changes when the slicer itself does, so that slices made by an older one are not reused. */
  val identity: String get() = ""
}

/** The setting in which a preset file tells the slicer which of its settings differ from the slicer's own preset. */
private const val DIFFERENCES = "different_settings_to_system"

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
  // The number goes up when what is handed to the slicer changes, so that slices made the old way are not reused.
  override val identity: String get() = "bambu-studio ${binary.length()} ${binary.lastModified()} handoff-2"

  override fun slice(job: JobPackage, api: PrintdeskApi, workDir: File): SlicedJob {
    workDir.mkdirs()
    val input = File(workDir, "job.3mf").apply { writeBytes(api.file(job.file)) }
    // Each preset is written with everything it inherits filled in, so the slicer needs nothing
    // else to slice with it. But the sliced file also says which settings differ from the slicer's
    // own presets, and the slicer takes that only from a note in the files it is given. Without
    // it, opening the sliced file in the slicer shows the parent presets' values under the
    // owner's presets' names, though the G-code was made with the right ones (D86).
    fun differences(ref: app.printdesk.model.PresetRef) = api.ownSettings(ref).joinToString(";")
    fun preset(name: String, ref: app.printdesk.model.PresetRef, differences: List<String>? = null, adjusted: JsonObject = JsonObject(emptyMap())): File {
      val settings = api.flattenedPreset(ref).let { if (adjusted.isEmpty()) it else JsonObject(it + adjusted) }
      val noted = if (differences == null || differences.all { it.isEmpty() }) settings else JsonObject(settings + (DIFFERENCES to JsonArray(differences.map(::JsonPrimitive))))
      return File(workDir, name).apply { writeText(Json.encodeToString(JsonObject.serializer(), noted)) }
    }
    val inOrder = job.filaments.sortedBy { it.position }
    val ofFilaments = inOrder.map { differences(it.preset) }
    // What the package's adjustments set is laid over the printer's preset (D112). No note goes with
    // it, since the slicer never keeps a printer's differences (below); its window does not show these settings.
    val machine = preset("machine.json", job.machine, adjusted = job.adjustments.machineSettings)
    // The process file's note is taken whole, for every preset of the run in the sliced file's
    // order: the process, each filament, then the printer, whose differences the slicer never keeps.
    val process = preset("process.json", job.process, listOf(differences(job.process)) + ofFilaments + "")
    val filaments = inOrder.mapIndexed { index, it -> preset("filament${it.position}.json", it.preset, listOf(ofFilaments[index])) }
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

  private fun safeName(name: String) = safeFileName(name).ifEmpty { "plate" }
}
