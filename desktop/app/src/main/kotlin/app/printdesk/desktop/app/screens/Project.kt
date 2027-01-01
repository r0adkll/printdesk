package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.ui.text.TextStyle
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.NotReady
import app.printdesk.desktop.SliceChanged
import app.printdesk.desktop.requireIntact
import app.printdesk.desktop.Solid
import app.printdesk.model.MeshPack
import app.printdesk.desktop.OptionEdit
import app.printdesk.desktop.withChoice
import app.printdesk.desktop.toggleColor
import app.printdesk.desktop.toggleMaterial
import app.printdesk.desktop.withDefault
import app.printdesk.desktop.MachineLook
import app.printdesk.desktop.SlicedJob
import app.printdesk.desktop.app.Command
import app.printdesk.desktop.app.RunChoices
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
import app.printdesk.model.Material
import app.printdesk.status.MachineStatus
import app.printdesk.status.Machines
import app.printdesk.model.OptionKind
import app.printdesk.model.offered
import app.printdesk.desktop.app.ui.Select
import app.printdesk.model.Project
import app.printdesk.model.ProjectOption
import app.printdesk.model.Recipe
import app.printdesk.model.SaveColorway
import app.printdesk.model.Resolution
import app.printdesk.model.ResolveRequest
import com.slack.circuit.runtime.CircuitUiEvent
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One project, in two modes. Print: choose a colorway, see what would print, slice it, and hand the
 * result to the printer app. Configure: what each slot is printed in, each job's recipe, the colorways (D77).
 */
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
    val mode: Mode = Mode.Print,
    /** What the editor chooses among; null until it has been fetched. */
    val setup: Setup? = null,
    /** The part of the project in hand in the editor; null for the first one. */
    val part: Part? = null,
    /** Why the last change in the editor was not made. */
    val refusal: String? = null,
    val saving: Boolean = false,
    /** This run's own answers, by option name, over the colorway's: a variant, or a slot's color. */
    val picks: Map<String, String> = emptyMap(),
    /** The printer chosen for a job, by job name; a job not named gets the server's pick. */
    val printers: Map<String, String> = emptyMap(),
    /** True when the stage shows a job as a model to turn, in place of the flat picture. */
    val model: Boolean = false,
    /** The job whose model is shown; null for the first that prints. */
    val modelJob: String? = null,
    val solid: Solid? = null,
    /** Why there is no model to show, when there is none. */
    val modelNote: String? = null,
    /** Reads what the job's printer has loaded, for the check before sending. */
    val look: suspend (SlicedJob) -> List<MachineLook>? = { null },
    /** The machines there are; null while that is not known, or when the server has no such thing. */
    val machines: Machines? = null,
    /** What the machines of each printer last said, by printer id. A printer not here has not been read. */
    val readings: Map<String, PrinterReading> = emptyMap(),
    val eventSink: (Event) -> Unit,
  ) : CircuitUiState

  /** The machines of one printer as last read, and whether they are being read now. [problem] is why they could not be. */
  data class PrinterReading(val reading: Boolean, val statuses: List<MachineStatus>? = null, val problem: String? = null)

  enum class Mode { Print, SetUp }

  data class Setup(val colors: List<app.printdesk.model.Color>, val materials: List<Material>, val recipes: List<Recipe>, val printers: List<app.printdesk.model.Printer> = emptyList())

  sealed interface Part {
    data class Slot(val name: String) : Part
    data class Job(val name: String) : Part
    data class Colorway(val id: String) : Part
    data object NewColorway : Part
    /** A choice between jobs, such as a variant. */
    data class Choice(val name: String) : Part
    data object NewChoice : Part
  }

  sealed interface Run {
    data object Idle : Run
    data class Slicing(val message: String) : Run
    data class Sliced(val jobs: List<SlicedJob>) : Run
    data class Failed(val lines: List<String>) : Run
  }

  sealed interface Event : CircuitUiEvent {
    data class Colorway(val id: String?) : Event
    /** Answer one option for this run only. */
    data class Choose(val option: String, val value: String) : Event
    /** Print a job on this printer; null leaves the pick to the server. */
    data class Printer(val job: String, val printerId: String?) : Event
    /** Show the stage as a model to turn, or as the flat picture. */
    data class Model(val on: Boolean) : Event
    data class ModelJob(val jobId: String) : Event
    /** [fresh] slices each job anew, whatever was sliced before. */
    data class Slice(val fresh: Boolean = false) : Event
    data class Send(val jobId: String) : Event
    data object Reload : Event
    /** Read the machines of the run's printers again. */
    data object ReadMachines : Event
    data object OpenMachines : Event
    data object Back : Event
    data class Mode(val mode: ProjectScreen.Mode) : Event
    data class Pick(val part: Part) : Event
    data class ToggleMaterial(val slot: String, val materialId: String) : Event
    data class ToggleColor(val slot: String, val colorId: String) : Event
    data class Default(val slot: String, val colorId: String) : Event
    /** Adds a choice between jobs, or changes the one named [replacing]. */
    data class SaveChoice(val replacing: String?, val choice: ProjectOption) : Event
    data class DeleteChoice(val name: String) : Event
    data class Recipe(val job: String, val recipeId: String?) : Event
    /** Show the picture, and what would print, for choices that are not saved yet; null goes back to the chosen colorway. */
    data class Try(val choices: Map<String, String>?) : Event
    data class SaveColorway(val id: String?, val name: String, val choices: Map<String, String>) : Event
    data class DeleteColorway(val id: String) : Event
  }
}

