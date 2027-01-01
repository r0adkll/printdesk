package app.printdesk.desktop.app.screens

import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.key
import androidx.compose.foundation.layout.height
import app.printdesk.desktop.app.Divider
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.LocalPreset
import app.printdesk.desktop.PresetComparison
import app.printdesk.desktop.PresetLibrary
import app.printdesk.desktop.PresetName
import app.printdesk.desktop.SyncStatus
import app.printdesk.desktop.app.Command
import app.printdesk.desktop.app.Toolbar
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.Card
import app.printdesk.desktop.app.ui.Field
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import app.printdesk.model.SavePrinter
import app.printdesk.presets.PresetKind
import com.slack.circuit.runtime.CircuitUiEvent
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.printdesk.model.Printer
import app.printdesk.model.SlicerId
import app.printdesk.model.machinePreset

/**
 * Brings a slicer's presets to the server (D66), one slicer at a time (D114): choose your printers, and what goes with each
 * is laid out. A printer's own preset, its print settings and every preset you made are always
 * sent; the slicer's built-in filaments are sent when ticked.
 */
data object PresetsScreen : Screen {
  /** One preset. [optional] ones are sent only while [chosen]. */
  data class Line(val preset: LocalPreset, val status: SyncStatus, val optional: Boolean, val chosen: Boolean) {
    /** True when the next sync sends it. */
    val pending get() = (!optional || chosen) && (status is SyncStatus.New || status is SyncStatus.Changed)
  }

  data class Section(val printer: String, val machine: String, val settings: List<Line>, val filaments: List<Line>)

  /** A printer on the server that has no machine preset of the slicer's yet, and the ones made for its model. */
  data class Waiting(val printerId: String, val printer: String, val model: String, val fitting: List<LocalPreset>)

  data class State(
    val loading: Boolean,
    val sections: List<Section>,
    /** Presets of the user's that go with none of the printers above. */
    val others: List<Line>,
    /** Machine presets that are not printers on the server yet. */
    val addable: List<LocalPreset>,
    val search: String,
    /** What is happening right now, such as "Sending 3 of 12…". */
    val busy: String?,
    val results: List<String>,
    val error: String?,
    /** Whose presets these are. */
    val slicer: SlicerId = SlicerId.BAMBU,
    val waiting: List<Waiting> = emptyList(),
    /** Every machine preset, to choose one from for a printer that is waiting. */
    val machines: List<LocalPreset> = emptyList(),
    val eventSink: (Event) -> Unit,
  ) : CircuitUiState {
    val pending get() = (sections.flatMap { it.settings + it.filaments } + others).filter { it.pending }.distinctBy { it.preset.id }
  }

  sealed interface Event : CircuitUiEvent {
    /** Works with another slicer's presets. */
    data class Slicer(val slicer: SlicerId) : Event
    /** Makes a printer of a machine preset, or gives the preset to the printer that is waiting for one. */
    data class AddPrinter(val machine: String, val printerId: String? = null) : Event
    data class Toggle(val preset: PresetName) : Event
    data class Search(val text: String) : Event
    data object Sync : Event
    data object Reload : Event
    data object Back : Event
  }
}

class PresetsPresenter(private val navigator: Navigator, private val services: Services) : Presenter<PresetsScreen.State> {
  /** What one look at the slicer and the server found. */
  private class Found(val library: PresetLibrary, val sections: List<PresetsScreen.Section>, val others: List<PresetsScreen.Line>, val addable: List<LocalPreset>, val onServer: Set<PresetName>, val waiting: List<PresetsScreen.Waiting>, val machines: List<LocalPreset>, val printers: List<Printer>)

