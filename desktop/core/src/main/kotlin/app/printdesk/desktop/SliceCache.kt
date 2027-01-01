package app.printdesk.desktop

import app.printdesk.engine.SlicerEngine
import app.printdesk.model.JobSeam
import app.printdesk.model.PresetRef
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** How much room earlier slices take: how many job folders, and their size. */
data class SliceUsage(val folders: Int, val bytes: Long)

// A job's folder is named by its file's hash and its printer (see Dispatcher); nothing else under the work folder is touched.
private val SLICE_FOLDER = Regex("[0-9a-f]{16}-.{1,8}")

private fun old(workRoot: File, keep: Collection<File>): List<File> {
  val kept = keep.mapNotNull { it.parentFile?.absoluteFile }.toSet()
  return workRoot.listFiles().orEmpty().filter { it.isDirectory && SLICE_FOLDER.matches(it.name) && it.absoluteFile !in kept }
}

/** The earlier slices under [workRoot], leaving out the folders of the files in [keep]. */
fun sliceUsage(workRoot: File, keep: Collection<File> = emptyList()): SliceUsage =
  old(workRoot, keep).let { folders -> SliceUsage(folders.size, folders.sumOf { folder -> folder.walkBottomUp().filter { it.isFile }.sumOf { it.length() } }) }

/** Deletes the earlier slices under [workRoot], except the folders of the files in [keep]. Answers what went. */
fun clearSlices(workRoot: File, keep: Collection<File> = emptyList()): SliceUsage {
  val gone = sliceUsage(workRoot, keep)
  old(workRoot, keep).forEach { it.deleteRecursively() }
  return gone
}

/** Has the slice in folder [dir] made anew the next time it is needed. */
internal fun forgetSlice(dir: File) {
  File(dir, RECORD).delete()
}

internal fun sha256(text: String): String =
  java.security.MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }

/** What an earlier slice came to. */
data class SliceNumbers(val seconds: Long, val grams: Double)

/** A filament as far as it bears on a slice. */
data class InputFilament(val slot: String, val hex: String, val preset: PresetRef)

/**
 * A name for everything a slice of a plate is made from that is known before its job file is built,
 * so that an earlier slice's time and weight can be told while a job is still being put together.
 * [adjusted] is what adjustments set over the presets. It decides nothing about reuse: that goes by the built file (see [Dispatcher]).
 */
fun sliceInputs(plateId: String, printerId: String, machine: PresetRef, process: PresetRef, filaments: List<InputFilament>, seams: List<JobSeam>, slicer: SlicerEngine, adjusted: JsonObject = JsonObject(emptyMap())): String =
  sha256((listOf(plateId, printerId, machine, process) + filaments.sortedBy { it.slot } + seams.sortedBy { "$it" } + slicer.identity + listOfNotNull(adjusted.takeIf { it.isNotEmpty() })).joinToString("\n"))

/** The grams of the newest slice on disk with this [weighing] (see [Dispatcher]), or null when there is none. */
internal fun earlierWeight(workRoot: File, weighing: String): Double? =
  old(workRoot, emptyList()).map { File(it, RECORD) }.sortedByDescending { it.lastModified() }.firstNotNullOfOrNull { file ->
    try {
      val record = Json.parseToJsonElement(file.readText()).jsonObject
      if (record["weighing"]?.jsonPrimitive?.content == weighing) record.getValue("grams").jsonArray.sumOf { it.jsonPrimitive.double } else null
    } catch (_: Exception) {
      null
    }
  }

/** The slices on disk made from any of [inputs], by those. */
fun earlierSlices(workRoot: File, inputs: Set<String>): Map<String, SliceNumbers> =
  if (inputs.isEmpty()) emptyMap() else old(workRoot, emptyList()).mapNotNull { folder ->
    try {
      val record = Json.parseToJsonElement(File(folder, RECORD).readText()).jsonObject
      val from = record["inputs"]?.jsonPrimitive?.content?.takeIf { it in inputs } ?: return@mapNotNull null
      from to SliceNumbers(record.getValue("printSeconds").jsonPrimitive.long, record.getValue("grams").jsonArray.sumOf { it.jsonPrimitive.double })
    } catch (_: Exception) {
      null // Not finished, or not one of ours to read.
    }
  }.toMap()
