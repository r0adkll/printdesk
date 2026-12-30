package app.printdesk.desktop.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.printdesk.desktop.CatalogLine
import app.printdesk.desktop.DispatchDriver
import app.printdesk.desktop.MaterialServer
import app.printdesk.desktop.Dispatcher
import app.printdesk.desktop.PresetLibrary
import app.printdesk.desktop.PresetServer
import app.printdesk.desktop.PrintdeskApi
import app.printdesk.desktop.SlicedJob
import app.printdesk.desktop.SlicerEngine
import app.printdesk.model.Project
import java.io.File
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow

/** A sliced job and where it came from. */
data class QueuedJob(val projectId: String, val project: String, val colorway: String?, val sliced: SlicedJob, val sent: Boolean)

/** A menu command, with the shortcut shown beside it. */
enum class Command { Reload, Back, Disconnect, Presets, Primary }

/** Everything a screen needs once connected. */
class Session(val connection: Connection, val api: PrintdeskApi, val presets: PresetServer, val materials: MaterialServer)

/** The parts of the app that reach outside it, so tests can stand in for each. */
class Services(
  val apiFor: (Connection) -> PrintdeskApi,
  val presetsFor: (Connection) -> PresetServer,
  val materialsFor: (Connection) -> MaterialServer,
  /** Bambu's filament colors, as the slicer lists them. Throws [app.printdesk.desktop.SlicerNotFound] when there is no slicer. */
  val catalog: () -> List<CatalogLine>,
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

  /** One line for the status bar about the slicer, found once in the background. */
  var slicerNote: String by mutableStateOf("Looking for Bambu Studio…")

  /** What the window's toolbar shows; the screen in front fills it in. */
  val chrome = Chrome()

  /** Sliced jobs waiting to be handed to a printer. Kept while the app runs, whatever screen is in front. */
  val queue = mutableStateListOf<QueuedJob>()

  /** The projects last listed, for the sidebar. */
  var recent: List<Project> by mutableStateOf(emptyList())

  /** Puts freshly sliced jobs in the queue, replacing an older slice of the same job for the same printer. */
  fun enqueue(project: Project, colorway: String?, jobs: List<SlicedJob>) {
    for (job in jobs) {
      queue.removeAll { it.projectId == project.id && it.sliced.job.jobId == job.job.jobId && it.sliced.job.printer.id == job.job.printer.id }
      queue.add(0, QueuedJob(project.id, project.name, colorway, job, sent = false))
    }
  }

  /** Hands a queued job to the printer app and marks it sent. Throws what the driver throws. */
  fun send(item: QueuedJob) {
    driver.send(item.sliced)
    val at = queue.indexOf(item)
    if (at >= 0) queue[at] = item.copy(sent = true)
  }

  /** What the menu bar asks for. The screen in front answers what it can. */
  val commands = MutableSharedFlow<Command>(extraBufferCapacity = 8)

  fun open(connection: Connection) = Session(connection, apiFor(connection), presetsFor(connection), materialsFor(connection))

  fun dispatcher(session: Session) = Dispatcher(session.api, slicer, workRoot)
}