  @Composable
  override fun present(): PresetsScreen.State {
    val session = services.session ?: return PresetsScreen.State(false, emptyList(), emptyList(), emptyList(), "", null, emptyList(), "Not connected.", eventSink = {})
    var found by remember { mutableStateOf<Found?>(null) }
    var slicer by remember { mutableStateOf(SlicerId.BAMBU) }
    /** The ticks of each slicer: two may have a preset of one name. */
    var ticks by remember { mutableStateOf(emptyMap<SlicerId, Set<PresetName>>()) }
    val chosen = ticks[slicer].orEmpty()
    var search by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf(emptyList<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var load by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    // Sending presets is a change of the settings for each, and is followed by a look of its own.
    var settings by remember { mutableIntStateOf(services.live.settings) }
    if (busy == null && settings != services.live.settings) settings = services.live.settings
    LaunchedEffect(load, settings, slicer) {
      error = null
      val of = slicer
      try {
        val looked = withContext(services.io) {
          val library = services.library(of)
          val presets = session.presets.presets()
          val compare = PresetComparison(library, session.presets, presets)
          val machineNameById = presets.filter { it.kind == app.printdesk.model.PresetKind.MACHINE }.associate { it.id to it.name }
          val printers = session.presets.printers()
          val statuses = HashMap<PresetName, SyncStatus>()
          fun line(preset: LocalPreset, optional: Boolean) = PresetsScreen.Line(preset, statuses.getOrPut(preset.id) { compare.status(preset) }, optional, chosen = false)

          val sections = printers.mapNotNull { printer ->
            val with = machineNameById[printer.machinePreset(of)]?.let(library::forMachine) ?: return@mapNotNull null
            PresetsScreen.Section(
              printer.name, with.machine.name,
              settings = (listOf(with.machine) + with.process).map { line(it, optional = false) },
              filaments = with.filaments.map { line(it, optional = !it.custom) },
            )
          }
          val placed = sections.flatMap { it.settings + it.filaments }.map { it.preset.id }.toSet()
          val others = library.custom().filter { it.id !in placed }.map { line(it, optional = false) }
          val taken = sections.map { it.machine }.toSet()
          val onServer = sections.flatMap { it.filaments }.filter { it.optional && compare.isOnServer(it.preset) }.map { it.preset.id }.toSet()
          val machines = library.machines()
          val models = if (printers.all { it.machinePreset(of) != null }) emptyMap() else machines.associateWith(library::modelOf)
          val waiting = printers.filter { it.machinePreset(of) == null }.map { printer -> PresetsScreen.Waiting(printer.id, printer.name, printer.model, machines.filter { models[it] == printer.model }) }
          Found(library, sections, others, machines.filter { it.name !in taken }, onServer, waiting, machines, printers)
        }
        // Built-in filaments already on the server stay ticked; ticks made since the last look are kept.
        ticks = ticks + (of to ticks[of].orEmpty() + looked.onServer)
        found = looked
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        found = null
        error = e.message ?: "The presets could not be read."
      }
    }

    LaunchedEffect(Unit) {
      services.commands.collect { command ->
        when (command) {
          Command.Reload -> load++
          Command.Back -> navigator.resetRoot(ProjectsScreen)
          Command.Primary -> services.chrome.act()
          Command.Presets -> Unit
          Command.Machines -> navigator.resetRoot(MachinesScreen)
          Command.MoveProjectUp, Command.MoveProjectDown -> Unit // The sidebar's.
          Command.Disconnect -> {
            services.disconnect()
            navigator.resetRoot(ConnectScreen)
          }
        }
      }
    }

    fun PresetsScreen.Line.marked() = copy(chosen = preset.id in chosen)
    val current = found?.takeIf { it.library.slicer == slicer }
    val state = PresetsScreen.State(
      loading = current == null && error == null,
      sections = current?.sections.orEmpty().map { it.copy(filaments = it.filaments.map { line -> line.marked() }) },
      others = current?.others.orEmpty(),
      addable = current?.addable.orEmpty(),
      search = search,
      busy = busy,
      results = results,
      error = error,
      slicer = slicer,
      waiting = current?.waiting.orEmpty(),
      machines = current?.machines.orEmpty(),
      eventSink = {},
    )
    return state.copy(eventSink = { event ->
      when (event) {
        PresetsScreen.Event.Back -> navigator.resetRoot(ProjectsScreen)
        PresetsScreen.Event.Reload -> { results = emptyList(); load++ }
        is PresetsScreen.Event.Search -> search = event.text
        is PresetsScreen.Event.Toggle -> ticks = ticks + (slicer to if (event.preset in chosen) chosen - event.preset else chosen + event.preset)
        is PresetsScreen.Event.Slicer -> if (busy == null && event.slicer != slicer) { slicer = event.slicer; results = emptyList(); error = null }
        is PresetsScreen.Event.AddPrinter -> {
          val waiting = current?.printers?.firstOrNull { it.id == event.printerId }
          val machine = (if (waiting == null) current?.addable else current.machines)?.firstOrNull { it.name == event.machine }
          if (current != null && machine != null && busy == null) {
            busy = "Adding ${machine.name}…"
            results = emptyList()
            scope.launch {
              try {
                withContext(services.io) {
                  val preset = session.presets.save(current.library.prepare(machine)).preset.id
                  val name = waiting?.name ?: machine.name
                  val model = waiting?.model ?: current.library.modelOf(machine) ?: machine.name
                  // What the printer has of the other slicers stays as it is.
                  val printer = if (slicer == SlicerId.BAMBU) SavePrinter(name, model, preset) else SavePrinter(name, model, waiting?.machinePreset, waiting?.enginePresets.orEmpty() + (slicer to preset))
                  if (waiting == null) session.presets.addPrinter(printer) else session.presets.savePrinter(waiting.id, printer)
                }
                results = listOf((if (waiting == null) "Added ${machine.name} as a printer." else "${waiting.name} now has ${slicer.label}'s preset ${machine.name}.") + " Its print settings and your filaments for it are ready to review.")
              } catch (e: Exception) {
                error = "${machine.name} was not added: ${e.message ?: e::class.simpleName}"
              }
              busy = null
              load++
            }
          }
        }
        PresetsScreen.Event.Sync -> {
          val sending = state.pending
          if (current != null && busy == null && sending.isNotEmpty()) {
            scope.launch {
              val failures = mutableListOf<String>()
              var sent = 0
              sending.forEachIndexed { index, line ->
                busy = "Sending ${index + 1} of ${sending.size}: ${line.preset.name}"
                try {
                  withContext(services.io) { session.presets.save(current.library.prepare(line.preset)) }
                  sent++
                } catch (e: Exception) {
                  failures += "${line.preset.name} was not sent: ${e.message ?: e::class.simpleName}"
                }
              }
              results = listOf("Sent ${count(sent, "preset")}.") + failures
              busy = null
              load++
            }
          }
        }
      }
    })
  }
}

/** A status in plain words, and how loudly to say it. [full] spells out every changed setting. */
private fun describe(status: SyncStatus, full: Boolean = false): Pair<String, Tone> = when (status) {
  SyncStatus.New -> "Will be added" to Tone.Good
  SyncStatus.UpToDate -> "On server" to Tone.Plain
  is SyncStatus.Unreadable -> "Can't be read" to Tone.Bad
  is SyncStatus.Changed -> {
    val shown = (if (full) status.changes else status.changes.take(2)).joinToString("; ") { change ->
      if (change.before == null && change.after == null) change.key else "${change.key} ${change.before ?: "unset"} → ${change.after ?: "unset"}"
    }
    val more = status.changes.size - 2
    ("Changed · $shown" + if (!full && more > 0) "; and $more more" else "") to Tone.Warning
  }
}

private fun toneColor(tone: Tone) = when (tone) { Tone.Good -> Ink.accentText; Tone.Warning -> Ink.warn; Tone.Bad -> Ink.danger; Tone.Plain -> Ink.ok }

private val MATERIALS = listOf("PLA", "PETG", "TPU", "ABS", "ASA", "PVA", "PET", "PA", "PC", "PPS", "PPA", "PP", "PE", "HIPS", "BVOH", "EVA")

/** The material a filament preset is for, read off its name; blank when the name does not say. */
private fun materialOf(name: String): String {
  val words = name.uppercase().split(Regex("[^A-Z0-9+]+"))
  if ("SUPPORT" in words) return "SUP"
  if (words.any { Regex("PA(\\d+|HT)").matches(it) }) return "PA"
  return MATERIALS.firstOrNull { it in words } ?: ""
}

private enum class Tab { Filaments, Settings, Machine }
private enum class Show { InUse, Yours, All }
private const val OTHERS = "\u0000others"

@Composable
fun PresetsUi(state: PresetsScreen.State, modifier: Modifier = Modifier) {
  var reviewing by remember { mutableStateOf(false) }
  var adding by remember { mutableStateOf(false) }
  // The printer that a machine preset is being chosen for, by id.
  var filling by remember { mutableStateOf<String?>(null) }
  var chosen by remember { mutableStateOf<String?>(null) }
  // Kept up here so that a reload, which empties the screen for a moment, does not lose the user's place.
  val tab = remember { mutableStateOf(Tab.Filaments) }
  val show = remember { mutableStateOf(Show.InUse) }
  val pending = state.pending
  if (pending.isEmpty() && reviewing) reviewing = false
  Toolbar(
    *(if (reviewing) arrayOf("Presets", "Review") else arrayOf("Presets")),
    note = state.busy,
    action = when {
      pending.isEmpty() -> "Nothing to send"
      reviewing -> "Send ${count(pending.size, "preset")}"
      else -> "Review ${count(pending.size, "change")}…"
    },
    enabled = pending.isNotEmpty() && state.busy == null,
    onAction = { if (reviewing) { reviewing = false; state.eventSink(PresetsScreen.Event.Sync) } else reviewing = true },
  )
  val slicers: @Composable () -> Unit = {
    Segments(SlicerId.all.map { it to it.label }, state.slicer) { adding = false; filling = null; reviewing = false; state.eventSink(PresetsScreen.Event.Slicer(it)) }
  }
  if (state.loading || (state.error != null && state.machines.isEmpty())) {
    Row(modifier.fillMaxSize()) {
      Column(Modifier.width(250.dp).fillMaxHeight().padding(Space.m)) { slicers() }
      Divider(vertical = true)
      Column(Modifier.weight(1f).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        state.error?.let { Notice(listOf(it), Tone.Bad) } ?: Text("Reading ${state.slicer.label}'s presets and the server's…", style = Type.muted)
      }
    }
    return
  }
  if (reviewing) {
    Review(pending, modifier) { reviewing = false }
    return
  }
  val section = state.sections.firstOrNull { it.printer == chosen } ?: state.sections.firstOrNull().takeIf { chosen != OTHERS }
  // With no printer yet, the first thing to do is to add one.
  val waiting = state.waiting.firstOrNull { it.printerId == filling } ?: state.waiting.firstOrNull().takeIf { state.sections.isEmpty() && !adding && chosen != OTHERS }
  val choosingPrinter = adding || waiting != null || (state.sections.isEmpty() && state.addable.isNotEmpty() && chosen != OTHERS)
  Row(modifier.fillMaxSize()) {
    // Which printer, and what else there is.
    Column(Modifier.width(250.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(Space.m), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      slicers()
      Text("YOUR PRINTERS", Modifier.padding(start = Space.s, top = Space.s), style = Type.label)
      if (state.sections.isEmpty() && state.waiting.isEmpty()) Text("None yet. Add one to see what goes with it.", Modifier.padding(horizontal = Space.s), style = Type.muted)
      for (each in state.sections) {
        Pick(each.printer, each.machine.takeIf { it != each.printer }, standing(each.settings + each.filaments), selected = !choosingPrinter && section == each) {
          adding = false
          filling = null
          if (section != each) { tab.value = Tab.Filaments; show.value = Show.InUse }
          chosen = each.printer
        }
      }
      for (each in state.waiting) {
        Pick(each.printer, each.model, "No preset yet" to Ink.warn, selected = waiting == each) { adding = false; filling = each.printerId }
      }
      if (state.addable.isNotEmpty()) Button("+ Add a printer…", { adding = true; filling = null }, Modifier.fillMaxWidth())
      if (state.others.isNotEmpty()) {
        Text("NOT TIED TO A PRINTER HERE", Modifier.padding(start = Space.s, top = Space.m), style = Type.label)
        Pick("${count(state.others.size, "preset")} of yours", null, standing(state.others), selected = !choosingPrinter && section == null) { adding = false; filling = null; chosen = OTHERS }
      }
    }
    Divider(vertical = true)
    Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
      Box(Modifier.height(Space.xs))
      state.error?.let { Notice(listOf(it), Tone.Bad) }
      if (state.results.isNotEmpty()) Notice(state.results, if (state.results.size > 1) Tone.Warning else Tone.Good)
      when {
        choosingPrinter -> key(waiting?.printerId) { AddPrinter(state, waiting) { adding = false; filling = null } }
        section != null -> PrinterPresets(section, state, tab, show)
        else -> {
          Text("Your other presets", style = Type.title)
          Text("Presets you made for printers that are not in the list on the left. They always sync, so nothing here is left behind.", style = Type.muted)
          PresetList(state.others, state)
        }
      }
    }
  }
}

/** One choice in the left-hand list: a printer, or the presets that belong to none. */
@Composable
internal fun Pick(title: String, detail: String?, standing: Pair<String, Color>, selected: Boolean, onClick: () -> Unit) {
  val shape = RoundedCornerShape(8.dp)
  Column(
    Modifier.fillMaxWidth().clip(shape).background(if (selected) Ink.accent.copy(alpha = 0.07f) else Color.Transparent)
      .border(1.dp, if (selected) Ink.accent else Ink.border, shape)
      .clickable(role = Role.Tab, onClick = onClick)
      .semantics { this.selected = selected; contentDescription = "Show $title" }
      .padding(horizontal = 10.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    Text(title, style = Type.heading, maxLines = 1)
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
      Text(detail ?: "", Modifier.weight(1f), style = Type.muted, maxLines = 1)
      Text(standing.first, style = Type.body.copy(color = standing.second), maxLines = 1)
    }
  }
}

/** A printer's presets, a kind at a time. Only filaments have anything to choose. */
@Composable
private fun PrinterPresets(section: PresetsScreen.Section, state: PresetsScreen.State, tabState: MutableState<Tab>, showState: MutableState<Show>) {
  var tab by tabState
  var show by showState
  val inUse = section.filaments.filter { !it.optional || it.chosen || it.status !is SyncStatus.New }
  val yours = section.filaments.filter { !it.optional }
  val builtIn = section.filaments.filter { it.optional }
  val process = section.settings.drop(1)
  Text(section.printer, style = Type.title, maxLines = 1)
  Row {
    Segments(listOf(Tab.Filaments to "Filaments · ${inUse.size}", Tab.Settings to "Print settings · ${process.size}", Tab.Machine to "Machine"), tab) { tab = it }
  }
  when (tab) {
    Tab.Filaments -> {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Chip("In use · ${inUse.size}", show == Show.InUse) { show = Show.InUse }
        Chip("Yours · ${yours.size}", show == Show.Yours) { show = Show.Yours }
        Chip("All built in · ${builtIn.size}", show == Show.All) { show = Show.All }
        Box(Modifier.weight(1f))
        Field("", state.search, { state.eventSink(PresetsScreen.Event.Search(it)) }, Modifier.width(230.dp), placeholder = "Find: PLA, PETG, a brand…", description = "Find a filament")
      }
      Text(
        when (show) {
          Show.InUse -> "What ${section.printer} prints with today: your own filaments, which always sync, and the built-in ones you have ticked."
          Show.Yours -> "Filaments you made in ${state.slicer.label} for this printer. They always sync; there is nothing to tick."
          Show.All -> "Every filament ${state.slicer.label} ships for this printer. Tick the ones you stock."
        },
        style = Type.muted,
      )
      val words = state.search.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
      val lines = when (show) { Show.InUse -> inUse; Show.Yours -> yours; Show.All -> builtIn }.filter { line -> words.all { it in line.preset.name.lowercase() } }
      if (lines.isEmpty()) Text(if (words.isEmpty()) "None." else "No filament here matches.", style = Type.muted) else PresetList(lines, state, material = true)
    }
    Tab.Settings -> {
      Text("Every print setting made for this printer, ${state.slicer.label}'s and yours. They all sync, so a recipe can use any of them.", style = Type.muted)
      PresetList(process, state)
    }
    Tab.Machine -> {
      Text("The printer's own preset: its bed size, nozzle, speeds and start code. It always syncs.", style = Type.muted)
      PresetList(section.settings.take(1), state)
    }
  }
}

