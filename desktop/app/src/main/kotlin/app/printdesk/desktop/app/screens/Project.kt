package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.Rename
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
import app.printdesk.desktop.Solid
import app.printdesk.desktop.SEAM_MARK
import app.printdesk.desktop.seamMarks
import app.printdesk.model.MeshPack
import app.printdesk.desktop.OptionEdit
import app.printdesk.desktop.withChoice
import app.printdesk.desktop.toggleColor
import app.printdesk.desktop.toggleMaterial
import app.printdesk.desktop.withDefault
import app.printdesk.desktop.app.Command
import app.printdesk.desktop.app.KeepJobsFresh
import app.printdesk.desktop.app.NewJobSeed
import app.printdesk.desktop.app.ViewChoices
import app.printdesk.desktop.app.ui.IconButton
import app.printdesk.desktop.app.ui.Icons
import androidx.compose.ui.text.style.TextAlign
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Picture
import app.printdesk.desktop.app.ui.PictureBox
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Swatch
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.model.Material
import app.printdesk.model.OptionKind
import app.printdesk.model.offered
import app.printdesk.model.Project
import app.printdesk.model.ProjectOption
import app.printdesk.model.Recipe
import app.printdesk.model.SaveRecipe
import app.printdesk.model.SlicerId
import app.printdesk.model.presets
import app.printdesk.model.SaveColorway
import app.printdesk.model.SaveJobSeam
import app.printdesk.model.Resolution
import app.printdesk.model.ResolveRequest
import com.slack.circuit.runtime.CircuitUiEvent
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One project, in two modes. Print: look at a colorway, start a job from what is shown, and see the
 * jobs there are (D107). Configure: what each slot is printed in, each job's recipe, the colorways (D77).
 */
data class ProjectScreen(val projectId: String) : Screen {
  data class State(
    val services: Services,
    val project: Project?,
    /** The chosen colorway's id, or null for the project's defaults. */
    val colorway: String?,
    val resolution: Resolution?,
    val picture: Picture?,
    val error: String?,
    val mode: Mode = Mode.Print,
    /** What the editor chooses among; null until it has been fetched. */
    val setup: Setup? = null,
    /** The part of the project in hand in the editor; null for the first one. */
    val part: Part? = null,
    /** Why the last change in the editor was not made. */
    val refusal: String? = null,
    val saving: Boolean = false,
    /** What is looked at in place of the colorway's own answers, by option name: a variant, or a slot's color. */
    val picks: Map<String, String> = emptyMap(),
    /** True when the stage shows a job as a model to turn, in place of the flat picture. */
    val model: Boolean = false,
    /** The job whose model is shown; null for the first that prints. */
    val modelJob: String? = null,
    val solid: Solid? = null,
    /** Why there is no model to show, when there is none. */
    val modelNote: String? = null,
    /** True while the name in the toolbar is a field to change it in. */
    val renaming: Boolean = false,
    /** Why the new name was not taken. */
    val renameRefusal: String? = null,
    val eventSink: (Event) -> Unit,
  ) : CircuitUiState

  enum class Mode { Print, SetUp }

  data class Setup(val colors: List<app.printdesk.model.Color>, val materials: List<Material>, val recipes: List<Recipe>, val printers: List<app.printdesk.model.Printer> = emptyList(), val presets: List<app.printdesk.model.Preset> = emptyList())

  sealed interface Part {
    data class Slot(val name: String) : Part
    data class Job(val name: String) : Part
    data class Colorway(val id: String) : Part
    data object NewColorway : Part
    /** A choice between jobs, such as a variant. */
    data class Choice(val name: String) : Part
    data object NewChoice : Part
  }

  sealed interface Event : CircuitUiEvent {
    data class Colorway(val id: String?) : Event
    /** Turn the name into a field, or with false back into the name as it was. */
    data class Renaming(val on: Boolean) : Event
    data class Rename(val name: String) : Event
    /** Look at another answer to one option, without saving it. */
    data class Choose(val option: String, val value: String) : Event
    /** Show the stage as a model to turn, or as the flat picture. */
    data class Model(val on: Boolean) : Event
    data class ModelJob(val jobId: String) : Event
    data object Reload : Event
    /** Read the machines again. */
    data object ReadMachines : Event
    /** Put a job together, starting from what is shown. */
    data object NewJob : Event
    data class OpenJob(val jobId: String) : Event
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
    /** The slicer of a recipe, for every plate that prints with it (D114). */
    data class RecipeSlicer(val recipeId: String, val slicer: SlicerId) : Event
    /** The process preset a recipe has for a printer, of the slicer it uses. */
    data class RecipePreset(val recipeId: String, val printerId: String, val presetId: String?) : Event
    /** Hide an object's seam at a corner, or leave it as the file has it. */
    data class Seam(val seam: SaveJobSeam) : Event
    /** Show the picture, and what would print, for choices that are not saved yet; null goes back to the chosen colorway. */
    data class Try(val choices: Map<String, String>?) : Event
    data class SaveColorway(val id: String?, val name: String, val choices: Map<String, String>) : Event
    data class DeleteColorway(val id: String) : Event
  }
}

