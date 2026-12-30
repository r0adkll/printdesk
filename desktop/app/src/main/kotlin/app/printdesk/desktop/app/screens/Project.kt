package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.Toolbar
import app.printdesk.desktop.app.ui.Ink
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Picture
import app.printdesk.desktop.app.ui.PictureBox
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
    /** The job being handed over right now, which can take some seconds when the printer app has to start. */
    val sending: String?,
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
    val session = services.session ?: return ProjectScreen.State(null, null, null, null, ProjectScreen.Run.Idle, emptySet(), null, services.driver.name, "Not connected.") {}
    var project by remember { mutableStateOf<Project?>(null) }
    var colorway by remember { mutableStateOf<String?>(null) }
    var resolution by remember { mutableStateOf<Resolution?>(null) }
    var picture by remember { mutableStateOf<Picture?>(null) }
    var run by remember { mutableStateOf<ProjectScreen.Run>(ProjectScreen.Run.Idle) }
    var sent by remember { mutableStateOf(emptySet<String>()) }
    var sending by remember { mutableStateOf<String?>(null) }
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
          Command.Presets -> navigator.resetRoot(PresetsScreen)
          Command.Primary -> services.chrome.act()
          Command.Disconnect -> {
            services.store.forget()
            services.session = null
            navigator.resetRoot(ConnectScreen)
          }
        }
      }
    }

    return ProjectScreen.State(project, colorway, resolution, picture, run, sent, sending, services.driver.name, error) { event ->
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
            // The printer app takes a while to be ready for a file; let it start while the slicer works.
            scope.launch { withContext(services.io) { runCatching { services.driver.prepare() } } }
            scope.launch {
              run = try {
                val jobs = withContext(services.io) { services.dispatcher(session).prepare(current, chosen) { run = ProjectScreen.Run.Slicing(it) } }
                services.enqueue(current, chosen?.name, jobs)
                ProjectScreen.Run.Sliced(jobs)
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
          if (job != null && sending == null) {
            sending = event.jobId
            scope.launch {
              try {
                val queued = services.queue.firstOrNull { it.sliced === job }
                withContext(services.io) { if (queued != null) services.send(queued) else services.driver.send(job) }
                sent = sent + event.jobId
              } catch (e: Exception) {
                error = "${services.driver.name} could not be opened: ${e.message ?: e::class.simpleName}"
              }
              sending = null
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
  val project = state.project
  val resolution = state.resolution
  val slicing = state.run as? ProjectScreen.Run.Slicing
  Toolbar(
    "Projects", project?.name ?: "Project",
    note = slicing?.message,
    action = when {
      resolution == null -> null
      slicing != null -> "Slicing…"
      else -> "Slice ${count(resolution.jobs.size, "job")}"
    },
    enabled = resolution?.ready == true && slicing == null && resolution.jobs.isNotEmpty(),
    onAction = { state.eventSink(ProjectScreen.Event.Slice) },
  )
  if (project == null) {
    Column(modifier.fillMaxSize().padding(Space.l)) {
      state.error?.let { Notice(listOf(it), Tone.Bad) } ?: Text("Loading…", style = Type.muted)
    }
    return
  }
  Row(modifier.fillMaxSize()) {
    Column(Modifier.weight(1f).fillMaxHeight()) {
      // The stage: the project as it will look in the chosen colors.
      Box(Modifier.weight(1f).fillMaxWidth().heightIn(min = 160.dp), contentAlignment = Alignment.Center) {
        PictureBox(state.picture, "${project.name} in the chosen colors", Modifier.fillMaxSize().padding(Space.xl))
      }
      state.error?.let { Notice(listOf(it), Tone.Bad, Modifier.padding(horizontal = Space.l, vertical = Space.s)) }
      (state.run as? ProjectScreen.Run.Failed)?.let { Notice(it.lines, Tone.Bad, Modifier.padding(horizontal = Space.l, vertical = Space.s)) }
      Divider()
      JobsTable(state)
    }
    Divider(vertical = true)
    Inspector(state, project)
  }
}

/** What prints, one row a job. After slicing, each row gains its time, its filament and the hand-off. */
@Composable
private fun JobsTable(state: ProjectScreen.State) {
  val sliced = (state.run as? ProjectScreen.Run.Sliced)?.jobs.orEmpty().associateBy { it.job.jobId }
  Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.m)) {
    Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Text("JOB", Modifier.weight(1f), style = Type.label)
      Text("PRINTER", Modifier.width(84.dp), style = Type.label)
      Text("TIME", Modifier.width(64.dp), style = Type.label)
      Text("FILAMENT", Modifier.width(72.dp), style = Type.label)
      Box(Modifier.width(ACTION_WIDTH))
    }
    val jobs = state.resolution?.jobs
    if (jobs == null) Text("Working out what would print…", Modifier.padding(vertical = Space.s), style = Type.muted)
    for (job in jobs.orEmpty()) {
      val done = sliced[job.jobId]
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.hover))
      Row(Modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Text(job.name, Modifier.weight(1f), style = Type.heading, maxLines = 1)
        Text(job.printer?.name ?: "none yet", Modifier.width(84.dp), style = if (job.printer == null) Type.body.copy(color = Ink.warn) else Type.body, maxLines = 1)
        Text(done?.let { duration(it.printSeconds) } ?: "—", Modifier.width(64.dp), style = Type.mono, maxLines = 1)
        Text(done?.let { "%.1f g".format(java.util.Locale.ROOT, it.grams.sum()) } ?: "—", Modifier.width(72.dp), style = Type.mono, maxLines = 1)
        Box(Modifier.width(ACTION_WIDTH), contentAlignment = Alignment.CenterEnd) {
          if (done != null) {
            val sent = job.jobId in state.sent
            if (state.sending == job.jobId) {
              Button("Opening ${state.driverName}…", {}, enabled = false)
            } else {
              Button(if (sent) "Open again" else "Open in ${state.driverName}", { state.eventSink(ProjectScreen.Event.Send(job.jobId)) }, kind = if (sent) ButtonKind.Quiet else ButtonKind.Primary, enabled = state.sending == null)
            }
          }
        }
      }
      // A note about the row gets the row's whole width, under it.
      if (done?.reused == true) Text("Sliced earlier, and nothing it depends on has changed since.", Modifier.padding(bottom = 7.dp), style = Type.muted)
      if (done?.rearranged == true) Text("Parts were placed again to fit this printer.", Modifier.padding(bottom = 7.dp), style = Type.body.copy(color = Ink.warn))
    }
  }
}

