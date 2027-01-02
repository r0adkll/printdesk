package app.printdesk.desktop.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import app.printdesk.desktop.app.screens.MachinesPresenter
import app.printdesk.desktop.app.screens.MachinesScreen
import app.printdesk.desktop.app.screens.MachinesUi
import app.printdesk.desktop.app.screens.MaterialsPresenter
import app.printdesk.desktop.app.screens.MaterialsScreen
import app.printdesk.desktop.app.screens.MaterialsUi
import app.printdesk.desktop.app.screens.JobPresenter
import app.printdesk.desktop.app.screens.JobScreen
import app.printdesk.desktop.app.screens.JobUi
import app.printdesk.desktop.app.screens.JobsPresenter
import app.printdesk.desktop.app.screens.JobsScreen
import app.printdesk.desktop.app.screens.JobsUi
import app.printdesk.desktop.app.screens.NewJobDialog
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.runtime.snapshotFlow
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
import app.printdesk.desktop.DispatchDriver
import app.printdesk.desktop.HttpPrintdeskApi
import app.printdesk.desktop.PresetLibrary
import app.printdesk.desktop.presetLibrary
import app.printdesk.desktop.SlicerNotFound
import app.printdesk.model.SlicerId
import app.printdesk.desktop.MacSlicers
import app.printdesk.engine.slicerEngines
import app.printdesk.engine.SlicerEngines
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
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.live.CameraClient
import app.printdesk.live.LiveClient
import app.printdesk.live.liveHttpClient
import com.slack.circuit.backstack.rememberSaveableBackStack
import com.slack.circuit.foundation.Circuit
import com.slack.circuit.foundation.CircuitCompositionLocals
import com.slack.circuit.foundation.NavigableCircuitContent
import com.slack.circuit.foundation.rememberCircuitNavigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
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
  fun slicers(): SlicerEngines = slicerEngines(MacSlicers(File(System.getProperty("user.home"))))

  @Provides @SingleIn(AppScope::class)
  fun driver(): DispatchDriver = BambuConnectHandoff()

  @Provides @SingleIn(AppScope::class)
  fun services(slicers: SlicerEngines, driver: DispatchDriver): Services {
    val home = File(System.getProperty("user.home"))
    // -Dprintdesk.connectionFile points a development run at its own file, and at its own Keychain items with it.
    val ownFile = System.getProperty("printdesk.connectionFile")
    val liveHttp by lazy { liveHttpClient() }
    return Services(
      apiFor = { HttpPrintdeskApi(it.server, it.token) },
      presetsFor = { HttpPrintdeskApi(it.server, it.token) },
      materialsFor = { HttpPrintdeskApi(it.server, it.token) },
      editorFor = { HttpPrintdeskApi(it.server, it.token) },
      machinesFor = { HttpPrintdeskApi(it.server, it.token) },
      jobsFor = { HttpPrintdeskApi(it.server, it.token) },
      library = { slicer -> presetLibrary(slicer, home) },
      slicers = slicers,
      driver = driver,
      store = ConnectionStore(
        File(ownFile ?: File(home, "Library/Application Support/Printdesk/connection.json").path),
        // Without a Keychain the token is kept in the file, which only its owner can read.
        if (MacKeychain.isAvailable()) MacKeychain(SystemCommands, if (ownFile == null) MacKeychain.SERVICE else "${MacKeychain.SERVICE}.development") else null,
      ),
      workRoot = File(home, "Library/Caches/Printdesk"),
      io = Dispatchers.IO,
      computerName = ::computerName,
      liveFor = { LiveClient(it.server, it.token, liveHttp).events },
      cameraFor = { connection, machine -> CameraClient(connection.server, connection.token, liveHttp).watch(machine) },
      notifier = MacNotifier::create,
      settingsFile = File(ownFile?.let { "$it.settings" } ?: File(home, "Library/Application Support/Printdesk/settings.json").path),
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
      JobsScreen -> JobsPresenter(navigator, services)
      is JobScreen -> JobPresenter(screen, navigator, services)
      MaterialsScreen -> MaterialsPresenter(navigator, services)
      MachinesScreen -> MachinesPresenter(navigator, services)
      else -> null
    }
  })
  .addUiFactory(Ui.Factory { screen, _ ->
    when (screen) {
      ConnectScreen -> ui<ConnectScreen.State> { state, modifier -> ConnectUi(state, modifier) }
      ProjectsScreen -> ui<ProjectsScreen.State> { state, modifier -> ProjectsUi(state, modifier) }
      is ProjectScreen -> ui<ProjectScreen.State> { state, modifier -> ProjectUi(state, modifier) }
      PresetsScreen -> ui<PresetsScreen.State> { state, modifier -> PresetsUi(state, modifier) }
      JobsScreen -> ui<JobsScreen.State> { state, modifier -> JobsUi(state, modifier) }
      is JobScreen -> ui<JobScreen.State> { state, modifier -> JobUi(state, modifier) }
      MaterialsScreen -> ui<MaterialsScreen.State> { state, modifier -> MaterialsUi(state, modifier) }
      MachinesScreen -> ui<MachinesScreen.State> { state, modifier -> MachinesUi(state, modifier) }
      else -> null
    }
  })
  .build()

