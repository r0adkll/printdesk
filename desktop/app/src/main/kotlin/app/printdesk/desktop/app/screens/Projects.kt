package app.printdesk.desktop.app.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.app.Command
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.Card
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
    var projects by remember { mutableStateOf<List<Project>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var load by remember { mutableIntStateOf(0) }
    val pictures = remember { mutableStateMapOf<String, Picture>() }

    LaunchedEffect(load) {
      error = null
      try {
        val found = withContext(services.io) { session.api.projects() }
        projects = found
        for (project in found) {
          withContext(services.io) { session.api.preview(project.id, null, ResolveRequest()) }?.let { pictures[project.id] = Picture(it) }
        }
      } catch (e: Exception) {
        error = e.message ?: "The projects could not be loaded."
      }
    }

    val sink: (ProjectsScreen.Event) -> Unit = { event ->
      when (event) {
        is ProjectsScreen.Event.Open -> navigator.goTo(ProjectScreen(event.projectId))
        ProjectsScreen.Event.Presets -> navigator.goTo(PresetsScreen)
        ProjectsScreen.Event.Reload -> load++
        ProjectsScreen.Event.Disconnect -> {
          services.store.forget()
          services.session = null
          navigator.resetRoot(ConnectScreen)
        }
      }
    }
    LaunchedEffect(Unit) {
      services.commands.collect { command ->
        when (command) {
          Command.Reload -> sink(ProjectsScreen.Event.Reload)
          Command.Disconnect -> sink(ProjectsScreen.Event.Disconnect)
          Command.Presets -> navigator.goTo(PresetsScreen)
          Command.Back -> Unit
        }
      }
    }
    return ProjectsScreen.State(session.connection.server, projects, pictures.toMap(), error, sink)
  }
}

@Composable
fun ProjectsUi(state: ProjectsScreen.State, modifier: Modifier = Modifier) {
  Column(modifier.fillMaxSize().padding(Space.xl), verticalArrangement = Arrangement.spacedBy(Space.l)) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Column(Modifier.weight(1f)) {
        Text("Projects", style = Type.title)
        Text(state.server, style = Type.muted)
      }
      Button("Presets", { state.eventSink(ProjectsScreen.Event.Presets) })
      Button("Reload", { state.eventSink(ProjectsScreen.Event.Reload) })
      Button("Disconnect", { state.eventSink(ProjectsScreen.Event.Disconnect) })
    }
    state.error?.let { Notice(listOf(it), Tone.Bad) }
    when {
      state.projects == null && state.error == null -> Text("Loading…", style = Type.muted)
      state.projects?.isEmpty() == true -> Notice(listOf("No projects yet. Import a slicer file in the web app, and it will show up here."), Tone.Plain)
      else -> LazyVerticalGrid(
        columns = GridCells.Adaptive(220.dp),
        horizontalArrangement = Arrangement.spacedBy(Space.l),
        verticalArrangement = Arrangement.spacedBy(Space.l),
        contentPadding = PaddingValues(bottom = Space.xl),
      ) {
        items(state.projects.orEmpty(), key = { it.id }) { project ->
          val version = project.versions.last()
          Card(Modifier.clickable(onClickLabel = "Open ${project.name}") { state.eventSink(ProjectsScreen.Event.Open(project.id)) }) {
            PictureBox(state.pictures[project.id], project.name, Modifier.fillMaxWidth().aspectRatio(4f / 3f))
            Column(Modifier.padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
              Text(project.name, style = Type.heading, maxLines = 1)
              Text("${count(version.jobs.size, "job")} · ${count(version.slots.size, "slot")} · v${version.number}", style = Type.muted, maxLines = 1)
            }
          }
        }
      }
    }
  }
}

internal fun count(n: Int, noun: String) = "$n $noun" + if (n == 1) "" else "s"
