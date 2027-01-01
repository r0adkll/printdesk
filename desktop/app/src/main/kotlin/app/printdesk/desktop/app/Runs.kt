package app.printdesk.desktop.app

import app.printdesk.desktop.SlicedJob
import app.printdesk.model.JobPackage
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Keeps the queue and each project's run choices between launches (D89), in a file beside the
 * sliced files they are about. What is kept belongs to one server; another server's is not shown.
 */
class RunStore(private val file: File) {
  @Serializable
  private data class Kept(val server: String, val queue: List<KeptJob> = emptyList(), val choices: Map<String, KeptChoices> = emptyMap())

  @Serializable
  private data class KeptJob(
    val projectId: String, val project: String, val colorway: String? = null, val sent: Boolean = false,
    val job: JobPackage, val file: String, val printSeconds: Long, val grams: List<Double>, val rearranged: Boolean, val fingerprint: String = "",
  )

  @Serializable
  private data class KeptChoices(val colorway: String? = null, val picks: Map<String, String> = emptyMap(), val printers: Map<String, String> = emptyMap(), val picture: Boolean = false)

  private val json = Json { ignoreUnknownKeys = true }

  /** What was kept for [server]: the queued jobs whose sliced files are still there, and the run choices. Nothing when there is none, or it cannot be read. */
  fun load(server: String): Pair<List<QueuedJob>, Map<String, RunChoices>>? {
    val kept = try {
      json.decodeFromString(Kept.serializer(), file.takeIf { it.isFile }?.readText() ?: return null)
    } catch (e: Exception) {
      return null
    }
    if (kept.server != server) return null
    val queue = kept.queue.mapNotNull { job ->
      val sliced = File(job.file).takeIf { it.isFile } ?: return@mapNotNull null
      QueuedJob(job.projectId, job.project, job.colorway, SlicedJob(job.job, sliced, job.printSeconds, job.grams, job.rearranged, reused = true, fingerprint = job.fingerprint), job.sent)
    }
    return queue to kept.choices.mapValues { (_, it) -> RunChoices(it.colorway, it.picks, it.printers, it.picture) }
  }

  /** Failing to keep it loses only the convenience, so it is never an error. */
  fun save(server: String, queue: List<QueuedJob>, choices: Map<String, RunChoices>) {
    val kept = Kept(
      server,
      queue.map { KeptJob(it.projectId, it.project, it.colorway, it.sent, it.sliced.job, it.sliced.file.absolutePath, it.sliced.printSeconds, it.sliced.grams, it.sliced.rearranged, it.sliced.fingerprint) },
      choices.mapValues { (_, it) -> KeptChoices(it.colorway, it.picks, it.printers, it.picture) },
    )
    try {
      file.parentFile?.mkdirs()
      file.writeText(json.encodeToString(Kept.serializer(), kept))
    } catch (e: java.io.IOException) {
      // Next change tries again.
    }
  }
}
