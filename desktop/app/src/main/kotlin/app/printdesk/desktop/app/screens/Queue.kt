package app.printdesk.desktop.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.printdesk.desktop.MachineLook
import app.printdesk.desktop.SliceChanged
import app.printdesk.desktop.SliceUsage
import app.printdesk.desktop.SlicedJob
import app.printdesk.desktop.clearSlices
import app.printdesk.desktop.sliceUsage
import app.printdesk.desktop.app.ui.Card
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.app.Command
import app.printdesk.desktop.app.Divider
import app.printdesk.desktop.app.QueuedJob
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.Toolbar
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.Ink
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Space
import app.printdesk.desktop.app.ui.Swatch
import app.printdesk.desktop.app.ui.Text
import app.printdesk.desktop.app.ui.Tone
import app.printdesk.desktop.app.ui.Type
import com.slack.circuit.runtime.CircuitUiEvent
import com.slack.circuit.runtime.CircuitUiState
import com.slack.circuit.runtime.Navigator
import com.slack.circuit.runtime.presenter.Presenter
import com.slack.circuit.runtime.screen.Screen
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything sliced since the app opened, waiting to be handed to a printer or already handed over. */
data object QueueScreen : Screen {
  data class State(
    val jobs: List<QueuedJob>,
    val sending: QueuedJob?,
    val driverName: String,
    val error: String?,
    /** Earlier slices on disk that no queued job uses. */
    val old: SliceUsage = SliceUsage(0, 0),
    /** What the last tidy-up did. */
    val note: String? = null,
    /** Reads what the job's printer has loaded, for the check before sending. */
    val look: suspend (SlicedJob) -> List<MachineLook>? = { null },
    val eventSink: (Event) -> Unit,
  ) : CircuitUiState

  sealed interface Event : CircuitUiEvent {
    data class Send(val job: QueuedJob) : Event
    data object ClearSent : Event
    /** Takes jobs out of the queue. Their sliced files stay, to be reused or cleared with the old slices. */
    data class Remove(val jobs: List<QueuedJob>) : Event
    data class Reveal(val job: QueuedJob) : Event
    data class OpenProject(val projectId: String) : Event
    data object ClearOldSlices : Event
  }
}

class QueuePresenter(private val navigator: Navigator, private val services: Services) : Presenter<QueueScreen.State> {
  @Composable
  override fun present(): QueueScreen.State {
    var error by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf<QueuedJob?>(null) }
    var old by remember { mutableStateOf(SliceUsage(0, 0)) }
    var measured by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val jobs = services.queue.toList()
    val kept = { services.queue.map { it.sliced.file } }

    // What is old depends on what is queued: a queued job's file is never old.
    LaunchedEffect(jobs.size, measured) { old = withContext(services.io) { runCatching { sliceUsage(services.workRoot, kept()) }.getOrDefault(SliceUsage(0, 0)) } }

    LaunchedEffect(Unit) {
      services.commands.collect { command ->
        when (command) {
          Command.Back -> navigator.resetRoot(ProjectsScreen)
          Command.Presets -> navigator.resetRoot(PresetsScreen)
          Command.Machines -> navigator.resetRoot(MachinesScreen)
          Command.Primary -> services.chrome.act()
          Command.Reload -> measured++
          Command.MoveProjectUp, Command.MoveProjectDown -> Unit // The sidebar's.
          Command.Disconnect -> {
            services.disconnect()
            services.queue.clear()
            navigator.resetRoot(ConnectScreen)
          }
        }
      }
    }

