package app.printdesk.desktop

import app.printdesk.engine.SlicedJob
import app.printdesk.engine.SlicerEngine
import app.printdesk.engine.SlicerEngines
import app.printdesk.engine.fingerprintOf
import app.printdesk.engine.requireIntact
import app.printdesk.engine.requireWeight
import app.printdesk.model.AdjustmentOutcome
import app.printdesk.model.Colorway
import app.printdesk.model.JobPackage
import app.printdesk.model.Project
import app.printdesk.model.ResolveRequest
import java.io.File
import java.net.URLEncoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/** Beside each sliced file: what it was sliced from, and what the slicer said about it. */
internal const val RECORD = "printdesk-slice.json"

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
    job.requireIntact()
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
class Dispatcher(
  private val api: PrintdeskApi,
  private val slicers: SlicerEngines,
  private val workRoot: File,
  /** False slices everything again, whatever is on disk. */
  private val reuse: Boolean = true,
) {
  /** For when there is only one slicer. */
  constructor(api: PrintdeskApi, slicer: SlicerEngine, workRoot: File, reuse: Boolean = true) : this(api, SlicerEngines(slicer), workRoot, reuse)

  fun prepare(request: RunRequest, onProgress: (String) -> Unit = {}): List<SlicedJob> {
    val project = find(api.projects(), request.project)
    val colorway = request.colorway?.let { find(project, it) }
    return prepare(project, colorway, request.jobs, onProgress = onProgress)
  }

  /**
   * The same for a project and colorway already in hand; [jobs] empty means every job the choices
   * print. [choices] are this run's own answers, by option name, over the colorway's and the defaults;
   * [printers] is the printer chosen for a job, by job name, where the server's own pick is not wanted.
   */
  fun prepare(project: Project, colorway: Colorway?, jobs: List<String> = emptyList(), choices: Map<String, String> = emptyMap(), printers: Map<String, String> = emptyMap(), onProgress: (String) -> Unit = {}): List<SlicedJob> {
    val request = RunRequest(project.name, colorway?.name, jobs)
    val resolve = ResolveRequest(colorway = colorway?.id, choices = choices, printers = printers)

    val resolution = api.resolve(project.id, resolve)
    val wanted = if (request.jobs.isEmpty()) {
      resolution.jobs
    } else {
      request.jobs.map { name ->
        resolution.jobs.firstOrNull { it.name.equals(name, ignoreCase = true) }
          ?: throw NoSuch("these choices print no plate named '$name'; they print: ${resolution.jobs.joinToString(", ") { it.name }}")
      }
    }
    if (!resolution.ready) throw NotReady(resolution.problems + resolution.settingsProblems)

    return wanted.map { job ->
      slice(api.jobPackage(project.id, job.jobId, resolve), onProgress = onProgress)
    }
  }

  /** Slices one plate, or finds the slice made earlier of exactly the same. [inputs] is kept with it, for [earlierSlices]. */
  fun slice(pkg: JobPackage, inputs: String? = null, onProgress: (String) -> Unit = {}): SlicedJob {
    // Keyed by the job file's hash, so the same job with the same colours reuses its folder.
    val dir = File(workRoot, "${pkg.file.take(16)}-${pkg.printer.id.take(8)}")
    val key = keyOf(pkg)
    earlier(dir, key, pkg)?.let { found ->
      onProgress("Reusing the earlier slice of ${pkg.jobName}…")
      return found
    }
    onProgress("Slicing ${pkg.jobName} for ${pkg.printer.name}…")
    val slicer = slicers[pkg.engine]
    val weighing = weighingOf(pkg)
    val before = earlierWeight(workRoot, weighing)
    // Forgotten first, so a slice that fails halfway leaves nothing that looks finished.
    forgetSlice(dir)
    // Its hash is kept, and it is made read-only: a program that opens it should not be able to save over it.
    return slicer.slice(pkg, api, dir).let { made -> made.copy(fingerprint = fingerprintOf(made.file)) }.also {
      requireWeight(it, before)
      record(dir, key, weighing, inputs, it)
      it.file.setReadOnly()
    }
  }

  /**
   * Everything the sliced result depends on, as one hash: the job file, the plate, the printer,
   * every preset with its version, what adjustments set over them, the colours and their order, and
   * the slicer itself. An adjustment that sets nothing leaves the key as it is. The server
   * gives a changed preset a new version, so tuning a preset changes the key.
   */
  private fun keyOf(pkg: JobPackage): String {
    return sha256(Json.encodeToString(JobPackage.serializer(), pkg.copy(warnings = emptyList(), adjustments = pkg.adjustments.filter { it.outcome == AdjustmentOutcome.APPLIED })) + "\n" + slicers[pkg.engine].identity)
  }

  /** What slices have to have in common for their weights to be worth comparing: all but the colors and the slicer's own version. */
  private fun weighingOf(pkg: JobPackage): String =
    sha256((listOf(pkg.jobId, pkg.printer.id, pkg.engine, pkg.process) + pkg.filaments.sortedBy { it.position }.map { it.preset }).joinToString("\n"))

  /** The slice made earlier for exactly this key, if its record is there and its file is still as it was sliced. */
  private fun earlier(dir: File, key: String, pkg: JobPackage): SlicedJob? {
    if (!reuse) return null
    val record = try {
      Json.parseToJsonElement(File(dir, RECORD).takeIf { it.isFile }?.readText() ?: return null).jsonObject
    } catch (e: Exception) {
      return null
    }
    if (record["key"]?.jsonPrimitive?.content != key) return null
    val file = File(dir, record["file"]?.jsonPrimitive?.content ?: return null).takeIf { it.isFile && it.length() > 0 } ?: return null
    // A file written over since (D87) is not the slice any more; it is sliced again.
    val fingerprint = record["fingerprint"]?.jsonPrimitive?.content ?: return null
    if (fingerprintOf(file) != fingerprint) return null
    return try {
      SlicedJob(
        pkg, file,
        record.getValue("printSeconds").jsonPrimitive.long,
        record.getValue("grams").jsonArray.map { it.jsonPrimitive.double },
        record.getValue("rearranged").jsonPrimitive.boolean,
        reused = true,
        fingerprint = fingerprint,
      )
    } catch (e: Exception) {
      null
    }
  }

  private fun record(dir: File, key: String, weighing: String, inputs: String?, sliced: SlicedJob) {
    val record = buildJsonObject {
      put("key", key)
      put("weighing", weighing)
      if (inputs != null) put("inputs", inputs)
      put("file", sliced.file.name)
      put("printSeconds", sliced.printSeconds)
      put("grams", buildJsonArray { sliced.grams.forEach { add(it) } })
      put("rearranged", sliced.rearranged)
      put("fingerprint", sliced.fingerprint)
    }
    // The record only saves time later; failing to keep it must not fail a slice that worked.
    try {
      File(dir, RECORD).writeText(record.toString())
    } catch (e: java.io.IOException) {
      // Sliced again next time.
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
