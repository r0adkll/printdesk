package app.printdesk.desktop.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.printdesk.live.LiveEvent
import app.printdesk.live.LiveMessage
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * What the server says as it happens (D110), passed on to whoever keeps it: machines' statuses as
 * they come, and for anything else that it is to be read again. The jobs, the machines and the list
 * of projects are the app's and are read here; what only one screen has, that screen reads when
 * [projects], [settings] or [machines] goes up.
 *
 * While it is not [isUp], the app asks by a clock instead.
 */
class Live(private val services: Services) {
  enum class Link {
    /** Not connected yet. */
    None,
    Up,
    /** It broke, or never came about, and is being tried again. */
    Down,
    /** The server no longer takes the token. */
    Refused,
  }

  var link by mutableStateOf(Link.None)
    private set
  val isUp: Boolean get() = link == Link.Up

  /** Goes up whenever everything on show has to be read again, since something may have been missed. */
  var rounds by mutableIntStateOf(0)
    private set
  /** Each goes up when the projects, the settings or the list of machines may have changed. */
  var projects by mutableIntStateOf(0)
    private set
  var settings by mutableIntStateOf(0)
    private set
  var machines by mutableIntStateOf(0)
    private set

  /** Something to read again. Told twice before it is read, it is read once. */
  private sealed interface News {
    data object Everything : News
    data object Projects : News
    data object Settings : News
    data object Machines : News
    data class Job(val id: String) : News
  }

  private val news = LinkedHashSet<News>()
  private val wake = Channel<Unit>(Channel.CONFLATED)

  fun forget() {
    link = Link.None
    news.clear()
  }

  /** Listens for as long as [session] lasts. */
  suspend fun listen(session: Session) = coroutineScope {
    forget()
    launch { keepUp(session) }
    services.liveFor(session.connection).collect { event -> if (services.session === session) hear(event) }
  }

  private fun hear(event: LiveEvent) {
    when (event) {
      is LiveEvent.Connected -> {
        link = Link.Up
        rounds++
        tell(News.Everything)
        services.notifications.start()
      }
      LiveEvent.Disconnected -> link = Link.Down
      LiveEvent.Refused -> {
        link = Link.Refused
        // Asking again is what has the screens say that the token is refused, as they do at any other time.
        rounds++
        projects++
      }
      is LiveEvent.Received -> when (val message = event.message) {
        is LiveMessage.Hello -> Unit
        is LiveMessage.MachineStatusChanged -> services.watch.hear(message.status)
        is LiveMessage.JobChanged -> tell(News.Job(message.jobId))
        LiveMessage.ProjectsChanged -> tell(News.Projects)
        is LiveMessage.ProjectChanged -> {
          if (message.deleted) services.jobs.projectGone(message.projectId)
          tell(News.Projects)
        }
        LiveMessage.MachinesChanged -> tell(News.Machines)
        LiveMessage.SettingsChanged -> tell(News.Settings)
        is LiveMessage.Notification -> services.notifications.take(message)
      }
    }
  }

  private fun tell(what: News) {
    news += what
    wake.trySend(Unit)
  }

  /** Reads what there is news of, one thing after another. What fails is tried again a little later, a few times. */
  private suspend fun keepUp(session: Session) = coroutineScope {
    val tries = HashMap<News, Int>()
    while (true) {
      val next = news.firstOrNull() ?: run { wake.receive(); null } ?: continue
      news.remove(next)
      if (read(next)) {
        tries.remove(next)
      } else if (isUp && (tries[next] ?: 0) < TRIES) {
        tries[next] = (tries[next] ?: 0) + 1
        launch {
          delay(RETRY)
          if (services.session === session) tell(next)
        }
      } else {
        // While the connection is down the app asks by a clock, and all of it is read when it is back.
        tries.remove(next)
      }
    }
  }

  private suspend fun read(what: News): Boolean = when (what) {
    is News.Job -> services.jobs.refreshJob(what.id)
    News.Projects -> services.listProjects().also { projects++ }
    News.Settings -> {
      services.relearnMachines()
      services.jobs.learnSlicing()
      settings++
      true
    }
    News.Machines -> {
      services.relearnMachines()
      machines++
      // A machine's name is in the jobs.
      services.jobs.refresh()
    }
    News.Everything -> {
      val listed = services.listProjects()
      services.relearnMachines()
      projects++
      settings++
      machines++
      services.jobs.refresh() && listed
    }
  }

  private companion object {
    val RETRY = 5.seconds
    const val TRIES = 5
  }
}
