package app.printdesk.engine

import app.printdesk.model.JobPackage
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.Xml
import app.printdesk.threemf.XmlElement
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * What a sliced file says of one plate. It is read from the file itself, where every slicer of this
 * family writes it and where the printer and its apps read it, and not from what the slicer prints
 * or leaves beside it, which differs between them.
 */
internal class SliceOutput(
  /** The whole print, with what the printer does before its first layer. */
  val seconds: Double,
  /** Grams by filament number, purging and the prime tower included. */
  val grams: Map<Int, Double>,
  /** The names of the objects that were sliced, one for each copy. */
  val objects: List<String>,
  val hasGcode: Boolean,
) {
  companion object {
    /** Null when [file] says nothing that can be read about plate [plateIndex]. */
    fun read(file: File, plateIndex: Int): SliceOutput? = try {
      ZipFile(file).use { zip ->
        val plates = zip.text(ThreeMfArchive.SLICE_INFO)?.let(Xml::parse)?.elements("plate").orEmpty()
        val plate = plates.firstOrNull { it.metadata("index") == plateIndex.toString() }
        plate?.metadata("prediction")?.toDoubleOrNull()?.let { seconds ->
          SliceOutput(
            seconds,
            plate.elements("filament").associate { (it.attributes["id"]?.toIntOrNull() ?: 0) to (it.attributes["used_g"]?.toDoubleOrNull() ?: 0.0) },
            plate.elements("object").filter { it.attributes["skipped"] != "true" }.map { it.attributes["name"].orEmpty() },
            (zip.getEntry("Metadata/plate_$plateIndex.gcode")?.size ?: 0) > 0,
          )
        }
      }
    } catch (_: Exception) {
      null
    }

    /**
     * The names of the objects plate [plateIndex] of a job file is to print, one for each copy.
     * Those switched off in the slicer are left out.
     */
    fun expectedObjects(jobFile: File, plateIndex: Int): List<String> = printed(jobFile, plateIndex).map { it.metadata("name").orEmpty() }

    /**
     * The numbers of the filaments that the parts of those objects are to print with. Parts that only
     * change others, such as a hole or a modifier, need not use any.
     */
    fun expectedFilaments(jobFile: File, plateIndex: Int): Set<Int> = printed(jobFile, plateIndex).flatMap { thing ->
      thing.elements("part").filter { it.attributes["subtype"] == "normal_part" }.mapNotNull { (it.metadata("extruder") ?: thing.metadata("extruder"))?.toIntOrNull() }
    }.toSet()

    private fun printed(jobFile: File, plateIndex: Int): List<XmlElement> = ZipFile(jobFile).use { zip ->
      val settings = Xml.parse(zip.text(ThreeMfArchive.MODEL_SETTINGS) ?: return emptyList())
      val plate = settings.elements("plate").firstOrNull { it.metadata("plater_id") == plateIndex.toString() } ?: return emptyList()
      val things = settings.elements("object").associateBy { it.attributes["id"] }
      // Each object's places on the plates, in order; an instance's number counts them.
      val model = zip.text(MODEL).orEmpty()
      val off = ITEM.findAll(model, model.lastIndexOf("<build").coerceAtLeast(0)).map { it.value }.groupBy { OBJECT_ID.find(it)?.groupValues?.get(1) }
        .mapValues { (_, items) -> items.map { PRINTABLE_OFF.containsMatchIn(it) } }
      plate.elements("model_instance").mapNotNull { instance ->
        val id = instance.metadata("object_id")
        val number = instance.metadata("instance_id")?.toIntOrNull() ?: 0
        things[id]?.takeUnless { off[id]?.getOrNull(number) == true }
      }
    }

    private const val MODEL = "3D/3dmodel.model"
    private val ITEM = Regex("<item\\s[^>]*>")
    private val OBJECT_ID = Regex("\\sobjectid=\"([^\"]*)\"")
    private val PRINTABLE_OFF = Regex("\\sprintable=\"(?:0|false)\"")

    private fun ZipFile.text(path: String): String? = getEntry(path)?.let { entry -> getInputStream(entry).use { it.readBytes().decodeToString() } }

    private fun XmlElement.metadata(key: String): String? = elements("metadata").firstOrNull { it.attributes["key"] == key }?.attributes?.get("value")
  }
}

