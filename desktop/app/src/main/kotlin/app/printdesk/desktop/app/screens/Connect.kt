package app.printdesk.desktop.app.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.printdesk.desktop.ServerRefusal
import app.printdesk.desktop.app.Connection
import app.printdesk.desktop.app.Services
import app.printdesk.desktop.app.TokenLeft
import app.printdesk.desktop.app.Toolbar
import app.printdesk.desktop.app.ui.Button
import app.printdesk.desktop.app.ui.ButtonKind
import app.printdesk.desktop.app.ui.Card
import app.printdesk.desktop.app.ui.Field
import app.printdesk.desktop.app.ui.Notice
import app.printdesk.desktop.app.ui.Space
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

/** Asks where the server is and for a token, and checks them before going on. */
data object ConnectScreen : Screen {
  data class State(val server: String, val token: String, val busy: Boolean, val error: String?, val warning: String?, val eventSink: (Event) -> Unit) : CircuitUiState

  sealed interface Event : CircuitUiEvent {
    data class Server(val value: String) : Event
    data class Token(val value: String) : Event
    data object Connect : Event
  }
}

class ConnectPresenter(private val navigator: Navigator, private val services: Services) : Presenter<ConnectScreen.State> {
  @Composable
  override fun present(): ConnectScreen.State {
    var server by remember { mutableStateOf(services.store.server().orEmpty()) }
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    return ConnectScreen.State(server, token, busy, error, services.disconnectWarning) { event ->
      when (event) {
        is ConnectScreen.Event.Server -> server = event.value
        is ConnectScreen.Event.Token -> token = event.value
        ConnectScreen.Event.Connect -> {
          val address = server.trim().trimEnd('/')
          when {
            !address.startsWith("http://") && !address.startsWith("https://") -> error = "The server's address starts with https:// (or http:// on your own network)."
            token.isBlank() -> error = "Paste an API token. You make one on the server's API tokens page."
            else -> {
              busy = true
              error = null
              scope.launch {
                val connection = Connection(address, token.trim())
                val opened = services.open(connection)
                val api = opened.api
                val problem = withContext(services.io) {
                  try {
                    api.projects()
                    null
                  } catch (e: ServerRefusal) {
                    e.message
                  } catch (e: Exception) {
                    "Could not reach $address: ${e.message ?: e::class.simpleName}"
                  }
                }
                // A connection that cannot be kept is not used either: the token has nowhere safe to be.
                var left: TokenLeft? = null
                val unsaved = problem ?: withContext(services.io) {
                  try {
                    left = services.store.save(connection)
                    null
                  } catch (e: Exception) {
                    "The connection could not be saved: ${e.message ?: e::class.simpleName}"
                  }
                }
                busy = false
                if (unsaved != null) {
                  error = unsaved
                } else {
                  services.connected(opened, left)
                  navigator.resetRoot(ProjectsScreen)
                }
              }
            }
          }
        }
      }
    }
  }
}

@Composable
fun ConnectUi(state: ConnectScreen.State, modifier: Modifier = Modifier) {
  Toolbar("Printdesk")
  Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    Card(Modifier.width(420.dp)) {
      Column(Modifier.padding(Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        Text("Connect to Printdesk", style = Type.title)
        Text("This app slices and sends prints. Projects, colors and settings live on your server.", style = Type.muted)
        Field("Server address", state.server, { state.eventSink(ConnectScreen.Event.Server(it)) }, placeholder = "https://printdesk.example.com")
        Field("API token", state.token, { state.eventSink(ConnectScreen.Event.Token(it)) }, secret = true)
        state.warning?.let { Notice(listOf(it), Tone.Warning) }
        state.error?.let { Notice(listOf(it), Tone.Bad) }
        Button(if (state.busy) "Connecting…" else "Connect", { state.eventSink(ConnectScreen.Event.Connect) }, kind = ButtonKind.Primary, enabled = !state.busy)
      }
    }
  }
}
