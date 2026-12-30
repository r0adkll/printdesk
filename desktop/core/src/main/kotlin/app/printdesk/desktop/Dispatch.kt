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
}

/**
 * Hands the sliced file to Bambu Connect, which is Bambu Lab's sanctioned route for third-party
 * software. Bambu Connect opens with the file loaded; choosing the printer and AMS slots, and
 * pressing print, happen there. Nothing can do those steps for the user.
 */
class BambuConnectHandoff(private val open: (String) -> Unit = { url -> ProcessBuilder("open", url).start().waitFor() }) : DispatchDriver {
  override val name = "Bambu Connect"

  override fun send(job: SlicedJob) = open(urlFor(job.file))

  companion object {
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
