package app.printdesk.desktop.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.printdesk.live.LiveMessage
import app.printdesk.live.NotificationKind
import java.io.File
import java.io.IOException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One notification as the person sees it. [id] tells it from others, and [jobId] is what it is about. */
data class Note(val id: String, val title: String, val body: String, val jobId: String)

/** Shows notifications the way the computer does (D110). Each call may take a while. */
interface Notifier {
  /** Whether the person lets the app show any. The first time this asks them, and waits for the answer. */
  fun allowed(): Boolean
  fun show(note: Note)
  /** Has [open] called with a job's id when a notification about it is pressed. */
  fun onOpen(open: (jobId: String) -> Unit)
}

/** What was chosen about the app itself, kept on this computer. */
class SettingsStore(private val file: File) {
  /** What is switched off is kept, so that a kind added later starts on. */
  @Serializable
  private data class Kept(val notificationsOff: Set<String> = emptySet())

  private val json = Json { ignoreUnknownKeys = true }

  fun notificationsOff(): Set<NotificationKind> = try {
    val off = json.decodeFromString(Kept.serializer(), file.readText()).notificationsOff
    NotificationKind.entries.filter { it.name in off }.toSet()
  } catch (_: Exception) {
    emptySet()
  }

  fun save(off: Set<NotificationKind>) {
    try {
      file.parentFile?.mkdirs()
      file.writeText(json.encodeToString(Kept.serializer(), Kept(off.map { it.name }.toSet())))
    } catch (_: IOException) {
      // It then holds until the app quits, and the next change tries again.
    }
  }
}

/** Shows what the server says a person may want to know, as far as they do. */
class Notifications(private val services: Services, notifier: () -> Notifier?) {
  /** Null where there is nothing to show them with. Made off the window's thread, as it calls the system. */
  private val notifier: Notifier? by lazy { notifier()?.also { it.onOpen { jobId -> services.scope.launch { pressed = jobId } } } }

  var off: Set<NotificationKind> by mutableStateOf(services.settings.notificationsOff())
    private set

  enum class Allowed { Yes, No, NotHere }
  /** What the system says, once it has: the first time it waits for the person. */
  var allowed: Allowed? by mutableStateOf(null)
    private set

  /** The job whose notification was pressed, for the window to go to. */
  var pressed: String? by mutableStateOf(null)

  /** Those shown, as one may come twice. */
  private val seen = LinkedHashSet<String>()
  private val asking = Mutex()

  fun isOn(kind: NotificationKind) = kind !in off

  fun set(kind: NotificationKind, on: Boolean) {
    off = if (on) off - kind else off + kind
    services.settings.save(off)
    if (on) start()
  }

  /** Has the system ask the person, once there is a server to hear anything from and if anything is on. */
  fun start() {
    if (allowed != Allowed.Yes && off.size < NotificationKind.entries.size) check()
  }

  /** Finds out what the system says now, which the person may have changed since. */
  fun check() {
    if (asking.isLocked) return
    services.scope.launch {
      asking.withLock {
        allowed = runInterruptible(services.io) {
          val there = notifier
          if (there == null) Allowed.NotHere else if (runCatching { there.allowed() }.getOrDefault(false)) Allowed.Yes else Allowed.No
        }
      }
    }
  }

  fun take(event: LiveMessage.Notification) {
    if (!seen.add(event.id)) return
    if (seen.size > MOST_SEEN) seen.remove(seen.first())
    if (!isOn(event.kind)) return
    val note = Note(event.id, event.jobName, event.words(services.jobs.job(event.jobId)?.quantity), event.jobId)
    // One that cannot be shown is no reason to disturb anything else.
    services.scope.launch { runInterruptible(services.io) { runCatching { notifier?.show(note) } } }
  }

  private companion object {
    const val MOST_SEEN = 500
  }
}

/** Such as "Lid, copy 2 on Left: Finished printing". The copy is left out when there is known to be only one. */
internal fun LiveMessage.Notification.words(quantity: Int?): String {
  val copy = copy?.takeIf { quantity != 1 }?.let { ", copy $it" }.orEmpty()
  val print = plateName?.let { "$it$copy" + machineName?.let { name -> " on $name" }.orEmpty() }
  return listOfNotNull(print, message).joinToString(": ")
}
