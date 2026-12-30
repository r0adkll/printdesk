package app.printdesk.desktop.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.printdesk.desktop.DispatchDriver
import app.printdesk.desktop.Dispatcher
import app.printdesk.desktop.PrintdeskApi
import app.printdesk.desktop.SlicerEngine
import java.io.File
import kotlin.coroutines.CoroutineContext

/** Everything a screen needs once connected. */
class Session(val connection: Connection, val api: PrintdeskApi)

/** The parts of the app that reach outside it, so tests can stand in for each. */
class Services(
  val apiFor: (Connection) -> PrintdeskApi,
  val slicer: SlicerEngine,
  val driver: DispatchDriver,
  val store: ConnectionStore,
  val workRoot: File,
  /** Where blocking work runs: network calls and the slicer. */
  val io: CoroutineContext,
) {
  var session: Session? by mutableStateOf(null)

  fun dispatcher(session: Session) = Dispatcher(session.api, slicer, workRoot)
}