class ProjectPresenter(private val screen: ProjectScreen, private val navigator: Navigator, private val services: Services) : Presenter<ProjectScreen.State> {
  @Composable
  override fun present(): ProjectScreen.State {
    val session = services.session ?: return ProjectScreen.State(null, null, null, null, ProjectScreen.Run.Idle, emptySet(), null, services.driver.name, "Not connected.") {}
    var project by remember { mutableStateOf<Project?>(null) }
    // The run starts as it was last left for this project, in this sitting.
    val left = remember { services.runChoices[screen.projectId] ?: RunChoices() }
    var colorway by remember { mutableStateOf(left.colorway) }
    // Counts every change to what would be sliced, so that a slice still running for the old choices is not shown as the new ones'.
    var asked by remember { mutableIntStateOf(0) }
    var resolution by remember { mutableStateOf<Resolution?>(null) }
    var picture by remember { mutableStateOf<Picture?>(null) }
    var run by remember { mutableStateOf<ProjectScreen.Run>(ProjectScreen.Run.Idle) }
    var sent by remember { mutableStateOf(emptySet<String>()) }
    var sending by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var load by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ProjectScreen.Mode.Print) }
    var setup by remember { mutableStateOf<ProjectScreen.Setup?>(null) }
    var part by remember { mutableStateOf<ProjectScreen.Part?>(null) }
    var refusal by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableIntStateOf(0) }
    var draft by remember { mutableStateOf<Map<String, String>?>(null) }
    var picks by remember { mutableStateOf(left.picks) }
    var printers by remember { mutableStateOf(left.printers) }
    LaunchedEffect(colorway, picks, printers) { services.runChoices[screen.projectId] = RunChoices(colorway, picks, printers) }
    var model by remember { mutableStateOf(false) }
    var modelJob by remember { mutableStateOf<String?>(null) }
    var solid by remember { mutableStateOf<Solid?>(null) }
    var modelNote by remember { mutableStateOf<String?>(null) }
    // Changes are made one after another, each starting from what the last one left.
    val changes = remember { Mutex() }
    val scope = rememberCoroutineScope()

    /** Makes one change on the server. [action] answers the project as it is afterwards, or null when nothing changed. */
    fun change(action: (Project) -> Project?) {
      scope.launch {
        changes.withLock {
          val current = project ?: return@withLock
          saving++
          refusal = null
          try {
            withContext(services.io) { action(current) }?.let { project = it }
          } catch (e: Exception) {
            refusal = e.message ?: "The server did not take the change."
          } finally {
            saving--
          }
        }
      }
    }
    fun options(edit: (List<ProjectOption>, ProjectScreen.Setup) -> OptionEdit) = change { current ->
      val among = setup ?: return@change null
      when (val result = edit(current.options, among)) {
        is OptionEdit.Refuse -> { refusal = result.why; null }
        is OptionEdit.Save -> if (result.options == current.options) null else session.editor.saveOptions(current.id, result.options)
      }
    }

    // The editor's lists are fetched when it is first opened, and again on reload.
    // The model follows the job being looked at; a job that stops printing gives way to the first that does.
    val printing = resolution?.jobs.orEmpty()
    val looking = printing.firstOrNull { it.jobId == modelJob } ?: printing.firstOrNull()
    LaunchedEffect(model, looking?.jobId, project?.versions?.lastOrNull()?.id) {
      solid = null
      modelNote = null
      val current = project
      if (!model || current == null || looking == null) return@LaunchedEffect
      try {
        val pack = withContext(services.io) { session.api.mesh(current.id, looking.jobId) }
        if (pack == null) modelNote = "The server sent no model for this job. If it has not been updated since models were added, update it."
        else solid = withContext(services.io) { Solid(MeshPack.decode(pack)) }
      } catch (e: Exception) {
        modelNote = e.message ?: "The model could not be loaded."
      }
    }

    // Printing uses them too, to offer each slot's colors; only the editor cannot do without.
    LaunchedEffect(load, mode) {
      try {
        setup = withContext(services.io) { ProjectScreen.Setup(session.editor.colors(), session.editor.materials(), session.editor.recipes(), runCatching { session.presets.printers() }.getOrDefault(emptyList())) }
      } catch (e: Exception) {
        if (mode == ProjectScreen.Mode.SetUp) error = e.message ?: "The colors, materials and recipes could not be loaded."
      }
    }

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

    // The list comes with the page and with Reload. It only says which machines there are, and contacts none.
    var listed by remember { mutableStateOf<Pair<Int, Machines?>?>(null) }
    LaunchedEffect(load) {
      // Without it the page is as it was before there were machines.
      val found = try { withContext(services.io) { session.machines.machines() } } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
      listed = load to found
    }

    // Reading connects to each machine, so each printer in use is read once in a visit, one chosen
    // later when it is chosen, and all of those in use again only when asked (D98).
    var readings by remember { mutableStateOf(emptyMap<String, ProjectScreen.PrinterReading>()) }
    var reread by remember { mutableIntStateOf(0) }
    // Outside the effect below, so that a reading is not given up when the printers in use change.
    val reads = remember { HashMap<String, Job>() }
    fun read(id: String) {
      reads[id]?.cancel()
      readings = readings + (id to ProjectScreen.PrinterReading(true, readings[id]?.statuses))
      reads[id] = scope.launch {
        val result = try {
          ProjectScreen.PrinterReading(false, runInterruptible(services.io) { session.api.machineStatuses(id) }.orEmpty())
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          ProjectScreen.PrinterReading(false, problem = e.message ?: "the server did not answer")
        }
        readings = readings + (id to result)
      }
    }
    LaunchedEffect(load, reread) {
      val machines = snapshotFlow { listed }.first { it?.first == load }?.second
      if (machines == null || machines.statusUnavailable != null) {
        reads.values.forEach { it.cancel() }
        reads.clear()
        readings = emptyMap()
        return@LaunchedEffect
      }
      // The first round is the one asked for, so it reads every printer in use; later ones only the new.
      var all = true
      snapshotFlow { resolution?.jobs?.mapNotNull { printers[it.name] ?: it.printer?.id }?.toSet() }.filterNotNull().collect { using ->
        for (id in using) if (machines.machines.any { it.printerId == id } && (all || id !in readings)) read(id)
        all = false
      }
    }

    // What would print, and its picture, follow the chosen colorway. A slice made for other colours no longer applies.
    LaunchedEffect(project, colorway, draft, picks, printers) {
      val current = project ?: return@LaunchedEffect
      run = ProjectScreen.Run.Idle
      sent = emptySet()
      asked++
      // An answer for an option the project no longer has is dropped.
      val own = picks.filterKeys { name -> current.options.any { it.name == name } }
      if (own != picks) { picks = own; return@LaunchedEffect }
      val request = draft?.let { ResolveRequest(choices = it) } ?: ResolveRequest(colorway = colorway, choices = picks, printers = printers)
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
          Command.Machines -> navigator.resetRoot(MachinesScreen)
          Command.Primary -> services.chrome.act()
          Command.Disconnect -> {
            services.disconnect()
            navigator.resetRoot(ConnectScreen)
          }
        }
      }
    }

    return ProjectScreen.State(project, colorway, resolution, picture, run, sent, sending, services.driver.name, error, mode, setup, part, refusal, saving > 0, picks, printers, model, looking?.jobId, solid, modelNote, services::lookAtMachines, listed?.second, readings) { event ->
      when (event) {
        is ProjectScreen.Event.Model -> model = event.on
        is ProjectScreen.Event.ModelJob -> modelJob = event.jobId
        is ProjectScreen.Event.Printer -> printers = if (event.printerId == null) printers - event.job else printers + (event.job to event.printerId)
        is ProjectScreen.Event.Choose -> picks = picks + (event.option to event.value)
        is ProjectScreen.Event.Mode -> { mode = event.mode; draft = null; refusal = null }
        is ProjectScreen.Event.Pick -> {
          part = event.part
          draft = null
          refusal = null
          // The colorway in hand is the one whose picture and readiness are shown.
          (event.part as? ProjectScreen.Part.Colorway)?.let { colorway = it.id }
        }
        is ProjectScreen.Event.Try -> draft = event.choices
        is ProjectScreen.Event.ToggleMaterial -> options { all, among -> among.materials.firstOrNull { it.id == event.materialId }?.let { all.toggleMaterial(event.slot, it, among.colors) } ?: OptionEdit.Save(all) }
        is ProjectScreen.Event.ToggleColor -> options { all, among -> among.colors.firstOrNull { it.id == event.colorId }?.let { all.toggleColor(event.slot, it, among.colors) } ?: OptionEdit.Save(all) }
        is ProjectScreen.Event.Default -> options { all, _ -> all.withDefault(event.slot, event.colorId) }
        is ProjectScreen.Event.SaveChoice -> change { current ->
          when (val result = current.options.withChoice(event.choice, event.replacing)) {
            is OptionEdit.Refuse -> { refusal = result.why; null }
            is OptionEdit.Save -> session.editor.saveOptions(current.id, result.options).also { part = ProjectScreen.Part.Choice(event.choice.name) }
          }
        }
        is ProjectScreen.Event.DeleteChoice -> change { current ->
          session.editor.saveOptions(current.id, current.options.filter { it.name != event.name }).also { part = null }
        }
        is ProjectScreen.Event.Recipe -> change { current ->
          session.editor.saveJobRecipes(current.id, if (event.recipeId == null) current.jobRecipes - event.job else current.jobRecipes + (event.job to event.recipeId))
        }
        is ProjectScreen.Event.SaveColorway -> change { current ->
          val saved = session.editor.saveColorway(current.id, event.id, SaveColorway(event.name.trim(), event.choices))
          // Once it is there, it is the one in hand and the one being shown.
          part = ProjectScreen.Part.Colorway(saved.id)
          colorway = saved.id
          draft = null
          session.editor.project(current.id)
        }
        is ProjectScreen.Event.DeleteColorway -> change { current ->
          session.editor.deleteColorway(current.id, event.id)
          if (colorway == event.id) colorway = null
          part = null
          draft = null
          session.editor.project(current.id)
        }
        // A colorway is a whole set of answers; choosing one starts again from it.
        is ProjectScreen.Event.Colorway -> { colorway = event.id; picks = emptyMap() }
        ProjectScreen.Event.Back -> navigator.pop()
        ProjectScreen.Event.Reload -> load++
        ProjectScreen.Event.ReadMachines -> reread++
        ProjectScreen.Event.OpenMachines -> navigator.resetRoot(MachinesScreen)
        is ProjectScreen.Event.Slice -> {
          val current = project
          if (current != null && run !is ProjectScreen.Run.Slicing) {
            val chosen = current.colorways.firstOrNull { it.id == colorway }
            run = ProjectScreen.Run.Slicing("Getting ready…")
            sent = emptySet()
            // The printer app takes a while to be ready for a file; let it start while the slicer works.
            scope.launch { withContext(services.io) { runCatching { services.driver.prepare() } } }
            val mine = asked
            scope.launch {
              val result = try {
                val own = picks
                val on = printers
                val jobs = withContext(services.io) { services.dispatcher(session, event.fresh).prepare(current, chosen, choices = own, printers = on) { if (asked == mine) run = ProjectScreen.Run.Slicing(it) } }
                // The queue says what was asked for: the colorway, then this run's own answers.
                val asked = listOfNotNull(chosen?.name) + own.map { (option, value) -> setup?.colors?.firstOrNull { it.id == value && current.options.any { o -> o.name == option && o.kind == OptionKind.COLOR } }?.name ?: value }
                services.enqueue(current, asked.joinToString(" · ").ifEmpty { null }, jobs)
                ProjectScreen.Run.Sliced(jobs)
              } catch (e: NotReady) {
                ProjectScreen.Run.Failed(listOf("Not ready to print. Still to set up:") + e.reasons.map { "• $it" })
              } catch (e: Exception) {
                ProjectScreen.Run.Failed(listOf(e.message ?: "Slicing failed."))
              }
              // Shown only if nothing was changed meanwhile; what was sliced is in the queue either way.
              if (asked == mine) run = result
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
                withContext(services.io) { if (queued != null) services.send(queued) else { job.requireIntact(); services.driver.send(job) } }
                sent = sent + event.jobId
              } catch (e: SliceChanged) {
                error = e.message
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
    note = slicing?.message ?: if (state.saving) "Saving…" else null,
    action = when {
      // Slicing belongs to printing; the editor saves as it goes.
      state.mode == ProjectScreen.Mode.SetUp -> null
      resolution == null -> null
      slicing != null -> "Slicing…"
      else -> "Slice ${count(resolution.jobs.size, "job")}"
    },
    enabled = resolution?.ready == true && slicing == null && resolution.jobs.isNotEmpty(),
    onAction = { state.eventSink(ProjectScreen.Event.Slice()) },
  )
  if (project == null) {
    Column(modifier.fillMaxSize().padding(Space.l)) {
      state.error?.let { Notice(listOf(it), Tone.Bad) } ?: Text("Loading…", style = Type.muted)
    }
    return
  }
  Column(modifier.fillMaxSize()) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Segments(listOf(ProjectScreen.Mode.Print to "Print", ProjectScreen.Mode.SetUp to "Configure"), state.mode) { state.eventSink(ProjectScreen.Event.Mode(it)) }
      Text(if (state.mode == ProjectScreen.Mode.Print) "Start from a colorway, change the variant or a color for this run, then slice." else "Slots, jobs and colorways. Changes are saved as you make them.", style = Type.muted, maxLines = 1)
    }
    Divider()
    if (state.mode == ProjectScreen.Mode.SetUp) SetupUi(state, project, Modifier.weight(1f)) else PrintUi(state, project, Modifier.weight(1f))
  }
}

@Composable
private fun PrintUi(state: ProjectScreen.State, project: Project, modifier: Modifier = Modifier) {
  Row(modifier.fillMaxSize()) {
    Column(Modifier.weight(1f).fillMaxHeight()) {
      // The stage: the project as it will look in the chosen colors.
      Box(Modifier.weight(1f).fillMaxWidth().heightIn(min = 160.dp), contentAlignment = Alignment.Center) {
        if (state.model) ModelStage(state) else PictureBox(state.picture, "${project.name} in the chosen colors", Modifier.fillMaxSize().padding(Space.xl))
        Box(Modifier.align(Alignment.TopStart).padding(Space.m)) {
          Segments(listOf(false to "Picture", true to "3D"), state.model) { state.eventSink(ProjectScreen.Event.Model(it)) }
        }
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

/** A job as a model to turn, in the colors chosen, with the other jobs a press away. */
@Composable
private fun ModelStage(state: ProjectScreen.State) {
  val jobs = state.resolution?.jobs.orEmpty()
  val solid = state.solid
  var reset by remember { mutableIntStateOf(0) }
  // A lighter ground than the window's, so that dark colors stand out against it.
  Box(Modifier.fillMaxSize().background(Color(0xFF24272D))) {
    if (solid != null) {
      val shades = state.resolution?.slots.orEmpty().associate { it.slotId to it.color?.hex }
      val colors = solid.slots.map { slot -> shades[slot]?.removePrefix("#")?.toIntOrNull(16) ?: 0x8A8F98 }
      ModelView(solid, colors, "Model of ${jobs.firstOrNull { it.jobId == state.modelJob }?.name ?: "the job"}, drag to turn", reset, Modifier.fillMaxSize())
    } else {
      Text(state.modelNote ?: if (jobs.isEmpty()) "Nothing prints with these choices." else "Loading the model…", Modifier.align(Alignment.Center).padding(Space.xl), style = Type.muted)
    }
    Row(Modifier.align(Alignment.TopEnd).padding(Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
      if (jobs.size > 1) for (job in jobs) Chip(job.name, on = job.jobId == state.modelJob) { state.eventSink(ProjectScreen.Event.ModelJob(job.jobId)) }
      if (solid != null) Button("Reset view", { reset++ })
    }
    if (solid != null) Text("Drag to turn · scroll to zoom · ${"%,d".format(java.util.Locale.ROOT, solid.triangles)} triangles", Modifier.align(Alignment.BottomStart).padding(Space.m), style = Type.label)
  }
}

/** What prints, one row a job. After slicing, each row gains its time, its filament and the hand-off. */
@Composable
private fun JobsTable(state: ProjectScreen.State) {
  val sliced = (state.run as? ProjectScreen.Run.Sliced)?.jobs.orEmpty().associateBy { it.job.jobId }
  // Before slicing there is a job and its printer to see and choose, so those two share the width.
  // Once sliced, the printer is settled and the room goes to time, filament and the hand-off.
  val done = sliced.isNotEmpty()
  // The slice whose check is open. It closes by itself if that slice is put aside.
  var checking by remember { mutableStateOf<SlicedJob?>(null) }
  sliced.values.firstOrNull { it === checking }?.let { made ->
    PreflightDialog(made, state.driverName, state.look, onSend = { checking = null; state.eventSink(ProjectScreen.Event.Send(made.job.jobId)) }, onClose = { checking = null })
  }
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    // The job's name always keeps a readable width. When the rest would squeeze it, the hand-off's
    // label is shortened and the time and filament share a column.
    val tight = done && maxWidth - Space.l * 2 < NAME_MIN + PRINTER_WIDTH + TIME_WIDTH + FILAMENT_WIDTH + ACTION_WIDTH + Space.m * 4
    // The machines have their own place under the jobs, which scroll above them.
    Column(Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
      JobRows(state, sliced, done, tight, Modifier.weight(1f, fill = false), onCheck = { checking = it })
      RunMachines(state)
    }
  }
}

@Composable
private fun JobRows(state: ProjectScreen.State, sliced: Map<String, SlicedJob>, done: Boolean, tight: Boolean, modifier: Modifier, onCheck: (SlicedJob) -> Unit) {
  val actionWidth = if (tight) SHORT_ACTION_WIDTH else ACTION_WIDTH
  // With many jobs the tray scrolls and the picture above keeps its room.
  Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Space.l, vertical = Space.m)) {
    Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Text("JOB", Modifier.weight(1f), style = Type.label, maxLines = 1)
      Text("PRINTER", if (done) Modifier.width(PRINTER_WIDTH) else Modifier.weight(1f), style = Type.label)
      if (done) {
        TimeAndFilament(tight, "TIME", "FILAMENT", Type.label)
        Box(Modifier.width(actionWidth))
      }
    }
    val jobs = state.resolution?.jobs
    if (jobs == null) Text("Working out what would print…", Modifier.padding(vertical = Space.s), style = Type.muted)
    for (job in jobs.orEmpty()) {
      val made = sliced[job.jobId]
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.hover))
      Row(Modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Text(job.name, Modifier.weight(1f), style = Type.heading, maxLines = 1)
        val known = state.setup?.printers.orEmpty()
        val on = state.printerOf(job)
        if (!done) {
          Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
              if (known.size > 1) {
                // More than one printer: this job can be given one, in place of the server's pick.
                val chosen = state.printers[job.name]
                Select(
                  "Printer for ${job.name}", listOf<Pair<String?, String>>(null to (job.printer?.takeIf { chosen == null }?.name ?: "Let the server pick")) + known.map { it.id to it.name },
                  chosen, { state.eventSink(ProjectScreen.Event.Printer(job.name, it)) }, labelled = false,
                  detail = { id -> known.firstOrNull { it.id == id }?.let { state.machinesInMenu(it) } },
                )
                Text(if (chosen == null) "picked for you" else "your pick", style = Type.muted, maxLines = 1)
              } else {
                Text(job.printer?.name ?: "none yet", style = if (job.printer == null) Type.body.copy(color = Ink.warn) else Type.body, maxLines = 1)
              }
            }
            MachineNames(state, on)
          }
        } else {
          Column(Modifier.width(PRINTER_WIDTH), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (known.size > 1) {
              // Still to be changed after slicing: another printer puts the slice aside and asks for a new one.
              Select(
                "Printer for ${job.name}", listOf<Pair<String?, String>>(null to "Let the server pick") + known.map { it.id to it.name },
                state.printers[job.name] ?: job.printer?.id, { state.eventSink(ProjectScreen.Event.Printer(job.name, it)) }, labelled = false,
                detail = { id -> known.firstOrNull { it.id == id }?.let { state.machinesInMenu(it) } },
              )
            } else {
              Text(job.printer?.name ?: "none yet", style = if (job.printer == null) Type.body.copy(color = Ink.warn) else Type.body, maxLines = 1)
            }
            MachineNames(state, on)
          }
          TimeAndFilament(tight, made?.let { duration(it.printSeconds) } ?: "—", made?.let { grams(it.grams.sum()) } ?: "—", Type.mono)
          Box(Modifier.width(actionWidth), contentAlignment = Alignment.CenterEnd) {
            if (made != null) {
              val sent = job.jobId in state.sent
              if (state.sending == job.jobId) {
                val label = "Opening ${state.driverName}…"
                Button(if (tight) "Opening…" else label, {}, Modifier.semantics { contentDescription = label }, enabled = false)
              } else {
                val label = if (sent) "Open again" else "Open in ${state.driverName}"
                Button(if (tight && !sent) "Open" else label, { if (sent) state.eventSink(ProjectScreen.Event.Send(job.jobId)) else onCheck(made) }, Modifier.semantics { contentDescription = label }, kind = if (sent) ButtonKind.Quiet else ButtonKind.Primary, enabled = state.sending == null)
              }
            }
          }
        }
      }
      // A note about the row gets the row's whole width, under it.
      if (made?.reused == true) Text("Sliced earlier, and nothing it depends on has changed since.", Modifier.padding(bottom = 7.dp), style = Type.muted)
      if (made?.rearranged == true) Text("Parts were placed again to fit this printer.", Modifier.padding(bottom = 7.dp), style = Type.body.copy(color = Ink.warn))
    }
    if (done) {
      Row(Modifier.padding(top = Space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Button("Slice again", { state.eventSink(ProjectScreen.Event.Slice(fresh = true)) }, enabled = state.sending == null)
        Text("Makes each job anew, whatever was sliced before.", style = Type.muted, maxLines = 1)
      }
    }
  }
}

