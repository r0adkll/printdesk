package app.printdesk.desktop.app.screens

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
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Brings the slicer's presets to the server (D66): choose your printers, and what goes with each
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
    val eventSink: (Event) -> Unit,
  ) : CircuitUiState {
    val pending get() = (sections.flatMap { it.settings + it.filaments } + others).filter { it.pending }.distinctBy { it.preset.id }
  }

  sealed interface Event : CircuitUiEvent {
    data class AddPrinter(val machine: String) : Event
    data class Toggle(val preset: PresetName) : Event
    data class Search(val text: String) : Event
    data object Sync : Event
    data object Reload : Event
    data object Back : Event
  }
}

class PresetsPresenter(private val navigator: Navigator, private val services: Services) : Presenter<PresetsScreen.State> {
  /** What one look at the slicer and the server found. */
  private class Found(val library: PresetLibrary, val sections: List<PresetsScreen.Section>, val others: List<PresetsScreen.Line>, val addable: List<LocalPreset>, val onServer: Set<PresetName>)

  @Composable
  override fun present(): PresetsScreen.State {
    val session = services.session ?: return PresetsScreen.State(false, emptyList(), emptyList(), emptyList(), "", null, emptyList(), "Not connected.") {}
    var found by remember { mutableStateOf<Found?>(null) }
    var chosen by remember { mutableStateOf(emptySet<PresetName>()) }
    var search by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf(emptyList<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var load by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(load) {
      error = null
      try {
        val looked = withContext(services.io) {
          val library = services.library()
          val presets = session.presets.presets()
          val compare = PresetComparison(library, session.presets, presets)
          val machineNameById = presets.filter { it.kind == app.printdesk.model.PresetKind.MACHINE }.associate { it.id to it.name }
          val printers = session.presets.printers()
          val statuses = HashMap<PresetName, SyncStatus>()
          fun line(preset: LocalPreset, optional: Boolean) = PresetsScreen.Line(preset, statuses.getOrPut(preset.id) { compare.status(preset) }, optional, chosen = false)

          val sections = printers.mapNotNull { printer ->
            val with = machineNameById[printer.machinePreset]?.let(library::forMachine) ?: return@mapNotNull null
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
          Found(library, sections, others, library.machines().filter { it.name !in taken }, onServer)
        }
        // Built-in filaments already on the server stay ticked; ticks made since the last look are kept.
        chosen = chosen + looked.onServer
        found = looked
      } catch (e: Exception) {
        found = null
        error = e.message ?: "The presets could not be read."
      }
    }

    LaunchedEffect(Unit) {
      services.commands.collect { command ->
        when (command) {
          Command.Reload -> load++
          Command.Back -> navigator.pop()
          Command.Presets -> Unit
          Command.Disconnect -> {
            services.store.forget()
            services.session = null
            navigator.resetRoot(ConnectScreen)
          }
        }
      }
    }

    fun PresetsScreen.Line.marked() = copy(chosen = preset.id in chosen)
    val current = found
    val state = PresetsScreen.State(
      loading = current == null && error == null,
      sections = current?.sections.orEmpty().map { it.copy(filaments = it.filaments.map { line -> line.marked() }) },
      others = current?.others.orEmpty(),
      addable = current?.addable.orEmpty(),
      search = search,
      busy = busy,
      results = results,
      error = error,
      eventSink = {},
    )
    return state.copy(eventSink = { event ->
      when (event) {
        PresetsScreen.Event.Back -> navigator.pop()
        PresetsScreen.Event.Reload -> { results = emptyList(); load++ }
        is PresetsScreen.Event.Search -> search = event.text
        is PresetsScreen.Event.Toggle -> chosen = if (event.preset in chosen) chosen - event.preset else chosen + event.preset
        is PresetsScreen.Event.AddPrinter -> {
          val machine = current?.addable?.firstOrNull { it.name == event.machine }
          if (machine != null && busy == null) {
            busy = "Adding ${machine.name}…"
            results = emptyList()
            scope.launch {
              try {
                withContext(services.io) {
                  val prepared = current.library.prepare(machine)
                  val saved = session.presets.save(prepared)
                  val model = (prepared.flattened["printer_model"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: machine.name
                  session.presets.addPrinter(SavePrinter(machine.name, model, saved.preset.id))
                }
                results = listOf("Added ${machine.name} as a printer. Its print settings are listed below, ready to send.")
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

private fun describe(status: SyncStatus): Pair<String, Tone> = when (status) {
  SyncStatus.New -> "new" to Tone.Good
  SyncStatus.UpToDate -> "up to date" to Tone.Plain
  is SyncStatus.Unreadable -> "cannot be sent: ${status.reason}" to Tone.Bad
  is SyncStatus.Changed -> {
    val shown = status.changes.take(3).joinToString("; ") { change ->
      if (change.before == null && change.after == null) change.key else "${change.key}: ${change.before ?: "unset"} → ${change.after ?: "unset"}"
    }
    val more = status.changes.size - 3
    ("changed · $shown" + if (more > 0) "; and $more more" else "") to Tone.Warning
  }
}

@Composable
fun PresetsUi(state: PresetsScreen.State, modifier: Modifier = Modifier) {
  Column(modifier.fillMaxSize().padding(start = Space.xl, end = Space.xl, top = Space.xl), verticalArrangement = Arrangement.spacedBy(Space.l)) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Button("‹ Projects", { state.eventSink(PresetsScreen.Event.Back) })
      Text("Presets", Modifier.weight(1f), style = Type.title)
      state.busy?.let { Text(it, style = Type.muted, maxLines = 1) }
      Button("Reload", { state.eventSink(PresetsScreen.Event.Reload) }, enabled = state.busy == null)
      val pending = state.pending.size
      Button(
        if (pending == 0) "Nothing to send" else "Send ${count(pending, "preset")}",
        { state.eventSink(PresetsScreen.Event.Sync) },
        kind = ButtonKind.Primary,
        enabled = pending > 0 && state.busy == null,
      )
    }
    state.error?.let { Notice(listOf(it), Tone.Bad) }
    if (state.results.isNotEmpty()) Notice(state.results, if (state.results.size > 1) Tone.Warning else Tone.Good)
    if (state.loading) {
      Text("Reading Bambu Studio's presets and the server's…", style = Type.muted)
      return@Column
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(Space.s), contentPadding = PaddingValues(bottom = Space.xl)) {
      item("printers") { PrinterPicker(state) }
      for (section in state.sections) {
        heading("h-${section.printer}", section.printer, if (section.machine == section.printer) null else section.machine)
        label("s-${section.printer}", "PRINTER AND PRINT SETTINGS")
        lines("s-${section.printer}", section.settings, state)
        item("f-${section.printer}") {
          Row(Modifier.fillMaxWidth().padding(top = Space.m), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            Text("FILAMENTS", Modifier.weight(1f), style = Type.label)
            if (section == state.sections.first()) {
              Field("Find a filament", state.search, { state.eventSink(PresetsScreen.Event.Search(it)) }, Modifier.width(260.dp), placeholder = "PLA, PETG, a brand…")
            }
          }
        }
        val words = state.search.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        lines("f-${section.printer}", section.filaments.filter { line -> words.all { it in line.preset.name.lowercase() } }, state)
      }
      if (state.others.isNotEmpty()) {
        heading("h-others", "Your other presets", "made for printers that are not above")
        lines("o", state.others, state)
      }
    }
  }
}

private fun LazyListScope.heading(key: String, title: String, detail: String?) = item(key) {
  Row(Modifier.padding(top = Space.l), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
    Text(title, style = Type.title.copy(fontSize = Type.heading.fontSize * 1.25f))
    detail?.let { Text(it, style = Type.muted) }
  }
}

private fun LazyListScope.label(key: String, text: String) = item("l-$key") { Text(text, Modifier.padding(top = Space.s), style = Type.label) }

private fun LazyListScope.lines(key: String, lines: List<PresetsScreen.Line>, state: PresetsScreen.State) {
  items(lines, key = { "$key/${it.preset.kind}/${it.preset.name}" }) { line -> PresetRow(line) { state.eventSink(PresetsScreen.Event.Toggle(line.preset.id)) } }
}

@Composable
private fun PresetRow(line: PresetsScreen.Line, onToggle: () -> Unit) {
  val shape = RoundedCornerShape(6.dp)
  Row(
    Modifier.fillMaxWidth().clip(shape)
      .then(if (line.optional) Modifier.clickable(role = Role.Checkbox, onClickLabel = if (line.chosen) "Leave out" else "Include", onClick = onToggle) else Modifier)
      .padding(horizontal = Space.s, vertical = 5.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(Space.s),
  ) {
    // A filled box is sent; a locked one is always sent.
    val on = !line.optional || line.chosen
    Box(
      Modifier.size(14.dp).clip(RoundedCornerShape(4.dp))
        .background(if (on) (if (line.optional) Ink.accent else Ink.subtle) else Ink.ground)
        .border(1.dp, if (on) androidx.compose.ui.graphics.Color.Transparent else Ink.border, RoundedCornerShape(4.dp))
        .semantics { contentDescription = (if (on) "Included: " else "Left out: ") + line.preset.name },
    )
    Text(line.preset.name, style = Type.body.copy(color = if (on) Ink.text else Ink.muted), maxLines = 1)
    Text(
      when {
        line.preset.custom -> "yours"
        line.preset.kind == PresetKind.FILAMENT -> "built in"
        else -> "built in · always sent"
      },
      style = Type.label,
    )
    if (on) {
      val (words, tone) = describe(line.status)
      val color = when (tone) { Tone.Good -> Ink.ok; Tone.Warning -> Ink.warn; Tone.Bad -> Ink.danger; Tone.Plain -> Ink.subtle }
      Text(words, Modifier.weight(1f), style = Type.body.copy(color = color), maxLines = 1)
    }
  }
}

/** The printers card: what adding one does, and a searchable list of the slicer's machine presets to add from. */
@Composable
private fun PrinterPicker(state: PresetsScreen.State) {
  // Open from the start when there is no printer yet: choosing one is the only thing to do.
  var picking by remember(state.sections.isEmpty()) { mutableStateOf(state.sections.isEmpty()) }
  var find by remember { mutableStateOf("") }
  Card(Modifier.fillMaxWidth()) {
    Column(Modifier.padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.m)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
          Text(if (state.sections.isEmpty()) "Start with a printer" else "Printers", style = Type.heading)
          Text(
            "Adding a printer sends its preset and creates the printer on the server. Its print settings and your own presets are then sent with it; tick the built-in filaments you use.",
            style = Type.muted,
          )
        }
        if (state.addable.isNotEmpty() && state.sections.isNotEmpty()) {
          Button(if (picking) "Done" else "Add a printer", { picking = !picking })
        }
      }
      if (picking && state.addable.isNotEmpty()) {
        Field("Find a printer", find, { find = it }, placeholder = "P1S, A1 mini, 0.6…")
        val words = find.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val matching = state.addable.filter { machine -> words.all { it in machine.name.lowercase() } }
        val shape = RoundedCornerShape(Space.radius)
        Box(Modifier.fillMaxWidth().heightIn(max = 300.dp).clip(shape).background(Ink.ground).border(1.dp, Ink.border, shape)) {
          val scroll = rememberScrollState()
          Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(Space.xs)) {
            if (matching.isEmpty()) Text("No printer preset matches.", Modifier.padding(Space.s), style = Type.muted)
            for (machine in matching) {
              val interaction = remember(machine.name) { MutableInteractionSource() }
              val hovered by interaction.collectIsHoveredAsState()
              Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(if (hovered) Ink.hover else androidx.compose.ui.graphics.Color.Transparent)
                  .hoverable(interaction)
                  .clickable(enabled = state.busy == null, role = Role.Button, onClickLabel = "Add ${machine.name}") { state.eventSink(PresetsScreen.Event.AddPrinter(machine.name)) }
                  .padding(horizontal = Space.s, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Space.s),
              ) {
                Text(machine.name, Modifier.weight(1f), maxLines = 1)
                Text(if (machine.custom) "yours" else "built in", style = Type.label)
              }
            }
          }
          // Sized to the list, so a short list is not stretched to the tallest it may be.
          Box(Modifier.matchParentSize()) { VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight()) }
        }
        Text("${count(matching.size, "printer preset")}. Scroll for more, or type to narrow the list.", style = Type.label)
      }
    }
  }
}
