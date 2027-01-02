package app.printdesk.server

import app.printdesk.engine.SlicedJob
import app.printdesk.model.JobPackage
import app.printdesk.model.SliceRecord
import app.printdesk.server.db.PrintdeskDb
import app.printdesk.server.db.Sliced_file
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.jvm.javaio.toInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A sliced file that was found or made, and what it came to. */
class KeptSlice(val fingerprint: String, val seconds: Long, val grams: List<Double>, val madeAt: Long)

/**
 * The sliced files the server has (D115). Unlike those in the [FileStore] they are large and do not
 * stay: they go with their job, or [KEPT_FOR] after it is over. So they are only ever streamed, and
 * lie in a folder of their own. What is done to them and to the prints that use them happens under
 * one lock, that of [printJobs].
 */
class SlicedFiles(
  private val root: File,
  private val db: PrintdeskDb,
  private val printJobs: PrintJobs,
  private val clock: () -> Long,
  /** Told of each job, with its project, that no longer has a file it had. */
  private val lost: (jobId: String, projectId: String) -> Unit = { _, _ -> },
) {
  private val q get() = db.slicedFileQueries
  private val json = Json { ignoreUnknownKeys = true }

  @Serializable
  private data class Made(val job: JobPackage, val rearranged: Boolean, val seconds: Long, val grams: List<Double>)

  /** Where a file with this fingerprint is, or null when there is none. It can be read to its end even if it is deleted meanwhile. */
  fun find(fingerprint: String): File? = q.byFingerprint(fingerprint).executeAsOneOrNull()?.let(::fileOf)

  /** What a file was made from; null for one that a desktop sent. */
  fun record(fingerprint: String): SliceRecord? = q.byFingerprint(fingerprint).executeAsOneOrNull()?.let(::made)?.let { SliceRecord(it.job, it.rearranged) }

  /** The newest slice of exactly the same [key], made at [since] or later. */
  fun earlier(key: String, since: Long): KeptSlice? {
    val row = q.byKey(key, since).executeAsOneOrNull()?.takeIf { fileOf(it) != null } ?: return null
    return made(row)?.let { KeptSlice(row.fingerprint, it.seconds, it.grams, row.created_at) }
  }

  /** What those slices were made from that have this [weighing], the newest first. */
  fun madeLike(weighing: String): List<JobPackage> = q.byWeighing(weighing).executeAsList().mapNotNull { made(it)?.job }

  /** What the last slice with this [weighing] weighed. */
  fun lastWeight(weighing: String): Double? = q.lastWeight(weighing).executeAsOneOrNull()

  /** Takes over the file of [sliced], moving it. */
  fun take(sliced: SlicedJob, key: String, weighing: String): KeptSlice {
    val digests = Digests()
    sliced.file.inputStream().use { it.copyTo(digests) }
    val made = Made(sliced.job, sliced.rearranged, sliced.printSeconds, sliced.grams)
    val now = clock()
    keep(sliced.file, digests, key, weighing, made, now)
    return KeptSlice(digests.fingerprint, made.seconds, made.grams, now)
  }

  /** Takes a file that a desktop sliced. Refused when it is not the one with this [fingerprint], or is too large. */
  suspend fun receive(fingerprint: String, from: ByteReadChannel) {
    if (find(fingerprint) != null) return
    root.mkdirs()
    val temp = File.createTempFile("incoming", PART, root)
    try {
      val digests = Digests()
      runInterruptible(Dispatchers.IO) { temp.outputStream().use { out -> from.toInputStream().copyAtMost(MAX_BYTES, out, digests) } }
      if (digests.fingerprint != fingerprint) throw InvalidException("this is not the file the print was sliced to: its content is another")
      keep(temp, digests, null, null, null, clock())
    } finally {
      temp.delete()
    }
  }

  private fun InputStream.copyAtMost(most: Long, vararg to: OutputStream) {
    val buffer = ByteArray(1 shl 16)
    var total = 0L
    while (true) {
      val read = read(buffer)
      if (read < 0) return
      total += read
      if (total > most) throw InvalidException("a sliced file can be at most ${most shr 20} MB")
      to.forEach { it.write(buffer, 0, read) }
    }
  }

  private fun keep(file: File, digests: Digests, key: String?, weighing: String?, made: Made?, now: Long) {
    val target = pathFor(digests.fingerprint)
    target.parentFile.mkdirs()
    // Beside its place first: the scratch folder can be on another disk, and then moving is copying.
    val near = if (file.parentFile == root) file else File.createTempFile("incoming", PART, root).also { Files.move(file.toPath(), it.toPath(), StandardCopyOption.REPLACE_EXISTING) }
    try {
      printJobs.saving {
        Files.move(near.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        q.insert(digests.fingerprint, target.length(), digests.md5, now, key, weighing, made?.grams?.sum(), made?.let { json.encodeToString(Made.serializer(), it) })
      }
    } finally {
      near.delete()
    }
  }

  /** Deletes those of these files that no print has any more. */
  fun deleteUnused(fingerprints: Collection<String>) {
    if (fingerprints.isNotEmpty()) printJobs.saving { fingerprints.filter { !q.isUsed(it).executeAsOne() }.forEach(::delete) }
  }

  /** Deletes the files of jobs that were over [KEPT_FOR] ago, and those no print has had for a day. Answers how many went. */
  fun sweep(): Int {
    val now = clock()
    val (gone, jobs) = printJobs.saving {
      val gone = q.outdated(finishedBefore = now - KEPT_FOR.toMillis(), unusedBefore = now - UNUSED_FOR.toMillis()).executeAsList()
      val jobs = gone.flatMap { q.jobsWith(it).executeAsList() }.distinct()
      gone.forEach(::delete)
      gone.size to jobs
    }
    jobs.forEach { lost(it.id, it.project_id) }
    return gone
  }

  /** Puts right what a crash or a restored database left: files nothing is known of, and what is known of files that are not there. */
  fun reconcile() = printJobs.saving {
    val known = q.all().executeAsList().toSet()
    known.filter { !pathFor(it).isFile }.forEach(::delete)
    root.walkBottomUp().filter { it.isFile && it != pathFor(it.parentFile.name + it.name).takeIf { _ -> it.parentFile.name + it.name in known } }.forEach { it.delete() }
  }

  private fun delete(fingerprint: String) {
    q.delete(fingerprint)
    pathFor(fingerprint).delete()
  }

  private fun fileOf(row: Sliced_file): File? = pathFor(row.fingerprint).takeIf { it.isFile }

  private fun made(row: Sliced_file): Made? = made(row.record_json)

  private fun made(record: String?): Made? = record?.let { text -> runCatching { json.decodeFromString(Made.serializer(), text) }.getOrNull() }

  private fun pathFor(fingerprint: String) = File(root, "${fingerprint.take(2)}/${fingerprint.drop(2)}")

  /** Both hashes of what is written to it. */
  private class Digests : OutputStream() {
    private val sha256 = MessageDigest.getInstance("SHA-256")
    private val md5sum = MessageDigest.getInstance("MD5")
    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
    override fun write(bytes: ByteArray, from: Int, count: Int) {
      sha256.update(bytes, from, count)
      md5sum.update(bytes, from, count)
    }
    val fingerprint by lazy { sha256.digest().hex() }
    val md5 by lazy { md5sum.digest().hex() }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
  }

  companion object {
    /** How long a job's files stay once it is over. */
    val KEPT_FOR: Duration = Duration.ofDays(30)

    /** A file is without a print for a moment after it is made, and longer while a print is moved to another printer and back. */
    private val UNUSED_FOR: Duration = Duration.ofDays(1)
    private const val MAX_BYTES = 512L shl 20
    private const val PART = ".part"
  }
}