@Composable
internal fun <T> Segments(options: List<Pair<T, String>>, chosen: T, onChoose: (T) -> Unit) {
  val shape = RoundedCornerShape(8.dp)
  Row(Modifier.clip(shape).background(Ink.sunken).border(1.dp, Ink.border, shape).padding(2.dp)) {
    for ((value, label) in options) {
      val on = value == chosen
      Text(
        label,
        Modifier.clip(RoundedCornerShape(6.dp)).background(if (on) Ink.border else Color.Transparent)
          .clickable(role = Role.Tab) { onChoose(value) }.semantics { selected = on }.padding(horizontal = 12.dp, vertical = 5.dp),
        style = Type.body.copy(color = if (on) Ink.text else Ink.muted, fontWeight = if (on) FontWeight.Medium else FontWeight.Normal),
        maxLines = 1,
      )
    }
  }
}

@Composable
internal fun Chip(label: String, on: Boolean, onClick: () -> Unit) {
  val shape = RoundedCornerShape(14.dp)
  Text(
    label,
    Modifier.clip(shape).background(if (on) Ink.accent.copy(alpha = 0.08f) else Color.Transparent).border(1.dp, if (on) Ink.accent else Ink.border, shape)
      .clickable(role = Role.Tab, onClick = onClick).semantics { selected = on }.padding(horizontal = 12.dp, vertical = 6.dp),
    style = Type.body.copy(color = if (on) Ink.accentText else Ink.text),
    maxLines = 1,
  )
}