class ProjectPresenter(private val screen: ProjectScreen, private val navigator: Navigator, private val services: Services) : Presenter<ProjectScreen.State> {
  @Composable
  override fun present(): ProjectScreen.State {
    val session = services.session ?: return ProjectScreen.State(services, null, null, null, null, "Not connected.") {}
    var project by remember { mutableStateOf<Project?>(null) }
    // The page opens as it was last left for this project.
    val left = remember { services.views[screen.projectId] ?: ViewChoices() }
    var colorway by remember { mutableStateOf(left.colorway) }
    var resolution by remember { mutableStateOf<Resolution?>(null) }
    var picture by remember { mutableStateOf<Picture?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var load by remember { mutableIntStateOf(0) }
    var mode by remember { mutableStateOf(ProjectScreen.Mode.Print) }
    var setup by remember { mutableStateOf<ProjectScreen.Setup?>(null) }
    var part by remember { mutableStateOf<ProjectScreen.Part?>(null) }
    var refusal by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableIntStateOf(0) }
    var renaming by remember { mutableStateOf(false) }
    var renameRefusal by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf<Map<String, String>?>(null) }
    var picks by remember { mutableStateOf(left.picks) }
    // The page opens on the model. [view] is what the person chose, if anything: true for the model, false for the picture.
    var view by remember { mutableStateOf(if (left.picture) false else null) }
    LaunchedEffect(colorway, picks, view) { services.views[screen.projectId] = ViewChoices(colorway, picks, picture = view == false) }
    var modelJob by remember { mutableStateOf<String?>(null) }
    var solid by remember { mutableStateOf<Solid?>(null) }
    var modelNote by remember { mutableStateOf<String?>(null) }
    // The job, version and load that turned out to have no model to show. Another of any is tried afresh.
    var without by remember { mutableStateOf<Triple<String, String?, Int>?>(null) }
    // Changes are made one after another, each starting from what the last one left.
    val changes = remember { Mutex() }
    /** Counts the changes made here to recipes, which decide what a plate is sliced with. */
    var tuned by remember { mutableIntStateOf(0) }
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
    fun rename(name: String) {
      scope.launch {
        changes.withLock {
          val current = project ?: return@withLock
          if (!renaming) return@withLock
          if (name.trim() == current.name) { renaming = false; return@withLock }
          saving++
          renameRefusal = null
          try {
            val renamed = withContext(services.io) { session.editor.renameProject(current.id, name.trim()) }
            project = renamed
            services.learned(renamed)
            renaming = false
          } catch (e: Exception) {
            renameRefusal = e.message ?: "The server did not take the name."
          } finally {
            saving--
          }
        }
      }
    }
    /** Changes a recipe, which other projects may print with too. Nothing of the project itself changes, but what would print does. */
    fun recipe(id: String, edit: (Recipe) -> SaveRecipe) = change {
      // As it is now, so that nothing another window changed is put back.
      val recipe = session.editor.recipes().firstOrNull { it.id == id } ?: return@change null
      session.editor.saveRecipe(id, edit(recipe))
      setup = setup?.copy(recipes = session.editor.recipes())
      tuned++
      null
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
    // Left to itself, the stage gives way to the picture when there is no model to show.
    val wanted = looking?.let { Triple(it.jobId, project?.versions?.lastOrNull()?.id, load) }
    val nothing = if (wanted == null) resolution != null || error != null else wanted == without
    val model = view ?: !nothing
    // Where its seams were put, for the model to show.
    val marked = project?.let { current -> current.seams.filter { it.job == looking?.name } }
    LaunchedEffect(model, looking?.jobId, project?.versions?.lastOrNull()?.id, marked) {
      solid = null
      modelNote = null
      val current = project
      if (!model || current == null || looking == null) return@LaunchedEffect
      try {
        val pack = withContext(services.io) { session.api.mesh(current.id, looking.jobId) }
        if (pack == null) {
          modelNote = "The server sent no model for this plate. If it has not been updated since models were added, update it."
          without = wanted
        } else {
          val found = withContext(services.io) { Solid(MeshPack.decode(pack), current.versions.last().jobs.firstOrNull { it.id == looking.jobId }?.let { seamMarks(it, current.seams) }.orEmpty()) }
          solid = found
          if (found.triangles == 0) without = wanted
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        modelNote = e.message ?: "The model could not be loaded."
        without = wanted
      }
    }

    // Printing uses them too, to offer each slot's colors; only the editor cannot do without.
    LaunchedEffect(load, mode, services.live.settings) {
      try {
        setup = withContext(services.io) { ProjectScreen.Setup(session.editor.colors(), session.editor.materials(), session.editor.recipes(), runCatching { session.presets.printers() }.getOrDefault(emptyList()), runCatching { session.presets.presets() }.getOrDefault(emptyList())) }
      } catch (e: CancellationException) {
        throw e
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
        found?.let(services::learned)
        if (found != null && found.colorways.none { it.id == colorway }) colorway = null
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        error = e.message ?: "The project could not be loaded."
      }
    }

    // Changed elsewhere. In turn with the changes made here, so that none of them starts from a project that is out of date.
    val news = services.live.projects
    val opened = remember { news }
    var unread by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(news) {
      if (news == opened) return@LaunchedEffect
      changes.withLock {
        try {
          val found = withContext(services.io) { session.api.projects() }.firstOrNull { it.id == screen.projectId }
          project = found
          if (found != null && found.colorways.none { it.id == colorway }) colorway = null
          if (found == null) error = "This project is no longer on the server." else if (error == unread) error = null
          unread = null
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          unread = e.message ?: "The project could not be loaded."
          error = unread
        }
      }
    }

    var reread by remember { mutableIntStateOf(0) }
    KeepJobsFresh(services, load, projectId = screen.projectId)
    // The machines come with the page, and again with Reload or when asked (D98).
    KeepMachinesRead(services, load + reread)

    // What would print, and its picture, follow the chosen colorway.
    // A new name changes nothing of that.
    LaunchedEffect(project?.copy(name = ""), colorway, draft, picks, services.live.settings, tuned) {
      val current = project ?: return@LaunchedEffect
      // An answer for an option the project no longer has is dropped.
      val own = picks.filterKeys { name -> current.options.any { it.name == name } }
      if (own != picks) { picks = own; return@LaunchedEffect }
      val request = draft?.let { ResolveRequest(choices = it) } ?: ResolveRequest(colorway = colorway, choices = picks)
      try {
        resolution = withContext(services.io) { session.api.resolve(current.id, request) }
        picture = withContext(services.io) { session.api.preview(current.id, null, request) }?.let(::Picture)
      } catch (e: CancellationException) {
        throw e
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
          Command.MoveProjectUp, Command.MoveProjectDown -> Unit // The sidebar's.
          Command.Disconnect -> {
            services.disconnect()
            navigator.resetRoot(ConnectScreen)
          }
        }
      }
    }

    return ProjectScreen.State(services, project, colorway, resolution, picture, error, mode, setup, part, refusal, saving > 0, picks, model, looking?.jobId, solid, modelNote, renaming = renaming, renameRefusal = renameRefusal) { event ->
      when (event) {
        is ProjectScreen.Event.Renaming -> { renaming = event.on; renameRefusal = null }
        is ProjectScreen.Event.Rename -> rename(event.name)
        is ProjectScreen.Event.Model -> view = event.on
        // Asking for another job's model is asking for the model: it stays, whatever comes of it.
        is ProjectScreen.Event.ModelJob -> { modelJob = event.jobId; view = true }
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
        is ProjectScreen.Event.RecipeSlicer -> recipe(event.recipeId) { SaveRecipe(it.name, it.presets, event.slicer) }
        is ProjectScreen.Event.RecipePreset -> recipe(event.recipeId) { recipe ->
          val chosen = recipe.presets(recipe.engine).let { if (event.presetId == null) it - event.printerId else it + (event.printerId to event.presetId) }
          if (recipe.engine == SlicerId.BAMBU) SaveRecipe(recipe.name, chosen) else SaveRecipe(recipe.name, recipe.presets, enginePresets = recipe.enginePresets + (recipe.engine to chosen))
        }
        is ProjectScreen.Event.Seam -> change { current -> session.editor.saveSeam(current.id, event.seam) }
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
        ProjectScreen.Event.NewJob -> services.newJob = NewJobSeed(screen.projectId, ViewChoices(colorway, picks))
        is ProjectScreen.Event.OpenJob -> navigator.goTo(JobScreen(event.jobId, project?.name ?: "Project"))
      }
    }
  }
}

