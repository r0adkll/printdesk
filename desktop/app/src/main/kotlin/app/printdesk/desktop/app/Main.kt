package app.printdesk.desktop.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.printdesk.desktop.BambuConnectHandoff
import app.printdesk.desktop.BambuStudioCli
import app.printdesk.desktop.DispatchDriver
import app.printdesk.desktop.HttpPrintdeskApi
import app.printdesk.desktop.bambuStudioLibrary
import app.printdesk.desktop.SlicerEngine
import app.printdesk.desktop.app.screens.ConnectPresenter
import app.printdesk.desktop.app.screens.ConnectScreen
import app.printdesk.desktop.app.screens.ConnectUi
import app.printdesk.desktop.app.screens.PresetsPresenter
import app.printdesk.desktop.app.screens.PresetsScreen
import app.printdesk.desktop.app.screens.PresetsUi
import app.printdesk.desktop.app.screens.ProjectPresenter
import app.printdesk.desktop.app.screens.ProjectScreen
import app.printdesk.desktop.app.screens.ProjectUi
import app.printdesk.desktop.app.screens.ProjectsPresenter
import app.printdesk.desktop.app.screens.ProjectsScreen
import app.printdesk.desktop.app.screens.ProjectsUi
import app.printdesk.desktop.app.ui.Ink
import com.slack.circuit.backstack.rememberSaveableBackStack
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.CircuitCompositionLocals
import com.slack.circuit.foundation.NavigableCircuitContent
import com.slack.circuit.foundation.rememberCircuitNavigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.ui.Ui
import com.slack.circuit.runtime.ui.ui
import dev.zacsweers.metro.DependencyGraph
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.createGraph
import java.io.File
import kotlinx.coroutines.Dispatchers

/** The app's wiring (D39). Tests build [Services] and [circuitFor] directly with stand-ins. */
@DependencyGraph(AppScope::class)
interface AppGraph {
  val circuit: Circuit
  val services: Services

  @Provides @SingleIn(AppScope::class)
  fun slicer(): SlicerEngine = BambuStudioCli()

  @Provides @SingleIn(AppScope::class)
  fun driver(): DispatchDriver = BambuConnectHandoff()

  @Provides @SingleIn(AppScope::class)
  fun services(slicer: SlicerEngine, driver: DispatchDriver): Services {
    val home = File(System.getProperty("user.home"))
    return Services(
      apiFor = { HttpPrintdeskApi(it.server, it.token) },
      presetsFor = { HttpPrintdeskApi(it.server, it.token) },
      library = { bambuStudioLibrary(home) },
      slicer = slicer,
      driver = driver,
      // -Dprintdesk.connectionFile points a development run at its own file.
      store = ConnectionStore(File(System.getProperty("printdesk.connectionFile") ?: File(home, "Library/Application Support/Printdesk/connection.json").path)),
      workRoot = File(home, "Library/Caches/Printdesk"),
      io = Dispatchers.IO,
    )
  }

  @Provides @SingleIn(AppScope::class)
  fun circuit(services: Services): Circuit = circuitFor(services)
}

/** Which presenter and which picture go with each screen. */
fun circuitFor(services: Services): Circuit = Circuit.Builder()
  .addPresenterFactory(Presenter.Factory { screen, navigator, _ ->
    when (screen) {
      ConnectScreen -> ConnectPresenter(navigator, services)
      ProjectsScreen -> ProjectsPresenter(navigator, services)
      is ProjectScreen -> ProjectPresenter(screen, navigator, services)
      PresetsScreen -> PresetsPresenter(navigator, services)
      else -> null
    }
  })
  .addUiFactory(Ui.Factory { screen, _ ->
    when (screen) {
      ConnectScreen -> ui<ConnectScreen.State> { state, modifier -> ConnectUi(state, modifier) }
      ProjectsScreen -> ui<ProjectsScreen.State> { state, modifier -> ProjectsUi(state, modifier) }
      is ProjectScreen -> ui<ProjectScreen.State> { state, modifier -> ProjectUi(state, modifier) }
      PresetsScreen -> ui<PresetsScreen.State> { state, modifier -> PresetsUi(state, modifier) }
      else -> null
    }
  })
  .build()

@Composable
fun App(circuit: Circuit, services: Services) {
  // A saved connection is trusted at launch; if the server refuses it, the projects screen says so
  // and offers Disconnect.
  val start = remember {
    val saved = services.store.load()
    if (saved != null) {
      services.session = services.open(saved)
      ProjectsScreen
    } else {
      ConnectScreen
    }
  }
  Box(Modifier.fillMaxSize().background(Ink.ground)) {
    CircuitCompositionLocals(circuit) {
      val backStack = rememberSaveableBackStack(root = start)
      val navigator = rememberCircuitNavigator(backStack) {}
      NavigableCircuitContent(navigator, backStack)
    }
  }
}

fun main() {
  val graph = createGraph<AppGraph>()
  application {
    Window(onCloseRequest = ::exitApplication, title = "Printdesk", state = rememberWindowState(size = DpSize(1100.dp, 760.dp))) {
      AppMenu(graph.services)
      App(graph.circuit, graph.services)
    }
  }
}

/** The menu bar (D42). Items that need a connection are off until there is one. */
@Composable
private fun FrameWindowScope.AppMenu(services: Services) {
  val connected = services.session != null
  MenuBar {
    Menu("File") {
      Item("Disconnect from Server", enabled = connected, onClick = { services.commands.tryEmit(Command.Disconnect) })
    }
    Menu("View") {
      Item("Reload", enabled = connected, shortcut = KeyShortcut(Key.R, meta = true), onClick = { services.commands.tryEmit(Command.Reload) })
      Item("Presets", enabled = connected, shortcut = KeyShortcut(Key.P, meta = true, shift = true), onClick = { services.commands.tryEmit(Command.Presets) })
      Item("Back to Projects", enabled = connected, shortcut = KeyShortcut(Key.LeftBracket, meta = true), onClick = { services.commands.tryEmit(Command.Back) })
    }
  }
}