    return QueueScreen.State(jobs, sending, services.driver.name, error, old, note, services::lookAtMachines) { event ->
      when (event) {
        QueueScreen.Event.ClearSent -> { services.queue.removeAll { it.sent }; note = null }
        is QueueScreen.Event.Remove -> { services.queue.removeAll { it in event.jobs }; note = null }
        is QueueScreen.Event.Reveal -> services.reveal(event.job.sliced.file)
        is QueueScreen.Event.OpenProject -> navigator.goTo(ProjectScreen(event.projectId))
        QueueScreen.Event.ClearOldSlices -> scope.launch {
          error = null
          try {
            val gone = withContext(services.io) { clearSlices(services.workRoot, kept()) }
            note = "Cleared ${count(gone.folders, "old slice")}, ${megabytes(gone.bytes)}."
          } catch (e: Exception) {
            error = "The old slices could not be cleared: ${e.message ?: e::class.simpleName}"
          }
          measured++
        }
        is QueueScreen.Event.Send -> if (sending == null) {
          sending = event.job
          scope.launch {
            error = null
            try {
              withContext(services.io) { services.send(event.job) }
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

private fun megabytes(bytes: Long) = if (bytes < 1_000_000) "${(bytes + 999) / 1000} KB" else "%.1f MB".format(java.util.Locale.ROOT, bytes / 1_000_000.0)
internal fun grams(value: Double) = "%.1f g".format(java.util.Locale.ROOT, value)

/**
 * The queue: sliced jobs waiting to be handed over, a run at a time, with what to load for each
 * and the means to send, show, or take them out. The slices no job uses are counted at the foot.
 */
@Composable
fun QueueUi(state: QueueScreen.State, modifier: Modifier = Modifier) {
  val sent = state.jobs.count { it.sent }
  val sink = state.eventSink
  // The slice whose check is open. It closes by itself if the job leaves the queue.
  var checking by remember { mutableStateOf<SlicedJob?>(null) }
  state.jobs.firstOrNull { it.sliced === checking }?.let { item ->
    PreflightDialog(item.sliced, state.driverName, state.look, onSend = { checking = null; sink(QueueScreen.Event.Send(item)) }, onClose = { checking = null })
  }
  Toolbar("Queue", note = if (state.jobs.isEmpty()) null else "${state.jobs.size - sent} to send", action = if (sent > 0) "Clear ${count(sent, "sent plate")}" else null, onAction = { sink(QueueScreen.Event.ClearSent) })
  Column(modifier.fillMaxSize()) {
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.l)) {
      state.error?.let { Notice(listOf(it), Tone.Bad) }
      if (state.jobs.isEmpty()) Notice(listOf("Nothing sliced yet. Open a project and slice it; its plates wait here until you send them."), Tone.Plain)
      // A run: the jobs of one project sliced with the same choices.
      for ((run, items) in state.jobs.groupBy { it.projectId to it.colorway }) {
        val first = items.first()
        Card(Modifier.fillMaxWidth()) {
          Row(Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = Space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
            Column(Modifier.weight(1f)) {
              Text(first.project, style = Type.heading, maxLines = 1)
              Text(first.colorway ?: "The defaults", style = Type.muted, maxLines = 1)
            }
            Text("${count(items.size, "plate")} · ${duration(items.sumOf { it.sliced.printSeconds })} · ${grams(items.sumOf { it.sliced.grams.sum() })}", style = Type.mono.copy(color = Ink.muted), maxLines = 1)
            Button("Open project", { sink(QueueScreen.Event.OpenProject(run.first)) }, Modifier.semantics { contentDescription = "Open project ${first.project}" })
            Button("Remove run", { sink(QueueScreen.Event.Remove(items)) }, Modifier.semantics { contentDescription = "Remove the run ${first.project}, ${first.colorway ?: "the defaults"}" })
          }
          for (item in items) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.border))
            QueueRow(item, state, onCheck = { checking = item.sliced })
          }
        }
      }
    }
    Divider()
    // The foot: what the queue comes to, and the slices on disk that nothing here uses.
    Row(Modifier.fillMaxWidth().background(Ink.sunken).padding(horizontal = Space.l, vertical = Space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Text(
        if (state.jobs.isEmpty()) "No plates queued" else "${count(state.jobs.size, "plate")} · ${duration(state.jobs.sumOf { it.sliced.printSeconds })} of printing · ${grams(state.jobs.sumOf { it.sliced.grams.sum() })}",
        Modifier.weight(1f), style = Type.muted, maxLines = 1,
      )
      Text(state.note ?: if (state.old.folders == 0) "No old slices on disk" else "${count(state.old.folders, "old slice")} on disk, ${megabytes(state.old.bytes)}", style = Type.muted, maxLines = 1)
      Button("Clear old slices", { sink(QueueScreen.Event.ClearOldSlices) }, enabled = state.old.folders > 0)
    }
  }
}

/** One job: what it is, what to load for it, and what can be done with it. */
@Composable
private fun QueueRow(item: QueuedJob, state: QueueScreen.State, onCheck: () -> Unit) {
  val sink = state.eventSink
  val job = item.sliced.job
  Row(Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = Space.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
    Column(Modifier.width(200.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(job.jobName, Modifier.weight(1f, fill = false), style = Type.heading, maxLines = 1)
        if (item.sent) Text("Sent", style = Type.label.copy(color = Ink.ok))
      }
      Text("${job.printer.name} · ${duration(item.sliced.printSeconds)}", style = Type.muted, maxLines = 1)
      if (item.sliced.rearranged) Text("Parts were placed again to fit.", style = Type.label.copy(color = Ink.warn), maxLines = 1)
    }
    // What to load, in the printer's order.
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
      for ((filament, weight) in item.sliced.toLoad()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
          Text("${filament.position}", Modifier.width(12.dp), style = Type.mono.copy(color = Ink.muted))
          Swatch(filament.color.hex)
          Text(filament.color.name, maxLines = 1)
          Text("${filament.material} · ${filament.slot}", Modifier.weight(1f), style = Type.muted, maxLines = 1)
          Text(grams(weight), style = Type.mono.copy(color = Ink.muted))
        }
      }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
      Button("Show file", { sink(QueueScreen.Event.Reveal(item)) }, Modifier.semantics { contentDescription = "Show the file of ${job.jobName}" })
      Button("Remove", { sink(QueueScreen.Event.Remove(listOf(item))) }, Modifier.semantics { contentDescription = "Remove ${job.jobName}" }, enabled = state.sending !== item)
      if (state.sending === item) {
        Button("Opening ${state.driverName}…", {}, enabled = false)
      } else {
        Button(if (item.sent) "Open again" else "Open in ${state.driverName}", { if (item.sent) sink(QueueScreen.Event.Send(item)) else onCheck() }, kind = if (item.sent) ButtonKind.Quiet else ButtonKind.Primary, enabled = state.sending == null)
      }
    }
  }
}