/** A sliced job's time and filament: a column each, or one above the other in one column when room is [tight]. */
@Composable
private fun TimeAndFilament(tight: Boolean, time: String, filament: String, style: TextStyle) {
  if (tight) {
    Column(Modifier.width(FILAMENT_WIDTH)) {
      Text(time, style = style, maxLines = 1)
      Text(filament, style = style, maxLines = 1)
    }
  } else {
    Text(time, Modifier.width(TIME_WIDTH), style = style, maxLines = 1)
    Text(filament, Modifier.width(FILAMENT_WIDTH), style = style, maxLines = 1)
  }
}

private val NAME_MIN = 140.dp
private val PRINTER_WIDTH = 132.dp
private val TIME_WIDTH = 64.dp
private val FILAMENT_WIDTH = 72.dp
/** Room for the hand-off with the printer app's name in it, and for "Open again" without. */
private val ACTION_WIDTH = 208.dp
private val SHORT_ACTION_WIDTH = 104.dp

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
    // Each choice between jobs, such as a variant: this run's answer, starting from the colorway's.
    val saved = project.colorways.firstOrNull { it.id == state.colorway }
    for (option in project.options.filter { it.kind == OptionKind.SHAPE }) {
      val now = state.picks[option.name] ?: saved?.choices?.get(option.name) ?: option.defaultChoice
      Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(option.name.uppercase(), style = Type.label)
        for (choice in option.choices) Choice(choice.name, chosen = choice.name == now, group = option.name) { state.eventSink(ProjectScreen.Event.Choose(option.name, choice.name)) }
      }
    }
    val resolution = state.resolution ?: return@Column
    val sliced = (state.run as? ProjectScreen.Run.Sliced)?.jobs
    if (sliced == null) {
      Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text("COLORS", style = Type.label)
        for (slot in resolution.slots) {
          val option = project.options.firstOrNull { it.kind == OptionKind.COLOR && it.slot == slot.name }
          val offered = option?.offered(state.setup?.colors.orEmpty()).orEmpty().sortedBy { it.name.lowercase() }
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Swatch(slot.color?.hex ?: "")
            if (option != null && offered.size > 1) {
              // More than one to choose from: this run can have another, without a colorway for it.
              Box(Modifier.weight(1f)) { ColorPick("${slot.name} color", offered, state.setup?.materials.orEmpty(), state.picks[option.name] ?: slot.color?.id) { state.eventSink(ProjectScreen.Event.Choose(option.name, it)) } }
            } else {
              Text(slot.color?.name ?: "no color yet", Modifier.weight(1f), maxLines = 1)
            }
            Text(slot.name, style = Type.muted, maxLines = 1)
          }
        }
      }
    } else {
      // Once sliced, what matters is what to load, and in which position.
      for (job in sliced) {
        Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
          Text("LOAD FOR ${job.job.jobName.uppercase()}", style = Type.label)
          for ((filament, weight) in job.toLoad()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
              Text("${filament.position}", Modifier.width(12.dp), style = Type.mono.copy(color = Ink.muted))
              Swatch(filament.color.hex)
              Column(Modifier.weight(1f)) {
                Text(filament.color.name, maxLines = 1)
                Text("${filament.material} · ${filament.slot}", style = Type.muted, maxLines = 1)
              }
              Text(grams(weight), style = Type.mono.copy(color = Ink.muted))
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
      Notice(listOf("Not ready to print. Still to set up, under Configure:") + (resolution.problems + resolution.settingsProblems).map { "• $it" }, Tone.Warning)
    }
  }
}

@Composable
private fun Choice(label: String, chosen: Boolean, group: String = "Colorway", onClick: () -> Unit) {
  val shape = RoundedCornerShape(7.dp)
  Row(
    Modifier.fillMaxWidth().clip(shape)
      .background(if (chosen) Ink.accent.copy(alpha = 0.08f) else Color.Transparent)
      .border(1.dp, if (chosen) Ink.accent else Ink.border, shape)
      .clickable(role = Role.RadioButton, onClick = onClick)
      .semantics { selected = chosen; contentDescription = "$group: $label" }
      .padding(horizontal = 10.dp, vertical = 8.dp),
  ) {
    Text(label, style = Type.body.copy(color = if (chosen) Ink.accentText else Ink.text), maxLines = 1)
  }
}