/** Which release of its built-in presets each slicer here has. Only the usual slicer is missed when it is not here. */
private fun slicerNote(library: (SlicerId) -> PresetLibrary): String = SlicerId.all.mapNotNull { slicer ->
  try {
    "${slicer.label} presets: ${library(slicer).version}"
  } catch (e: SlicerNotFound) {
    e.message.takeIf { slicer == SlicerId.BAMBU }
  } catch (e: Exception) {
    e.message ?: "${slicer.label}'s presets could not be read"
  }
}.joinToString("   ·   ")

/**
 * The whole window (D67, D85): the app's places down the side from the very top, where the window's
 * own buttons are; beside it a toolbar over the screen in front; and a status bar. [titleBar] wraps
 * the parts the real window is dragged by.
 */
@Composable
fun App(circuit: Circuit, services: Services, titleBar: @Composable (@Composable () -> Unit) -> Unit = { it() }) {
  // A saved connection is trusted at launch; if the server refuses it, the projects screen says so.
  // Reading it asks the Keychain, so it is done off the window's thread and there is no screen until it is known.
  var start by remember { mutableStateOf<Screen?>(null) }
  LaunchedEffect(Unit) {
    val saved = withContext(services.io) { services.store.load() }
    if (saved != null) services.session = services.open(saved)
    start = if (saved != null) ProjectsScreen else ConnectScreen
  }
  LaunchedEffect(Unit) {
    services.slicerNote = withContext(services.io) { slicerNote(services.library) }
  }
  // How each project was last looked at is written down whenever it changes, to be there at the next launch.
  LaunchedEffect(Unit) {
    snapshotFlow { services.views.toMap() }.collect { withContext(services.io) { services.keep() } }
  }
  // What goes on whatever screen is in front: slicing first of all. Another session is another worker.
  val scope = rememberCoroutineScope()
  services.scope = scope
  val session = services.session
  LaunchedEffect(session) { if (session != null) services.jobs.work(session) }
  LaunchedEffect(session) { if (session != null) services.live.listen(session) }
  CompositionLocalProvider(LocalChrome provides services.chrome) {
    CircuitCompositionLocals(circuit) {
      val first = start
      if (first == null) {
        Box(Modifier.fillMaxSize().background(Ink.ground)) { titleBar { WindowStrip() } }
        return@CircuitCompositionLocals
      }
      val backStack = rememberSaveableBackStack(root = first)
      val navigator = rememberCircuitNavigator(backStack) {}
      val inFront = backStack.topRecord?.screen
      SideEffect { services.openProject = (inFront as? ProjectScreen)?.projectId }
      // The list of projects is the window's, so moving one in it works whatever screen is in front.
      LaunchedEffect(Unit) {
        services.commands.collect { command ->
          val by = when (command) { Command.MoveProjectUp -> -1; Command.MoveProjectDown -> 1; else -> return@collect }
          val id = services.movable ?: return@collect
          if (services.canMove(by)) launch { services.moveProject(id, services.recent.indexOfFirst { it.id == id } + by) }
        }
      }
      // A notification that was pressed leads to its job. macOS has brought the window to the front by then.
      LaunchedEffect(services.notifications.pressed) {
        val jobId = services.notifications.pressed ?: return@LaunchedEffect
        services.notifications.pressed = null
        if (services.session == null) return@LaunchedEffect
        navigator.resetRoot(JobsScreen)
        navigator.goTo(JobScreen(jobId))
      }
      Column(Modifier.fillMaxSize().background(Ink.ground)) {
        Row(Modifier.weight(1f)) {
          val connected = services.session != null
          if (connected) {
            Column(Modifier.width(216.dp).fillMaxHeight().background(Ink.sunken)) {
              titleBar {
                Column {
                  WindowStrip()
                  Brand()
                }
              }
              Sidebar(services, navigator, inFront, Modifier.weight(1f))
            }
            Divider(vertical = true)
          }
          Column(Modifier.weight(1f).fillMaxHeight()) {
            titleBar { TitleBar(services, navigator, beside = connected) }
            Divider()
            ConnectWarning(services)
            Box(Modifier.weight(1f).fillMaxWidth()) { NavigableCircuitContent(navigator, backStack) }
          }
        }
        Divider()
        StatusBar(services)
      }
      services.newJob?.let { seed ->
        NewJobDialog(services, seed, onClose = { services.newJob = null }) { made ->
          // Closed meanwhile, or opened anew for another job, it is left as it is.
          if (services.newJob === seed) {
            services.newJob = null
            if (seed.from != null) {
              // In the place of the page of the job it was made from, so that Back leads where it did.
              val before = navigator.pop() as? JobScreen
              navigator.goTo(JobScreen(made.id, before?.from ?: "Jobs"))
            }
          }
        }
      }
    }
  }
}

