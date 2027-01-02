package app.printdesk.engine

import app.printdesk.model.JobPackage
import app.printdesk.model.PackageFilament
import java.io.File
import java.security.MessageDigest

/** One job, sliced and ready to send to a printer. */
data class SlicedJob(
  val job: JobPackage,
  /** The sliced file a printer accepts (a `.gcode.3mf`). */
  val file: File,
  /** The whole print, with what the printer does before its first layer. */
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

/** The sliced file is not, or no longer, what the plate should be printed from: something wrote over it, or it was sliced wrongly. The message says what to do. */
class SliceChanged(message: String) : Exception(message)

/** [name] with only what every program along the way takes in a file's name. */
fun safeFileName(name: String): String = name.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim()

/**
 * What a print's file is called (D107). A machine reports the name of the file it prints, so the
 * print's code is at the end, whole, whatever has to be cut from the names before it.
 */
fun printFileName(project: String, plate: String, code: String): String {
  fun clean(text: String, most: Int) = safeFileName(text).take(most).trim().ifEmpty { "print" }
  return "${clean(project, 60)} - ${clean(plate, 40)} $code$SLICED_SUFFIX"
}

const val SLICED_SUFFIX = ".gcode.3mf"

/** A hash of a file's bytes, or nothing when there is no such file. */
fun fingerprintOf(file: File): String {
  if (!file.isFile) return ""
  val digest = MessageDigest.getInstance("SHA-256")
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