@Composable
private fun PresetList(lines: List<PresetsScreen.Line>, state: PresetsScreen.State, material: Boolean = false) {
  LazyColumn(contentPadding = PaddingValues(bottom = Space.l)) {
    items(lines, key = { "${it.preset.kind}/${it.preset.name}" }) { line ->
      PresetRow(line, material) { state.eventSink(PresetsScreen.Event.Toggle(line.preset.id)) }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.hover))
    }
  }
}

@Composable
private fun PresetRow(line: PresetsScreen.Line, material: Boolean, onToggle: () -> Unit) {
  val on = !line.optional || line.chosen
  Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
      .then(if (line.optional) Modifier.clickable(role = Role.Checkbox, onClickLabel = if (line.chosen) "Leave out" else "Include", onClick = onToggle) else Modifier)
      .semantics { contentDescription = (if (!line.optional) "Always synced: " else if (on) "Ticked: " else "Not ticked: ") + line.preset.name }
      .padding(horizontal = Space.s, vertical = 9.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(Space.m),
  ) {
    val box = RoundedCornerShape(5.dp)
    if (line.optional) {
      Box(Modifier.size(18.dp).clip(box).background(if (on) Ink.accent else Color.Transparent).border(1.5.dp, if (on) Ink.accent else Ink.subtle, box), contentAlignment = Alignment.Center) {
        if (on) Text("✓", style = Type.label.copy(color = Ink.onAccent, fontWeight = FontWeight.Bold))
      }
    } else {
      // A lock, not a box: your own presets are not a choice.
      Lock()
    }
    if (material) {
      val shape = RoundedCornerShape(4.dp)
      Box(Modifier.width(40.dp).border(1.dp, Ink.border, shape).padding(vertical = 1.dp), contentAlignment = Alignment.Center) {
        Text(materialOf(line.preset.name).ifEmpty { "·" }, style = Type.label.copy(fontSize = Type.label.fontSize * 0.9f), maxLines = 1)
      }
    }
    Column(Modifier.weight(1f)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(line.preset.name, Modifier.weight(1f, fill = false), style = Type.body.copy(color = if (on) Ink.text else Ink.muted), maxLines = 1)
        Text(if (line.preset.custom) "yours" else "built in", style = Type.label, maxLines = 1)
      }
      (line.status as? SyncStatus.Unreadable)?.let { Text(it.reason, style = Type.body.copy(color = Ink.danger)) }
    }
    val (words, tone) = when {
      on -> describe(line.status)
      line.status !is SyncStatus.New -> "On server · no longer ticked" to Tone.Plain
      else -> "" to Tone.Plain
    }
    if (words.isNotEmpty()) Text(words, Modifier.widthIn(max = 320.dp), style = Type.body.copy(color = if (on) toneColor(tone) else Ink.subtle, textAlign = TextAlign.End), maxLines = 1)
  }
}