@Composable
fun ProjectUi(state: ProjectScreen.State, modifier: Modifier = Modifier) {
  val project = state.project
  Toolbar(
    "Projects", project?.name ?: "Project",
    note = if (state.saving) "Saving…" else null,
    // A project that is not set up yet can still be tried: the dialog says what is missing. The editor saves as it goes.
    action = if (state.mode == ProjectScreen.Mode.SetUp || project == null) null else "New job",
    onAction = { state.eventSink(ProjectScreen.Event.NewJob) },
    rename = project?.let {
      Rename(
        state.renaming, state.renameRefusal,
        start = { state.eventSink(ProjectScreen.Event.Renaming(true)) },
        cancel = { state.eventSink(ProjectScreen.Event.Renaming(false)) },
        save = { name -> state.eventSink(ProjectScreen.Event.Rename(name)) },
      )
    },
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
      Text(if (state.mode == ProjectScreen.Mode.Print) "Look at a colorway here. A new job starts from what is shown." else "Slots, plates and colorways. Changes are saved as you make them.", style = Type.muted, maxLines = 1)
    }
    Divider()
    if (state.mode == ProjectScreen.Mode.SetUp) SetupUi(state, project, Modifier.weight(1f)) else PrintUi(state, project, Modifier.weight(1f))
  }
}

