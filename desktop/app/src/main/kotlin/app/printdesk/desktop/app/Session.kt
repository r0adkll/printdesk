package app.printdesk.desktop.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.printdesk.desktop.DispatchDriver
import app.printdesk.desktop.MachineLook
import app.printdesk.desktop.MachineServer
import app.printdesk.desktop.MaterialServer
import app.printdesk.desktop.lookAtMachines
import app.printdesk.desktop.Dispatcher
import app.printdesk.desktop.PresetLibrary
import app.printdesk.desktop.PresetServer
import app.printdesk.desktop.PrintdeskApi
import app.printdesk.desktop.requireIntact
import app.printdesk.desktop.ProjectEditor
import app.printdesk.desktop.SlicedJob
import app.printdesk.desktop.SlicerEngine
import app.printdesk.model.Project
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** A sliced job and where it came from. */
data class QueuedJob(val projectId: String, val project: String, val colorway: String?, val sliced: SlicedJob, val sent: Boolean)

/** What was last chosen for a project's run: kept while the app runs, so that leaving the project and coming back loses nothing. */
data class RunChoices(
  val colorway: String? = null, val picks: Map<String, String> = emptyMap(), val printers: Map<String, String> = emptyMap(),
  /** True when the picture was chosen over the model the page opens on. */
  val picture: Boolean = false,
)

/** A menu command, with the shortcut shown beside it. */
enum class Command { Reload, Back, Disconnect, Presets, Machines, Primary }

/** Everything a screen needs once connected. */
class Session(val connection: Connection, val api: PrintdeskApi, val presets: PresetServer, val materials: MaterialServer, val editor: ProjectEditor, val machines: MachineServer)

/** The parts of the app that reach outside it, so tests can stand in for each. */
class Services(
  val apiFor: (Connection) -> PrintdeskApi,
  val presetsFor: (Connection) -> PresetServer,
  val materialsFor: (Connection) -> MaterialServer,
  val editorFor: (Connection) -> ProjectEditor,
  val machinesFor: (Connection) -> MachineServer,
  /** Reads the slicer's preset folders afresh. Throws [app.printdesk.desktop.SlicerNotFound] when there is no slicer. */
  val library: () -> PresetLibrary,
  val slicer: SlicerEngine,
  val driver: DispatchDriver,
  val store: ConnectionStore,
  val workRoot: File,
  /** Where blocking work runs: network calls and the slicer. */
  val io: CoroutineContext,
) {
  var session: Session? by mutableStateOf(null)

  /** What the Connect screen has to warn of after a disconnect, until there is a connection again. */
  var disconnectWarning: String? by mutableStateOf(null)

  /** Forgets the connection and ends the session. The screen that calls this then goes to Connect. */
  suspend fun disconnect() {
    val left = withContext(io) { store.forget() }
    disconnectWarning = left?.let {
      "Disconnected, but the API token could not be removed from the macOS Keychain. Remove it in Keychain Access: search for Printdesk." +
        it.reason?.let { reason -> " The reason given: $reason" }.orEmpty()
    }
    session = null
  }

  /** One line for the status bar about the slicer, found once in the background. */
  var slicerNote: String by mutableStateOf("Looking for Bambu Studio…")

  /** What the window's toolbar shows; the screen in front fills it in. */
  val chrome = Chrome()

  /** Sliced jobs waiting to be handed to a printer. Kept while the app runs, whatever screen is in front. */
  val queue = mutableStateListOf<QueuedJob>()

  /** Each project's run as last chosen, by project id. */
  val runChoices = mutableStateMapOf<String, RunChoices>()

  /** Where the queue and the run choices are kept between launches. */
  val runs = RunStore(File(workRoot, "queue.json"))

  /** Writes the queue and the run choices down, for the server in use. */
  fun keep() {
    session?.let { runs.save(it.connection.server, queue.toList(), runChoices.toMap()) }
  }

  /** The projects last listed, for the sidebar. */
  var recent: List<Project> by mutableStateOf(emptyList())

  /**
   * A project as the server has it now. It may have been renamed, here or elsewhere (D102), so the
   * sidebar and the queued jobs take its name; both know it by its id.
   */
  fun learned(project: Project) {
    // In the server's order, which is by name.
    recent = recent.map { if (it.id == project.id) project else it }.sortedBy { it.name.lowercase() }
    for (i in queue.indices) {
      if (queue[i].projectId == project.id && queue[i].project != project.name) queue[i] = queue[i].copy(project = project.name)
    }
  }

  /** Puts freshly sliced jobs in the queue, replacing an older slice of the same job for the same printer. */
  fun enqueue(project: Project, colorway: String?, jobs: List<SlicedJob>) {
    for (job in jobs) {
      queue.removeAll { it.projectId == project.id && it.sliced.job.jobId == job.job.jobId && it.sliced.job.printer.id == job.job.printer.id }
      queue.add(0, QueuedJob(project.id, project.name, colorway, job, sent = false))
    }
  }

  /** Hands a queued job to the printer app and marks it sent. Throws what the driver throws. */
  fun send(item: QueuedJob) {
    item.sliced.requireIntact()
    driver.send(item.sliced)
    // By the slice, since the entry's label can change while it is being handed over.
    val at = queue.indexOfFirst { it.sliced === item.sliced }
    if (at >= 0) queue[at] = queue[at].copy(sent = true)
  }

  /**
   * What the machines of a job's printer have loaded, for the check before sending (D97). Null when
   * the server has no such thing. A check that is closed stops waiting for the answer.
   */
  suspend fun lookAtMachines(job: SlicedJob): List<MachineLook>? {
    val session = session ?: return null
    return runInterruptible(io) { lookAtMachines(job.job, session.api, session.editor::materials) }
  }

  /** What the menu bar asks for. The screen in front answers what it can. */
  val commands = MutableSharedFlow<Command>(extraBufferCapacity = 8)

  /** Opens a session, with the queue and the run choices as they were last left for that server. */
  fun open(connection: Connection): Session {
    runs.load(connection.server)?.let { (jobs, choices) ->
      queue.clear()
      queue.addAll(jobs)
      runChoices.clear()
      runChoices.putAll(choices)
    }
    return Session(connection, apiFor(connection), presetsFor(connection), materialsFor(connection), editorFor(connection), machinesFor(connection))
  }

  /** [fresh] slices every job anew, whatever was sliced before. */
  fun dispatcher(session: Session, fresh: Boolean = false) = Dispatcher(session.api, slicer, workRoot, reuse = !fresh)

  /** Shows a file in the file manager. Tests put their own in its place. */
  var reveal: (File) -> Unit = { file -> runCatching { ProcessBuilder("open", "-R", file.absolutePath).start() } }
}