@Composable
private fun Lock() {
  Canvas(Modifier.size(18.dp)) {
    val w = size.width
    val h = size.height
    drawArc(Ink.muted, 180f, 180f, false, topLeft = Offset(w * 0.33f, h * 0.16f), size = Size(w * 0.34f, h * 0.46f), style = Stroke(width = w * 0.09f))
    drawRoundRect(Ink.muted, topLeft = Offset(w * 0.22f, h * 0.42f), size = Size(w * 0.56f, h * 0.42f), cornerRadius = CornerRadius(w * 0.09f))
  }
}

/** What a group of presets owes, in a few words: something to send, something broken, or nothing. */
private fun standing(lines: List<PresetsScreen.Line>): Pair<String, Color> {
  val owed = lines.count { it.pending }
  val broken = lines.count { it.status is SyncStatus.Unreadable }
  return when {
    owed > 0 -> "$owed to send" to Ink.warn
    broken > 0 -> "$broken can't be read" to Ink.danger
    else -> "In sync" to Ink.ok
  }
}

/** Exactly what the next send will do, a preset a row, with every setting that changed. */
@Composable
private fun Review(pending: List<PresetsScreen.Line>, modifier: Modifier, onBack: () -> Unit) {
  Column(modifier.fillMaxSize().padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Button("‹ Keep choosing", onBack)
      Text("${count(pending.size, "preset")} will be sent to the server", style = Type.title)
    }
    Text("New ones are added. Changed ones get a new version; the old version stays on the server. Nothing is removed.", style = Type.muted)
    LazyColumn {
      items(pending, key = { "${it.preset.kind}/${it.preset.name}" }) { line ->
        Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
          Text(when (line.preset.kind) { PresetKind.MACHINE -> "Machine"; PresetKind.PROCESS -> "Print setting"; PresetKind.FILAMENT -> "Filament" }, Modifier.width(100.dp), style = Type.label)
          Text(line.preset.name, Modifier.weight(1f), style = Type.heading)
          val (words, tone) = describe(line.status, full = true)
          Text(words, Modifier.weight(1.4f), style = Type.body.copy(color = toneColor(tone)))
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.hover))
      }
    }
  }
}