private val ACTION_WIDTH = 176.dp

/** The right-hand pane: the choices, and what follows from them. */
@Composable
private fun Inspector(state: ProjectScreen.State, project: Project) {
  Column(Modifier.width(280.dp).fillMaxHeight().background(Ink.sunken).verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.l)) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
      Text("COLORWAY", style = Type.label)
      for ((id, name) in listOf<Pair<String?, String>>(null to "The defaults") + project.colorways.map { it.id to it.name }) {
        Choice(name, chosen = id == state.colorway) { state.eventSink(ProjectScreen.Event.Colorway(id)) }
      }
    }
    val resolution = state.resolution ?: return@Column
    val sliced = (state.run as? ProjectScreen.Run.Sliced)?.jobs
    if (sliced == null) {
      Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text("COLORS", style = Type.label)
        for (slot in resolution.slots) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Swatch(slot.color?.hex ?: "")
            Text(slot.color?.name ?: "no color yet", Modifier.weight(1f), maxLines = 1)
            Text(slot.name, style = Type.muted, maxLines = 1)
          }
        }
      }
    } else {
      // Once sliced, what matters is what to load, and in which position.
      for (job in sliced) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
          Text("LOAD FOR ${job.job.jobName.uppercase()}", style = Type.label)
          job.job.filaments.sortedBy { it.position }.forEachIndexed { index, filament ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
              Text("${filament.position}", Modifier.width(12.dp), style = Type.mono.copy(color = Ink.muted))
              Swatch(filament.color.hex)
              Column(Modifier.weight(1f)) {
                Text(filament.color.name, maxLines = 1)
                Text("${filament.material} · ${filament.slot}", style = Type.muted, maxLines = 1)
              }
              Text("%.1f g".format(java.util.Locale.ROOT, job.grams.getOrElse(index) { 0.0 }), style = Type.mono.copy(color = Ink.muted))
            }
          }
          job.job.warnings.forEach { Text(it, style = Type.muted) }
        }
      }
      if (state.sent.isNotEmpty()) Text("In ${state.driverName}, choose the printer and start it there.", style = Type.muted)
    }
    if (resolution.ready) {
      if (sliced == null) Notice(listOf("Ready to print", "Every job has a printer, a recipe and a material for each color."), Tone.Good)
    } else {
      Notice(listOf("Not ready to print. Still to set up in the web app:") + (resolution.problems + resolution.settingsProblems).map { "• $it" }, Tone.Warning)
    }
  }
}

@Composable
private fun Choice(label: String, chosen: Boolean, onClick: () -> Unit) {
  val shape = RoundedCornerShape(7.dp)
  Row(
    Modifier.fillMaxWidth().clip(shape)
      .background(if (chosen) Ink.accent.copy(alpha = 0.08f) else Color.Transparent)
      .border(1.dp, if (chosen) Ink.accent else Ink.border, shape)
      .clickable(role = Role.RadioButton, onClick = onClick)
      .semantics { selected = chosen; contentDescription = "Colorway: $label" }
      .padding(horizontal = 10.dp, vertical = 8.dp),
  ) {
    Text(label, style = Type.body.copy(color = if (chosen) Ink.accentText else Ink.text), maxLines = 1)
  }
}