@Composable
private fun PrintUi(state: ProjectScreen.State, project: Project, modifier: Modifier = Modifier) {
  Row(modifier.fillMaxSize()) {
    BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
      // With many jobs the list scrolls, and the picture above keeps its room.
      val list = maxHeight * 0.45f
      val wide = maxWidth >= 700.dp
      Column(Modifier.fillMaxSize()) {
        // The stage: the project as it will look in the chosen colors.
        Box(Modifier.weight(1f).fillMaxWidth().heightIn(min = 160.dp), contentAlignment = Alignment.Center) {
          if (state.model) ModelStage(state) else PictureBox(state.picture, "${project.name} in the chosen colors", Modifier.fillMaxSize().padding(Space.xl))
          Box(Modifier.align(Alignment.TopStart).padding(Space.m)) {
            Segments(listOf(false to "Picture", true to "3D"), state.model) { state.eventSink(ProjectScreen.Event.Model(it)) }
          }
        }
        state.error?.let { Notice(listOf(it), Tone.Bad, Modifier.padding(horizontal = Space.l, vertical = Space.s)) }
        Divider()
        ProjectJobs(state, project, wide, Modifier.heightIn(max = list))
      }
    }
    Divider(vertical = true)
    Inspector(state, project)
  }
}

/** The jobs made from this project, newest first. Pressing one opens it. */
@Composable
private fun ProjectJobs(state: ProjectScreen.State, project: Project, wide: Boolean, modifier: Modifier = Modifier) {
  val services = state.services
  val jobs = services.jobs.ofProject(project.id)
  Column(modifier) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
      Text("JOBS · ${jobs.size}", Modifier.weight(1f), style = Type.label)
      ReadAt(services.watch)
      if (services.watch.machines?.let { it.statusUnavailable == null && it.machines.isNotEmpty() } == true) IconButton(Icons.refresh, "Refresh machines", { state.eventSink(ProjectScreen.Event.ReadMachines) }, enabled = !services.watch.reading)
    }
    Divider()
    JobProblems(services, Modifier.padding(horizontal = Space.l, vertical = Space.s))
    if (jobs.isEmpty()) {
      if (services.jobs.unread == null) Text(if (services.jobs.loaded) "No jobs yet. New job makes one from what is shown." else "Loading…", Modifier.padding(horizontal = Space.l, vertical = Space.m), style = Type.muted)
      return@Column
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
      jobs.forEachIndexed { at, job ->
        if (at > 0) Divider()
        Row(
          Modifier.fillMaxWidth().clickable(role = Role.Button) { state.eventSink(ProjectScreen.Event.OpenJob(job.id)) }.semantics { contentDescription = "Open job ${job.name}" }.padding(horizontal = Space.l, vertical = 10.dp),
          verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m),
        ) {
          JobName(job, Modifier.weight(1.6f))
          Swatches(job.slots, Modifier.width(44.dp))
          TwoLines(job.platesLine(), count(job.prints.size, "print"), Modifier.weight(1.1f))
          if (wide) Text(job.machinesLine(), Modifier.weight(0.9f), style = Type.muted, maxLines = 2)
          JobStatus(job, Modifier.weight(1.3f))
          Text(ago(job.createdAtEpochMillis, services.now()), Modifier.width(76.dp), style = Type.muted.copy(textAlign = TextAlign.End), maxLines = 1)
          Text("›", style = Type.muted)
        }
      }
    }
  }
}

