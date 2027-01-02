package app.printdesk.desktop

import app.printdesk.engine.SLICED_SUFFIX
import app.printdesk.engine.SliceChanged
import app.printdesk.engine.SlicedJob
import app.printdesk.engine.isIntact
import app.printdesk.engine.printFileName
import app.printdesk.engine.requireIntact
import app.printdesk.engine.sha256
import app.printdesk.model.JobPackage
import app.printdesk.model.JobPrint
import app.printdesk.model.PrintJob
import app.printdesk.model.SliceRecord
import app.printdesk.model.plateForFile
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The prints' sliced files on this computer, for one server: each print has a copy of its slice
 * under its own name, and a small index says which file is whose (D107). It also keeps which prints
 * this computer slices, so that two desktops of one server do not both do it.
 */
class PrintFiles(private val workRoot: File, server: String) {
  private val folder = File(workRoot, "prints/${sha256(server).take(16)}")
  private val file = File(folder, "index.json")
  private val json = Json { ignoreUnknownKeys = true }

  @Serializable
  private data class Index(val files: Map<String, Entry> = emptyMap(), val claimed: Map<String, String> = emptyMap())

  @Serializable
  private data class Entry(
    val jobId: String, val name: String, val fingerprint: String,
    /** The name of the folder the shared slice is in. */
    val source: String,
    val job: JobPackage, val seconds: Long, val grams: List<Double>, val rearranged: Boolean,
  )

  private var index: Index = try {
    json.decodeFromString(Index.serializer(), file.readText())
  } catch (_: Exception) {
    Index()
  }

  private fun save(changed: Index) {
    if (changed == index) return
    index = changed
    try {
      folder.mkdirs()
      val fresh = File(folder, "index.json.new").apply { writeText(json.encodeToString(Index.serializer(), changed)) }
      Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } catch (_: IOException) {
      // It costs slicing again after the next launch, and the next change tries again.
    }
  }

  /** The print's slice, when this computer has the file of the very slice the server knows of. */
  @Synchronized
  fun of(print: JobPrint): SlicedJob? {
    val entry = index.files[print.code]?.takeIf { it.fingerprint == print.slice?.fingerprint } ?: return null
    val named = File(folder, entry.name).takeIf { it.isFile } ?: return null
    return SlicedJob(entry.job, named, entry.seconds, entry.grams, entry.rearranged, reused = true, fingerprint = entry.fingerprint)
  }

  /** Whether this computer once had the print's file, be it gone or not. */
  @Synchronized
  fun knew(print: JobPrint): Boolean = index.files[print.code]?.let { it.fingerprint == print.slice?.fingerprint } ?: false

  /**
   * Gives a print its own file, named for it. A copy and not a link, so that a program that writes
   * over one spoils no other copy's. Throws [SliceChanged] when the copy is not the slice.
   */
  fun add(job: PrintJob, print: JobPrint, sliced: SlicedJob): SlicedJob = add(job, print, sliced, sliced.file.parentFile.name)

  /**
   * Gives a print its own file of the slice the server has of it (D115). One that another copy of the
   * plate has here is used when it is still whole; otherwise it is fetched with [download], which
   * writes to the file it is given, and [record] says what it was made from.
   */
  fun fetch(job: PrintJob, print: JobPrint, record: () -> SliceRecord, download: (File) -> Unit): SlicedJob {
    val slice = print.slice ?: throw IllegalStateException("${print.plateName} is not sliced")
    synchronized(this) { index.files.values.filter { it.fingerprint == slice.fingerprint && it.name != index.files[print.code]?.name } }.forEach { entry ->
      val there = SlicedJob(entry.job, File(folder, entry.name), entry.seconds, entry.grams, entry.rearranged, reused = true, fingerprint = entry.fingerprint)
      if (there.file.isFile && there.isIntact()) return add(job, print, there, entry.source)
    }
    val incoming = File(workRoot, INCOMING).apply { mkdirs() }
    val file = File.createTempFile("slice", SLICED_SUFFIX, incoming)
    try {
      download(file)
      val from = record()
      val sliced = SlicedJob(from.job, file, slice.seconds, slice.filamentGrams, from.rearranged, reused = false, fingerprint = slice.fingerprint)
      if (!sliced.isIntact()) throw IOException("The sliced file of ${print.plateName} did not arrive whole. Try again.")
      return add(job, print, sliced, INCOMING)
    } finally {
      file.delete()
    }
  }

  private fun add(job: PrintJob, print: JobPrint, sliced: SlicedJob, source: String): SlicedJob {
    folder.mkdirs()
    synchronized(this) { index.files[print.code] }?.let { File(folder, it.name).delete() }
    val named = File(folder, printFileName(job.projectName, print.plateForFile(), print.code))
    named.delete()
    // Outside the lock: a screen that asks for another print's file must not wait for this one's.
    Files.copy(sliced.file.toPath(), named.toPath())
    named.setReadOnly()
    val made = sliced.copy(file = named)
    made.requireIntact()
    val entry = Entry(job.id, named.name, sliced.fingerprint, source, sliced.job, sliced.printSeconds, sliced.grams, sliced.rearranged)
    synchronized(this) { save(index.copy(files = index.files + (print.code to entry))) }
    return made
  }

  /** Makes this computer the one that slices these prints of job [jobId], now and when they are to be sliced again. */
  @Synchronized
  fun claim(jobId: String, prints: Collection<JobPrint>) = save(index.copy(claimed = index.claimed + prints.map { it.id to jobId }))

  @Synchronized
  fun isClaimed(print: JobPrint): Boolean = print.id in index.claimed

  /** Has the next slice of these prints made anew, by forgetting the shared ones they came from. */
  @Synchronized
  fun forgetSlices(prints: Collection<JobPrint>) {
    for (print in prints) index.files[print.code]?.let { forgetSlice(File(workRoot, it.source)) }
  }

  /** Deletes a job's named files, and what is known of its prints. The shared slices stay until old ones are cleared. */
  @Synchronized
  fun forgetJob(jobId: String) {
    val (gone, kept) = index.files.entries.partition { it.value.jobId == jobId }
    gone.forEach { File(folder, it.value.name).delete() }
    save(Index(kept.associate { it.key to it.value }, index.claimed.filterValues { it != jobId }))
  }

  /** The files no job in [active] uses: earlier slices, and the named files of jobs that are over. */
  @Synchronized
  fun old(active: Set<String>): SliceUsage {
    val (slices, named) = unused(active)
    return sliceUsage(workRoot, slices) + SliceUsage(named.size, named.sumOf { it.length() })
  }

  /** Deletes what [old] counts. Answers what went. */
  @Synchronized
  fun clearOld(active: Set<String>): SliceUsage {
    val (slices, named) = unused(active)
    val gone = clearSlices(workRoot, slices) + SliceUsage(named.size, named.sumOf { it.length() })
    named.forEach { it.delete() }
    save(index.copy(files = index.files.filterValues { it.jobId in active }))
    return gone
  }

  /** The shared slices to keep, and the named files not to. */
  private fun unused(active: Set<String>): Pair<List<File>, List<File>> {
    val used = index.files.values.filter { it.jobId in active }
    val names = used.map { it.name }.toSet()
    return used.map { File(File(workRoot, it.source), it.name) } to folder.listFiles().orEmpty().filter { it.name.endsWith(SLICED_SUFFIX) && it.name !in names }
  }
}

/** Where files from the server arrive, under the work folder. */
private const val INCOMING = "incoming"

private operator fun SliceUsage.plus(other: SliceUsage) = SliceUsage(folders + other.folders, bytes + other.bytes)