/** The `result.json` a slicer leaves beside its output. Not every one does, nor on every system. */
internal class SliceReport private constructor(private val document: JsonObject) {
  val code: Int? get() = (document["return_code"] as? JsonPrimitive)?.intOrNull
  val error: String? get() = (document["error_string"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "Success." }

  private val plate get() = (document["sliced_plates"] as? JsonArray)?.firstOrNull() as? JsonObject
  val seconds: Double? get() = plate.number("total_predication")
  val grams: Double? get() = (plate?.get("filaments") as? JsonArray)?.sumOf { (it as? JsonObject).number("total_used_g") ?: 0.0 }

  private fun JsonObject?.number(key: String) = (this?.get(key) as? JsonPrimitive)?.doubleOrNull

  companion object {
    fun file(workDir: File) = File(workDir, "result.json")

    fun read(workDir: File): SliceReport? = try {
      file(workDir).takeIf { it.isFile }?.let { SliceReport(Json.parseToJsonElement(it.readText()).jsonObject) }
    } catch (_: Exception) {
      null
    }
  }
}

/**
 * Refuses a slice that is not what was asked for, though the slicer said it was done: one has been
 * seen to leave an object out and call that a success (D113).
 */
internal fun requireWhole(job: JobPackage, output: SliceOutput, expected: List<String>, filaments: Set<Int> = emptySet()) {
  if (!output.hasGcode) throw SliceFailed("${job.jobName} was sliced for ${job.printer.name}, but the sliced file has no G-code in it, so there is nothing to print.")
  if (output.objects.size < expected.size) {
    val left = output.objects.toMutableList()
    // Names can be written differently in the two files; then it is only known how many are gone.
    val missing = expected.filterNot { left.remove(it) }.takeIf { it.size == expected.size - output.objects.size }
    val what = missing?.joinToString(", ") ?: "${expected.size - output.objects.size} of its ${expected.size} objects"
    throw SliceFailed("${job.jobName} was sliced for ${job.printer.name} without $what. The slicer leaves out what does not fit on the plate. Check the plate in ${job.engine.label}.")
  }
  // Nothing that was left out on purpose may come back. Of a whole plate the slicer is taken at its word, as before.
  if (job.parts != null && output.objects.size > expected.size) {
    throw SliceFailed("${job.jobName} was sliced for ${job.printer.name} with ${output.objects.size} parts, where only ${expected.size} ${if (expected.size == 1) "was" else "were"} to be printed.")
  }
  if (output.grams.values.sum() <= 0.0) throw SliceFailed("${job.jobName} was sliced for ${job.printer.name}, but it uses no filament, so something is wrong with the slice.")
  // Each part is there, but some in the filament of another (D123).
  val unused = filaments - output.grams.keys
  if (unused.isNotEmpty()) {
    val what = job.filaments.filter { it.position in unused }.joinToString(", ") { "${it.slot} (${it.color.name})" }.ifEmpty { "filament ${unused.sorted().joinToString(", ")}" }
    throw SliceFailed("${job.jobName} was sliced for ${job.printer.name} without using $what, so parts of it would come out in the wrong color.")
  }
}

/**
 * Refuses to hand over a slice that prints with fewer filaments than its plate has, as those made before
 * D123 can: parts of it would come out in the wrong color. A file that says nothing of it is let through.
 */
fun SlicedJob.requireEveryFilament() {
  val used = SliceOutput.read(file, job.plateIndex)?.grams?.keys?.ifEmpty { null } ?: return
  val wanted = job.filaments.map { it.position }.toSet()
  if ((wanted - used).isNotEmpty()) {
    throw SliceChanged("This slice of ${job.jobName} uses ${used.size} ${if (used.size == 1) "filament" else "filaments"}, but the plate has parts in ${wanted.size}, so some would come out in the wrong color. Slice it again before sending it.")
  }
}

/** What to say where a slicer's two accounts of one slice differ by more than rounding. Null when they agree, or there is only one. */
internal fun disagreement(output: SliceOutput, report: SliceReport?): String? {
  fun apart(a: Double, b: Double?) = b != null && abs(a - b) > maxOf(1.0, a * 0.02)
  val times = apart(output.seconds, report?.seconds)
  val weights = apart(output.grams.values.sum(), report?.grams)
  return when {
    times && weights -> "the slicer gives two different times and weights for this slice"
    times -> "the slicer gives two different times for this slice"
    weights -> "the slicer gives two different weights for this slice"
    else -> null
  }
}

/** How much lighter than an earlier slice of the same plate, with the same presets, a slice can be. Colors change how much is purged, so it is a lot. */
private const val LEAST_OF_EARLIER = 1.0 / 3

/** Refuses a slice that weighs far less than [earlier], a slice of the same plate with the same presets, in whatever colors. [ifRight] is what to do when it is right after all. */
fun requireWeight(sliced: SlicedJob, earlier: Double?, ifRight: String = "clear the old slices and slice it again") {
  val grams = sliced.grams.sum()
  if (earlier != null && grams < earlier * LEAST_OF_EARLIER) {
    throw SliceTooLight(
      "${sliced.job.jobName} was sliced for ${sliced.job.printer.name} at ${grams.toInt()} g, where an earlier slice with the same presets took ${earlier.toInt()} g. " +
        "Something is probably missing from it. If it is right, $ifRight.",
    )
  }
}
