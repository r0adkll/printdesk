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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
  data class State(val jobs: List<QueuedJob>, val sending: QueuedJob?, val driverName: String, val error: String?, val eventSink: (Event) -> Unit) : CircuitUiState

  sealed interface Event : CircuitUiEvent {
    data class Send(val job: QueuedJob) : Event
    data object ClearSent : Event
  }
}

class QueuePresenter(private val navigator: Navigator, private val services: Services) : Presenter<QueueScreen.State> {
  @Composable
  override fun present(): QueueScreen.State {
    var error by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf<QueuedJob?>(null) }
    val scope = rememberCoroutineScope()
    val clear = { services.queue.removeAll { it.sent }; Unit }

    LaunchedEffect(Unit) {
      services.commands.collect { command ->
        when (command) {
          Command.Back -> navigator.resetRoot(ProjectsScreen)
          Command.Presets -> navigator.resetRoot(PresetsScreen)
          Command.Primary -> services.chrome.act()
          Command.Reload -> Unit
          Command.Disconnect -> {
            services.store.forget()
            services.session = null
            services.queue.clear()
            navigator.resetRoot(ConnectScreen)
          }
        }
      }
    }

    return QueueScreen.State(services.queue.toList(), sending, services.driver.name, error) { event ->
      when (event) {
        QueueScreen.Event.ClearSent -> clear()
        is QueueScreen.Event.Send -> if (sending == null) {
          sending = event.job
          scope.launch {
            error = null
            try {
              withContext(services.io) { services.send(event.job) }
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

@Composable
fun QueueUi(state: QueueScreen.State, modifier: Modifier = Modifier) {
  val sent = state.jobs.count { it.sent }
  Toolbar("Queue", action = if (sent > 0) "Clear ${count(sent, "sent job")}" else null, onAction = { state.eventSink(QueueScreen.Event.ClearSent) })
  Column(modifier.fillMaxSize()) {
    state.error?.let { Notice(listOf(it), Tone.Bad, Modifier.padding(Space.l)) }
    if (state.jobs.isEmpty()) {
      Notice(listOf("Nothing sliced yet. Open a project and slice it; its jobs wait here until you send them."), Tone.Plain, Modifier.padding(Space.l))
      return@Column
    }
    Row(Modifier.fillMaxWidth().background(Ink.sunken).padding(horizontal = Space.l, vertical = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
      Text("JOB", Modifier.weight(1f), style = Type.label)
      Text("PRINTER", Modifier.width(110.dp), style = Type.label)
      Text("TIME", Modifier.width(80.dp), style = Type.label)
      Text("FILAMENTS", Modifier.width(150.dp), style = Type.label)
      Box(Modifier.width(220.dp))
    }
    Divider()
    LazyColumn {
      items(state.jobs) { item ->
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
          Column(Modifier.weight(1f)) {
            Text("${item.project} · ${item.sliced.job.jobName}", style = Type.heading, maxLines = 1)
            Text(item.colorway ?: "The defaults", style = Type.muted, maxLines = 1)
          }
          Text(item.sliced.job.printer.name, Modifier.width(110.dp), maxLines = 1)
          Text(duration(item.sliced.printSeconds), Modifier.width(80.dp), style = Type.mono)
          Row(Modifier.width(150.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            item.sliced.job.filaments.sortedBy { it.position }.forEach { Swatch(it.color.hex) }
            Text("%.1f g".format(java.util.Locale.ROOT, item.sliced.grams.sum()), Modifier.padding(start = 4.dp), style = Type.mono.copy(color = Ink.muted))
          }
          Row(Modifier.width(220.dp), horizontalArrangement = Arrangement.spacedBy(Space.s, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            if (item.sent) Text("Sent", style = Type.body.copy(color = Ink.ok))
            if (state.sending === item) {
              Button("Opening ${state.driverName}…", {}, enabled = false)
            } else {
              Button(if (item.sent) "Open again" else "Open in ${state.driverName}", { state.eventSink(QueueScreen.Event.Send(item)) }, kind = if (item.sent) ButtonKind.Quiet else ButtonKind.Primary, enabled = state.sending == null)
            }
          }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.hover))
      }
    }
  }
}
