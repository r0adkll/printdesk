package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.Toolbar
import app.printdesk.desktop.app.ui.Ink
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.app.Command
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Picture
import app.printdesk.desktop.app.ui.PictureBox
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.model.Project
import app.printdesk.model.ResolveRequest
import com.slack.circuit.runtime.CircuitUiEvent
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Every project on the server, to pick one to print. */
data object ProjectsScreen : Screen {
  data class State(
    val server: String,
    val projects: List<Project>?,
    val pictures: Map<String, Picture>,
    val error: String?,
    val eventSink: (Event) -> Unit,
  ) : CircuitUiState

  sealed interface Event : CircuitUiEvent {
    data class Open(val projectId: String) : Event
    data object Reload : Event
    data object Presets : Event
    data object Disconnect : Event
  }
}

class ProjectsPresenter(private val navigator: Navigator, private val services: Services) : Presenter<ProjectsScreen.State> {
  @Composable
  override fun present(): ProjectsScreen.State {
    val session = services.session ?: return ProjectsScreen.State("", null, emptyMap(), "Not connected.") {}
    // The list itself is the sidebar's too, so that both have one order (D104).
    var listed by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var load by remember { mutableIntStateOf(0) }
    val pictures = remember { mutableStateMapOf<String, Picture>() }
    val scope = rememberCoroutineScope()

    // What each picture is of, so that only those of projects that changed are asked for again.
    val pictured = remember { HashMap<String, Any>() }
    LaunchedEffect(load, services.live.rounds) {
      error = null
      try {
        services.listed(withContext(services.io) { session.api.projects() })
        listed = true
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        error = e.message ?: "The projects could not be loaded."
      }
    }
    LaunchedEffect(listed, services.recent, load, services.live.settings) {
      if (!listed) return@LaunchedEffect
      try {
        for (project in services.recent) {
          val of = Triple(project.copy(name = ""), load, services.live.settings)
          if (pictured[project.id] == of) continue
          withContext(services.io) { session.api.preview(project.id, null, ResolveRequest()) }?.let { pictures[project.id] = Picture(it) }
          pictured[project.id] = of
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        error = e.message ?: "The projects could not be loaded."
      }
    }

    val sink: (ProjectsScreen.Event) -> Unit = { event ->
      when (event) {
        is ProjectsScreen.Event.Open -> navigator.goTo(ProjectScreen(event.projectId))
        ProjectsScreen.Event.Presets -> navigator.resetRoot(PresetsScreen)
        ProjectsScreen.Event.Reload -> load++
        ProjectsScreen.Event.Disconnect -> scope.launch {
          services.disconnect()
          navigator.resetRoot(ConnectScreen)
        }
      }
    }
    LaunchedEffect(Unit) {
      services.commands.collect { command ->
        when (command) {
          Command.Reload -> sink(ProjectsScreen.Event.Reload)
          Command.Disconnect -> sink(ProjectsScreen.Event.Disconnect)
          Command.Presets -> navigator.resetRoot(PresetsScreen)
          Command.Machines -> navigator.resetRoot(MachinesScreen)
          Command.Back, Command.Primary, Command.MoveProjectUp, Command.MoveProjectDown -> Unit
        }
      }
    }
    return ProjectsScreen.State(session.connection.server, if (listed) services.recent else null, pictures.toMap(), error, sink)
  }
}

@Composable
fun ProjectsUi(state: ProjectsScreen.State, modifier: Modifier = Modifier) {
  Toolbar("Projects")
  Column(modifier.fillMaxSize()) {
    state.error?.let { Notice(listOf(it), Tone.Bad, Modifier.padding(Space.l)) }
    when {
      state.projects == null && state.error == null -> Text("Loading…", Modifier.padding(Space.l), style = Type.muted)
      state.projects?.isEmpty() == true -> Notice(listOf("No projects yet. Import a slicer file in the web app, and it will show up here."), Tone.Plain, Modifier.padding(Space.l))
      else -> {
        Row(Modifier.fillMaxWidth().background(Ink.sunken).padding(horizontal = Space.l, vertical = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
          Text("NAME", Modifier.weight(1f).padding(start = 56.dp), style = Type.label)
          Text("PLATES", Modifier.width(70.dp), style = Type.label)
          Text("SLOTS", Modifier.width(70.dp), style = Type.label)
          Text("COLORWAYS", Modifier.width(100.dp), style = Type.label)
          Text("VERSION", Modifier.width(70.dp), style = Type.label)
        }
        Divider()
        LazyColumn {
          items(state.projects.orEmpty(), key = { it.id }) { project ->
            val version = project.versions.last()
            val interaction = remember(project.id) { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            Row(
              Modifier.fillMaxWidth().background(if (hovered) Ink.hover else Color.Transparent).hoverable(interaction)
                .clickable(onClickLabel = "Open ${project.name}") { state.eventSink(ProjectsScreen.Event.Open(project.id)) }
                .padding(horizontal = Space.l, vertical = 6.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(Space.m),
            ) {
              PictureBox(state.pictures[project.id], project.name, Modifier.size(44.dp))
              Text(project.name, Modifier.weight(1f), style = Type.body.copy(fontWeight = FontWeight.Medium), maxLines = 1)
              Text(version.jobs.size.toString(), Modifier.width(70.dp))
              Text(version.slots.size.toString(), Modifier.width(70.dp), style = Type.muted)
              Text(if (project.colorways.isEmpty()) "None" else project.colorways.size.toString(), Modifier.width(100.dp), style = Type.muted)
              Text("v${version.number}", Modifier.width(70.dp), style = Type.mono.copy(color = Ink.muted))
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.hover))
          }
        }
      }
    }
  }
}

internal fun count(n: Int, noun: String) = "$n $noun" + if (n == 1) "" else "s"
