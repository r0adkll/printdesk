package app.printdesk.desktop.app.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.NotReady
import app.printdesk.desktop.SlicedJob
import app.printdesk.desktop.app.Command
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.Card
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Picture
import app.printdesk.desktop.app.ui.PictureBox
import app.printdesk.desktop.app.ui.Select
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Swatch
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.model.Project
import app.printdesk.model.Resolution
import app.printdesk.model.ResolveRequest
import com.slack.circuit.runtime.CircuitUiEvent
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One project: choose a colorway, see what would print, slice it, and hand the result to the printer app. */
data class ProjectScreen(val projectId: String) : Screen {
  data class State(
    val project: Project?,
    /** The chosen colorway's id, or null for the project's defaults. */
    val colorway: String?,
    val resolution: Resolution?,
    val picture: Picture?,
    val run: Run,
    /** Jobs already handed over in this visit. */
    val sent: Set<String>,
    val driverName: String,
    val error: String?,
    val eventSink: (Event) -> Unit,
  ) : CircuitUiState

  sealed interface Run {
    data object Idle : Run
    data class Slicing(val message: String) : Run
    data class Sliced(val jobs: List<SlicedJob>) : Run
    data class Failed(val lines: List<String>) : Run
  }

  sealed interface Event : CircuitUiEvent {
    data class Colorway(val id: String?) : Event
    data object Slice : Event
    data class Send(val jobId: String) : Event
    data object Reload : Event
    data object Back : Event
  }
}

class ProjectPresenter(private val screen: ProjectScreen, private val navigator: Navigator, private val services: Services) : Presenter<ProjectScreen.State> {
  @Composable
  override fun present(): ProjectScreen.State {
    val session = services.session ?: return ProjectScreen.State(null, null, null, null, ProjectScreen.Run.Idle, emptySet(), services.driver.name, "Not connected.") {}
    var project by remember { mutableStateOf<Project?>(null) }
    var colorway by remember { mutableStateOf<String?>(null) }
    var resolution by remember { mutableStateOf<Resolution?>(null) }
    var picture by remember { mutableStateOf<Picture?>(null) }
    var run by remember { mutableStateOf<ProjectScreen.Run>(ProjectScreen.Run.Idle) }
    var sent by remember { mutableStateOf(emptySet<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var load by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(load) {
      error = null
      try {
        val found = withContext(services.io) { session.api.projects() }.firstOrNull { it.id == screen.projectId }
        if (found == null) error = "This project is no longer on the server."
        project = found
        if (found != null && found.colorways.none { it.id == colorway }) colorway = null
      } catch (e: Exception) {
        error = e.message ?: "The project could not be loaded."
      }
    }

    // What would print, and its picture, follow the chosen colorway. A slice made for other colours no longer applies.
    LaunchedEffect(project, colorway) {
      val current = project ?: return@LaunchedEffect
      run = ProjectScreen.Run.Idle
      sent = emptySet()
      val request = ResolveRequest(colorway = colorway)
      try {
        resolution = withContext(services.io) { session.api.resolve(current.id, request) }
        picture = withContext(services.io) { session.api.preview(current.id, null, request) }?.let(::Picture)
      } catch (e: Exception) {
        resolution = null
        error = e.message ?: "The server could not work out what would print."
      }
    }

    LaunchedEffect(Unit) {
      services.commands.collect { command ->
        when (command) {
          Command.Reload -> load++
          Command.Back -> navigator.pop()
          Command.Presets -> navigator.goTo(PresetsScreen)
          Command.Disconnect -> {
            services.store.forget()
            services.session = null
            navigator.resetRoot(ConnectScreen)
          }
        }
      }
    }

    return ProjectScreen.State(project, colorway, resolution, picture, run, sent, services.driver.name, error) { event ->
      when (event) {
        is ProjectScreen.Event.Colorway -> colorway = event.id
        ProjectScreen.Event.Back -> navigator.pop()
        ProjectScreen.Event.Reload -> load++
        ProjectScreen.Event.Slice -> {
          val current = project
          if (current != null && run !is ProjectScreen.Run.Slicing) {
            val chosen = current.colorways.firstOrNull { it.id == colorway }
            run = ProjectScreen.Run.Slicing("Getting ready…")
            sent = emptySet()
            scope.launch {
              run = try {
                ProjectScreen.Run.Sliced(withContext(services.io) { services.dispatcher(session).prepare(current, chosen) { run = ProjectScreen.Run.Slicing(it) } })
              } catch (e: NotReady) {
                ProjectScreen.Run.Failed(listOf("Not ready to print. Still to set up:") + e.reasons.map { "• $it" })
              } catch (e: Exception) {
                ProjectScreen.Run.Failed(listOf(e.message ?: "Slicing failed."))
              }
            }
          }
        }
        is ProjectScreen.Event.Send -> {
          val job = (run as? ProjectScreen.Run.Sliced)?.jobs?.firstOrNull { it.job.jobId == event.jobId }
          if (job != null) {
            scope.launch {
              try {
                withContext(services.io) { services.driver.send(job) }
                sent = sent + event.jobId
              } catch (e: Exception) {
                error = "${services.driver.name} could not be opened: ${e.message ?: e::class.simpleName}"
              }
            }
          }
        }
      }
    }
  }
}

internal fun duration(seconds: Long) = if (seconds >= 3600) "${seconds / 3600}h ${"%02d".format(seconds % 3600 / 60)}m" else "${seconds / 60}m"

@Composable
fun ProjectUi(state: ProjectScreen.State, modifier: Modifier = Modifier) {
  Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Space.xl), verticalArrangement = Arrangement.spacedBy(Space.l)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Button("‹ Projects", { state.eventSink(ProjectScreen.Event.Back) })
      Text(state.project?.name ?: "Project", Modifier.weight(1f), style = Type.title, maxLines = 1)
      Button("Reload", { state.eventSink(ProjectScreen.Event.Reload) })
    }
    state.error?.let { Notice(listOf(it), Tone.Bad) }
    val project = state.project
    if (project == null) {
      if (state.error == null) Text("Loading…", style = Type.muted)
      return@Column
    }

