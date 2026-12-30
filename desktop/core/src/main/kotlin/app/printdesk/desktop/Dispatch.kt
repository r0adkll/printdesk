package app.printdesk.desktop

import app.printdesk.model.Colorway
import app.printdesk.model.Project
import app.printdesk.model.ResolveRequest
import java.io.File
import java.net.URLEncoder

/** Gets a sliced job to a printer. One implementation per way of doing that (D12). */
interface DispatchDriver {
  /** Human name for messages, such as "Bambu Connect". */
  val name: String
  fun send(job: SlicedJob)

  /** Called when a send is likely soon, such as when slicing starts, so the driver can get ready meanwhile. */
  fun prepare() {}
}

/**
 * Hands the sliced file to Bambu Connect, which is Bambu Lab's sanctioned route for third-party
 * software. Bambu Connect opens with the file loaded; choosing the printer and AMS slots, and
 * pressing print, happen there. Nothing can do those steps for the user.
 *
 * Bambu Connect drops the file when it has only just started (measured on 2.4.0-beta.10: a link
 * sent about 5 seconds after launch is lost, one sent after 7 is loaded), so a link is never
 * opened sooner than [READY_AFTER_MS] after this app started it. [prepare] starts it early, so
 * the wait usually passes while the slicer runs.
 */
class BambuConnectHandoff(private val mac: Mac = RealMac) : DispatchDriver {
  override val name = "Bambu Connect"

  /** What the hand-off needs from the computer. Replaced in tests. */
  interface Mac {
    fun isRunning(): Boolean
    fun start()
    fun open(url: String)
    fun pause(millis: Long)
    fun now(): Long
  }

  /** When this app last started Bambu Connect, or null if it never had to. */
  private var startedAt: Long? = null

  @Synchronized
  override fun prepare() {
    if (!mac.isRunning()) {
      mac.start()
      startedAt = mac.now()
    }
  }

  @Synchronized
  override fun send(job: SlicedJob) {
    prepare()
    startedAt?.let { started ->
      var waited = 0L
      while (!mac.isRunning() && waited < START_TIMEOUT_MS) {
        mac.pause(POLL_MS)
        waited += POLL_MS
      }
      if (!mac.isRunning()) {
        startedAt = null
        throw IllegalStateException("Bambu Connect did not start. Is it installed in Applications?")
      }
      val remaining = READY_AFTER_MS - (mac.now() - started)
      if (remaining > 0) mac.pause(remaining)
    }
    mac.open(urlFor(job.file))
  }

  private object RealMac : Mac {
    private fun run(vararg command: String) = ProcessBuilder(*command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor()
    override fun isRunning() = run("pgrep", "-f", "Bambu Connect.app/Contents/MacOS/Bambu Connect") == 0
    override fun start() { run("open", "-a", "Bambu Connect") }
    override fun open(url: String) { run("open", url) }
    override fun pause(millis: Long) = Thread.sleep(millis)
    override fun now() = System.currentTimeMillis()
  }

  companion object {
    const val START_TIMEOUT_MS = 20_000L
    const val POLL_MS = 500L
    /** 7 seconds worked and 5 did not; one more for margin. */
    const val READY_AFTER_MS = 8_000L

    fun urlFor(file: File): String {
      fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")
      return "bambu-connect://import-file?path=${encode(file.absolutePath)}&name=${encode(file.name)}&version=1.0.0"
    }
  }
}

class NotReady(val reasons: List<String>) : Exception("not ready to print: ${reasons.joinToString("; ")}")
class NoSuch(message: String) : Exception(message)

/** What one run asks for: a project, optionally a saved colorway, and optionally just some of its jobs. */
data class RunRequest(val project: String, val colorway: String? = null, val jobs: List<String> = emptyList())

/** Slices everything a run needs. Sending is a separate step so the result can be looked at first. */
class Dispatcher(private val api: PrintdeskApi, private val slicer: SlicerEngine, private val workRoot: File) {

  fun prepare(request: RunRequest, onProgress: (String) -> Unit = {}): List<SlicedJob> {
    val project = find(api.projects(), request.project)
    val colorway = request.colorway?.let { find(project, it) }
    return prepare(project, colorway, request.jobs, onProgress)
  }

  /** The same for a project and colorway already in hand; [jobs] empty means every job the choices print. */
  fun prepare(project: Project, colorway: Colorway?, jobs: List<String> = emptyList(), onProgress: (String) -> Unit = {}): List<SlicedJob> {
    val request = RunRequest(project.name, colorway?.name, jobs)
    val resolve = ResolveRequest(colorway = colorway?.id)

    val resolution = api.resolve(project.id, resolve)
    val wanted = if (request.jobs.isEmpty()) {
      resolution.jobs
    } else {
      request.jobs.map { name ->
        resolution.jobs.firstOrNull { it.name.equals(name, ignoreCase = true) }
          ?: throw NoSuch("these choices print no job named '$name'; they print: ${resolution.jobs.joinToString(", ") { it.name }}")
      }
    }
    if (!resolution.ready) throw NotReady(resolution.problems + resolution.settingsProblems)

    return wanted.map { job ->
      onProgress("Slicing ${job.name} for ${job.printer?.name}…")
      val pkg = api.jobPackage(project.id, job.jobId, resolve)
      // Keyed by the job file's hash, so the same job with the same colours reuses its folder.
      slicer.slice(pkg, api, File(workRoot, "${pkg.file.take(16)}-${pkg.printer.id.take(8)}"))
    }
  }

  private fun find(projects: List<Project>, name: String): Project {
    val matches = projects.filter { it.name.equals(name, ignoreCase = true) }
    return when (matches.size) {
      1 -> matches.single()
      0 -> throw NoSuch("there is no project named '$name'; there are: ${projects.joinToString(", ") { it.name }.ifEmpty { "none" }}")
      else -> throw NoSuch("${matches.size} projects are named '$name'")
    }
  }

  private fun find(project: Project, colorway: String): Colorway =
    project.colorways.firstOrNull { it.name.equals(colorway, ignoreCase = true) }
      ?: throw NoSuch("${project.name} has no colorway named '$colorway'; it has: ${project.colorways.joinToString(", ") { it.name }.ifEmpty { "none" }}")
}