/** A searchable list of the slicer's machine presets to make a printer from, or to give the one that is [waiting] for a preset. */
@Composable
private fun AddPrinter(state: PresetsScreen.State, waiting: PresetsScreen.Waiting?, onDone: () -> Unit) {
  var find by remember { mutableStateOf("") }
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
    Text(if (waiting != null) "${state.slicer.label}'s preset for ${waiting.printer}" else if (state.sections.isEmpty()) "Start with a printer" else "Add a printer", Modifier.weight(1f), style = Type.title)
    if (state.sections.isNotEmpty()) Button("Cancel", onDone)
  }
  Text(
    if (waiting != null) "Pick the ${state.slicer.label} printer preset that ${waiting.printer} prints with. Plates can then be sliced for it in ${state.slicer.label}, and the filaments and print settings made for it are lined up."
    else "Pick the ${state.slicer.label} printer preset you print with. That creates the printer on the server and lines up the filaments and print settings made for it.",
    style = Type.muted,
  )
  Field("", find, { find = it }, placeholder = "Find: P1S, A1 mini, 0.6…", description = "Find a printer")
  val words = find.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
  // Those made for its model come first; they are nearly always what is wanted.
  val offered = if (waiting == null) state.addable else waiting.fitting + (state.machines - waiting.fitting.toSet())
  val matching = offered.filter { machine -> words.all { it in machine.name.lowercase() } }
  if (matching.isEmpty()) Text("No printer preset matches.", style = Type.muted)
  LazyColumn(contentPadding = PaddingValues(bottom = Space.l)) {
    items(matching, key = { it.name }) { machine ->
      val interaction = remember(machine.name) { MutableInteractionSource() }
      val hovered by interaction.collectIsHoveredAsState()
      Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(if (hovered) Ink.hover else Color.Transparent).hoverable(interaction)
          .clickable(enabled = state.busy == null, role = Role.Button, onClickLabel = "Add ${machine.name}") { state.eventSink(PresetsScreen.Event.AddPrinter(machine.name, waiting?.printerId)); onDone() }
          .padding(horizontal = Space.s, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.s),
      ) {
        Text(machine.name, Modifier.weight(1f), maxLines = 1)
        if (waiting != null && machine in waiting.fitting) Text("for this model", style = Type.label.copy(color = Ink.accentText))
        Text(if (machine.custom) "yours" else "built in", style = Type.label)
      }
      Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.hover))
    }
  }
}