/** A plate as a model to turn, in the colors chosen, with the other plates a press away. */
@Composable
private fun ModelStage(state: ProjectScreen.State) {
  val jobs = state.resolution?.jobs.orEmpty()
  val solid = state.solid
  var reset by remember { mutableIntStateOf(0) }
  // A lighter ground than the window's, so that dark colors stand out against it.
  Box(Modifier.fillMaxSize().background(STAGE)) {
    if (solid != null) {
      val shades = state.resolution?.slots.orEmpty().associate { it.slotId to it.color?.hex }
      val colors = solid.slots.map { slot -> if (slot == SEAM_MARK) Ink.accent.toArgb() and 0xFFFFFF else shades[slot]?.removePrefix("#")?.toIntOrNull(16) ?: 0x8A8F98 }
      ModelView(solid, colors, "Model of ${jobs.firstOrNull { it.jobId == state.modelJob }?.name ?: "the plate"}, drag to turn", reset, Modifier.fillMaxSize())
    } else {
      Text(state.modelNote ?: if (jobs.isEmpty() && (state.resolution != null || state.error != null)) "Nothing prints with these choices." else "Loading the model…", Modifier.align(Alignment.Center).padding(Space.xl), style = Type.muted)
    }
    Row(Modifier.align(Alignment.TopEnd).padding(Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
      if (jobs.size > 1) for (job in jobs) Chip(job.name, on = job.jobId == state.modelJob) { state.eventSink(ProjectScreen.Event.ModelJob(job.jobId)) }
      if (solid != null) Button("Reset view", { reset++ })
    }
    if (solid != null) Text("Drag to turn · scroll to zoom · ${"%,d".format(java.util.Locale.ROOT, solid.triangles)} triangles" + if (SEAM_MARK in solid.slots) " · the green post is where the seam is hidden" else "", Modifier.align(Alignment.BottomStart).padding(Space.m), style = Type.label)
  }
}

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
    // Each choice between jobs, such as a variant: the answer looked at, starting from the colorway's.
    val saved = project.colorways.firstOrNull { it.id == state.colorway }
    for (option in project.options.filter { it.kind == OptionKind.SHAPE }) {
      val now = state.picks[option.name] ?: saved?.choices?.get(option.name) ?: option.defaultChoice
      Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(option.name.uppercase(), style = Type.label)
        for (choice in option.choices) Choice(choice.name, chosen = choice.name == now, group = option.name) { state.eventSink(ProjectScreen.Event.Choose(option.name, choice.name)) }
      }
    }
    val resolution = state.resolution ?: return@Column
    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
      Text("COLORS", style = Type.label)
      for (slot in resolution.slots) {
        val option = project.options.firstOrNull { it.kind == OptionKind.COLOR && it.slot == slot.name }
        val offered = option?.offered(state.setup?.colors.orEmpty()).orEmpty().sortedBy { it.name.lowercase() }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
          Swatch(slot.color?.hex ?: "")
          if (option != null && offered.size > 1) {
            // More than one to choose from: another can be looked at, without a colorway for it.
            Box(Modifier.weight(1f)) { ColorPick("${slot.name} color", offered, state.setup?.materials.orEmpty(), state.picks[option.name] ?: slot.color?.id) { state.eventSink(ProjectScreen.Event.Choose(option.name, it)) } }
          } else {
            Text(slot.color?.name ?: "no color yet", Modifier.weight(1f), maxLines = 1)
          }
          Text(slot.name, style = Type.muted, maxLines = 1)
        }
      }
    }
    if (resolution.ready) {
      Notice(listOf("Ready to print", "Every plate has a printer, a recipe and a material for each color."), Tone.Good)
    } else {
      Notice(listOf("Not ready to print. Still to set up:") + (resolution.problems + resolution.settingsProblems).map { "• $it" } + WHERE_TO_SET_UP, Tone.Warning)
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