    Row(horizontalArrangement = Arrangement.spacedBy(Space.l)) {
      PictureBox(state.picture, "${project.name} in the chosen colors", Modifier.size(300.dp))
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.l)) {
        Select(
          "Colorway",
          listOf<Pair<String?, String>>(null to "The defaults") + project.colorways.map { it.id to it.name },
          state.colorway,
          { state.eventSink(ProjectScreen.Event.Colorway(it)) },
        )
        val resolution = state.resolution
        if (resolution == null) {
          Text("Working out what would print…", style = Type.muted)
        } else {
          Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Text("COLORS", style = Type.label)
            for (slot in resolution.slots) {
              Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Swatch(slot.color?.hex ?: "")
                Text(slot.name, style = Type.muted)
                Text(slot.color?.name ?: "no color yet")
              }
            }
          }
          if (!resolution.ready) {
            Notice(listOf("Not ready to print. Still to set up in the web app:") + (resolution.problems + resolution.settingsProblems).map { "• $it" }, Tone.Warning)
          }
          val slicing = state.run is ProjectScreen.Run.Slicing
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            Button(
              if (slicing) "Slicing…" else "Slice ${count(resolution.jobs.size, "job")}",
              { state.eventSink(ProjectScreen.Event.Slice) },
              kind = ButtonKind.Primary,
              enabled = resolution.ready && !slicing && resolution.jobs.isNotEmpty(),
            )
            (state.run as? ProjectScreen.Run.Slicing)?.let { Text(it.message, style = Type.muted) }
          }
        }
      }
    }

    when (val run = state.run) {
      is ProjectScreen.Run.Failed -> Notice(run.lines, Tone.Bad)
      is ProjectScreen.Run.Sliced -> run.jobs.forEach { JobCard(it, it.job.jobId in state.sent, state.driverName) { state.eventSink(ProjectScreen.Event.Send(it.job.jobId)) } }
      else -> state.resolution?.jobs?.let { jobs ->
        Card(Modifier.fillMaxWidth()) {
          Column(Modifier.padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            Text("JOBS THAT PRINT", style = Type.label)
            for (job in jobs) {
              Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(job.name, style = Type.heading)
                Text(job.printer?.let { "on ${it.name}" } ?: "no printer can print this yet", style = Type.muted)
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun JobCard(sliced: SlicedJob, sent: Boolean, driverName: String, onSend: () -> Unit) {
  Card(Modifier.fillMaxWidth()) {
    Row(Modifier.padding(Space.m), horizontalArrangement = Arrangement.spacedBy(Space.l), verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
          Text(sliced.job.jobName, style = Type.heading)
          Text("on ${sliced.job.printer.name} · ${duration(sliced.printSeconds)}", style = Type.muted)
        }
        if (sliced.rearranged) Text("Parts were placed again to fit this printer.", style = Type.body.copy(color = app.printdesk.desktop.app.ui.Ink.warn))
        Text("LOAD IN THIS ORDER", style = Type.label)
        sliced.job.filaments.sortedBy { it.position }.forEachIndexed { index, filament ->
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Text("${filament.position}.", style = Type.muted)
            Swatch(filament.color.hex)
            Text(filament.color.name)
            Text("${filament.material} · ${filament.slot} · ${"%.1f".format(java.util.Locale.ROOT, sliced.grams.getOrElse(index) { 0.0 })} g", style = Type.muted)
          }
        }
        sliced.job.warnings.forEach { Text(it, style = Type.muted) }
      }
      Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Button(if (sent) "Open again in $driverName" else "Open in $driverName", onSend, kind = if (sent) ButtonKind.Quiet else ButtonKind.Primary)
        if (sent) Text("Choose ${sliced.job.printer.name} there and start it.", style = Type.muted)
      }
    }
  }
}