/** What went wrong while connecting that did not stop it. Over whatever screen is in front, until dismissed. */
@Composable
private fun ConnectWarning(services: Services) {
  val warning = services.connectWarning ?: return
  Row(
    Modifier.fillMaxWidth().padding(start = Space.l, end = Space.l, top = Space.s),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(Space.s),
  ) {
    Notice(listOf(warning), Tone.Warning, Modifier.weight(1f))
    Button("Dismiss", { services.connectWarning = null })
  }
}

fun main() {
  val graph = createGraph<AppGraph>()
  application {
    Window(onCloseRequest = ::exitApplication, title = "Printdesk", state = rememberWindowState(size = DpSize(1280.dp, 820.dp))) {
      // The window's content runs to the top edge, under the window's own buttons, as Mac apps do.
      LaunchedEffect(Unit) {
        window.minimumSize = java.awt.Dimension(1120, 640)
        window.rootPane.putClientProperty("apple.awt.fullWindowContent", true)
        window.rootPane.putClientProperty("apple.awt.transparentTitleBar", true)
        window.rootPane.putClientProperty("apple.awt.windowTitleVisible", false)
      }
      AppMenu(graph.services)
      App(graph.circuit, graph.services) { content -> WindowDraggableArea { content() } }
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
    Menu("Project") {
      // With Command, since Option and an arrow alone move the cursor in a text field.
      Item("Move Project Up", enabled = connected && services.canMove(-1), shortcut = KeyShortcut(Key.DirectionUp, meta = true, alt = true), onClick = { services.commands.tryEmit(Command.MoveProjectUp) })
      Item("Move Project Down", enabled = connected && services.canMove(1), shortcut = KeyShortcut(Key.DirectionDown, meta = true, alt = true), onClick = { services.commands.tryEmit(Command.MoveProjectDown) })
    }
    Menu("View") {
      Item("Reload", enabled = connected, shortcut = KeyShortcut(Key.R, meta = true), onClick = { services.commands.tryEmit(Command.Reload) })
      Item(services.chrome.actionLabel ?: "Do the Main Action", enabled = connected, shortcut = KeyShortcut(Key.Enter, meta = true), onClick = { services.commands.tryEmit(Command.Primary) })
      Item("Presets", enabled = connected, shortcut = KeyShortcut(Key.P, meta = true, shift = true), onClick = { services.commands.tryEmit(Command.Presets) })
      Item("Machines", enabled = connected, shortcut = KeyShortcut(Key.M, meta = true, shift = true), onClick = { services.commands.tryEmit(Command.Machines) })
      Item("Back to Projects", enabled = connected, shortcut = KeyShortcut(Key.LeftBracket, meta = true), onClick = { services.commands.tryEmit(Command.Back) })
    }
  }
}

/**
 * What this computer calls itself to others. Macs are named after their owner unless told otherwise,
 * so of such a name only the kind of Mac is kept.
 */
private fun computerName(): String {
  val name = runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull().orEmpty()
  return computerName(name, System.getProperty("user.name").orEmpty())
}

internal fun computerName(host: String, user: String): String {
  val name = host.substringBefore('.')
  val kind = Regex("(MacBook|iMac|Mac-?mini|Mac-?Studio|Mac-?Pro).*", RegexOption.IGNORE_CASE).find(name)?.value
  return (kind ?: name.takeIf { user.isEmpty() || !it.contains(user, ignoreCase = true) }).orEmpty().replace('-', ' ').trim().ifEmpty { "a Mac" }
}
