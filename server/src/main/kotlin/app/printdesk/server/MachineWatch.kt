package app.printdesk.server

import app.printdesk.server.db.Machine as Row
import app.printdesk.status.MachineStatus
import app.printdesk.status.PrinterControl
import app.printdesk.status.PrinterState
import app.printdesk.status.StatusProblem
import app.printdesk.status.StatusProblem.Kind
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory

/** How long the watch waits for things. Tests make it hurry. */
class WatchTiming(
  /** For a printer's full state, before making do with what it sent. */
  val fullWithin: Duration = 8.seconds,
  /** The pause after a first failure. It doubles with each that follows. */
  val retryFirst: Duration = 5.seconds,
  val retryAtMost: Duration = 1.minutes,
  /** The pause once the printer has refused something only a person can put right. */
  val retryRefused: Duration = 5.minutes,
  /** Between two pushes of one machine's status. A change of what it is doing does not wait. */
  val pushEvery: Duration = 1.seconds,
  /** The same when only progress, time left, temperature or humidity moved. */
  val pushProgressEvery: Duration = 5.seconds,
  /** How long a request waits for the first word of a machine that has only just begun to be watched. */
  val firstAnswerWithin: Duration = 15.seconds,
)

/**
 * Stays connected to every machine, and is the only thing that does (D108): one connection each,
 * made again when it breaks. What a machine last said is at hand in [status], is given to [changed]
 * when it is worth passing on, and every report goes to [reported].
 */
class MachineWatch(
  private val scope: CoroutineScope,
  private val source: PrinterStatusSource,
  private val secrets: Secrets,
  private val clock: () -> Long,
  private val timing: WatchTiming,
  private val changed: (MachineStatus) -> Unit,
  private val reported: suspend (Row, Heard.State) -> Unit,
) {
  private val log = LoggerFactory.getLogger(MachineWatch::class.java)
  private val watched = ConcurrentHashMap<String, Watched>()

  /** One per serial, held while connected: some printers allow very few connections at once. */
  private val connections = ConcurrentHashMap<String, Mutex>()

  /** Starts watching those of [rows] that are new or changed, and stops with those that are gone. */
  @Synchronized
  fun reconcile(rows: List<Row>) {
    for (id in watched.keys - rows.map { it.id }.toSet()) watched.remove(id)?.stop()
    for (row in rows) {
      val old = watched[row.id]
      if (old != null && old.row.connectsAs(row)) {
        old.renamed(row)
      } else {
        old?.stop()
        watched[row.id] = Watched(row)
      }
    }
  }

  private fun Row.connectsAs(other: Row) =
    host == other.host && serial == other.serial && fingerprint == other.fingerprint && sealed_code == other.sealed_code

  /** Every machine something is known of, as of now. */
  fun statuses(): List<MachineStatus> = watched.values.mapNotNull { it.now() }.sortedBy { it.machineName }

  /** What is known of a machine, waiting a little for one that has not been heard of yet. Opens no connection. */
  suspend fun status(row: Row): MachineStatus {
    val watched = watched[row.id]
    return watched?.nowOrSoon() ?: MachineStatus(
      row.id, row.name, clock(), null, StatusProblem(Kind.NO_REPORT, "The machine has not been read yet. Try again in a moment."),
    )
  }

  /** The connection there is to a machine right now, for sending it a print (D116); null without one, or before its full state is in. */
  fun link(machineId: String): MachineLink? = watched[machineId]?.link()

  /** Why a machine cannot be read right now, or null when it can or has not been tried. */
  fun problem(machineId: String): StatusProblem? = watched[machineId]?.problem

  /**
   * Whether a machine takes the access code there is for it, going by its last sign-in. While that is being
   * found out, as at the start and after a break, this connects at once and waits up to [within] for it.
   * Null when it cannot be told.
   */
  suspend fun takesCode(machineId: String, within: Duration): Boolean? = watched[machineId]?.takesCode(within)

  /** The same as far as it is known now. */
  fun hasTakenCode(machineId: String): Boolean = watched[machineId]?.standing?.value == CodeStanding.TAKEN

  /** Returns once a machine has taken the access code there is for it, which may be never. */
  suspend fun untilCodeIsTaken(machineId: String) {
    watched[machineId]?.standing?.first { it == CodeStanding.TAKEN } ?: awaitCancellation()
  }

  /** What a machine said last beside its state; null before its full state is in. */
  fun control(machineId: String): PrinterControl? = watched[machineId]?.control

  /** Does [read], which connects to the printer with that serial itself, while the watch lets go of it. */
  suspend fun <T> steppingAside(serial: String, read: suspend () -> T): T =
    withoutWatching(serial) { connection(serial).withLock { read() } }

  /** Keeps the watch from connecting to the printer with that serial until [block] is done. */
  suspend fun <T> withoutWatching(serial: String, block: suspend () -> T): T {
    val watchers = watched.values.filter { it.row.serial == serial }
    watchers.forEach { it.askedToStepAside.update { count -> count + 1 } }
    try {
      return block()
    } finally {
      watchers.forEach { it.askedToStepAside.update { count -> count - 1 } }
    }
  }

  private fun connection(serial: String) = connections.computeIfAbsent(serial) { Mutex() }

  /** Ends every connection, and waits until they are closed. */
  suspend fun stop() {
    val all = synchronized(this) { watched.values.toList().also { watched.clear() } }
    all.forEach { it.stop() }
    all.forEach { it.job.cancelAndJoin() }
  }

  private inner class Watched(@Volatile var row: Row) {
    val askedToStepAside = MutableStateFlow(0)
    private val latest = MutableStateFlow<MachineStatus?>(null)
    @Volatile private var isConnected = false
    @Volatile private var starter: PrintStarter? = null
    @Volatile private var lastReport: Heard.State? = null
    /** Everything heard, for whoever waits for something. It goes on over a break in the connection. */
    private val heardNow = MutableSharedFlow<Heard>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val moved = Channel<Unit>(Channel.CONFLATED)
    private val hurry = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var lastTried = TimeSource.Monotonic.markNow()
    private var lastLogged = ""
    val standing = MutableStateFlow(CodeStanding.BEING_TRIED)
    private var couldFollowUp = true
    private var lastHeard: Long? = null

    // Last, so that everything above is there when it starts.
    val job: Job = scope.launch {
      launch { push() }
      watch()
    }

    fun stop() = job.cancel()

    val problem get() = latest.value?.problem

    val control get() = lastReport?.control

    fun link(): MachineLink? = MachineLink(lastReport ?: return null, starter ?: return null, heardNow)

    suspend fun takesCode(within: Duration): Boolean? {
      if (standing.value == CodeStanding.BEING_TRIED) hurry.trySend(Unit)
      return when (withTimeoutOrNull(within) { standing.first { it != CodeStanding.BEING_TRIED } }) {
        CodeStanding.TAKEN -> true
        CodeStanding.REFUSED -> false
        else -> null
      }
    }

    fun renamed(row: Row) {
      this.row = row
      latest.update { it?.copy(machineName = row.name) }
      moved.trySend(Unit)
    }

    /** A connected machine would have said so had anything changed, so what it said last is true now. */
    fun now(): MachineStatus? = latest.value?.let { if (isConnected) it.copy(readAtEpochMillis = clock()) else it }

    suspend fun nowOrSoon(): MachineStatus? {
      if (latest.value?.problem != null && lastTried.elapsedNow() > timing.retryFirst) hurry.trySend(Unit)
      withTimeoutOrNull(timing.firstAnswerWithin) { latest.filterNotNull().first() }
      return now()
    }

    private fun know(state: PrinterState?, problem: StatusProblem?) {
      if (state != null) lastHeard = state.updatedAtEpochMillis
      latest.value = MachineStatus(
        row.id, row.name, clock(), state.takeIf { problem == null }, problem,
        printCode = state?.printCode(), lastHeardAtEpochMillis = lastHeard.takeIf { problem != null },
      )
      moved.trySend(Unit)
      // The kind and not the message, which can name a serial.
      val now = problem?.kind?.name ?: "read"
      if (now == lastLogged) return
      lastLogged = now
      if (problem == null) log.info("machine '{}' is connected and being read", row.name) else log.warn("machine '{}' cannot be read: {}", row.name, problem.kind.logged())
    }

    /** Said at once, although the status stands until connecting again has failed: otherwise a short break leaves no trace. */
    private fun broke(problem: StatusProblem) {
      lastLogged = BROKEN
      log.warn("the connection to machine '{}' broke ({}), connecting again", row.name, problem.kind.logged())
    }

    private suspend fun watch() {
      var failures = 0
      while (true) {
        askedToStepAside.first { it == 0 }
        val code = codeOrNull()
        // Only a person can change that, and then this is replaced.
        if (code == null) {
          standing.value = CodeStanding.REFUSED
          awaitCancellation()
        }

        val started = TimeSource.Monotonic.markNow()
        lastTried = started
        var hasState = false
        var hasSignedIn = false
        val ended = connectedUnlessAskedAside(PrinterTarget(row.host, row.serial, code, pinnedSha256 = row.fingerprint)) { heard ->
          when (heard) {
            is Heard.State -> {
              hasState = true
              isConnected = true
              know(heard.state, null)
              lastReport = heard
              report(heard)
            }
            is Heard.Silence -> if (!hasState) know(null, heard.problem)
            is Heard.Connected -> {
              starter = heard.starter
              hasSignedIn = true
              standing.value = CodeStanding.TAKEN
            }
            is Heard.Answered -> Unit
          }
          heardNow.emit(heard)
        }
        isConnected = false
        starter = null
        lastReport = null
        standing.value = when {
          ended == null || hasSignedIn -> CodeStanding.BEING_TRIED
          ended.kind == Kind.NOT_AUTHORIZED -> CodeStanding.REFUSED
          else -> CodeStanding.NOT_KNOWN
        }
        if (ended == null) continue // stepped aside, and nothing is wrong
        // After a break the last state stands until connecting again has failed, as most breaks are short.
        if (hasState) broke(ended) else know(null, ended)
        failures = if (hasState && started.elapsedNow() >= HELD) 1 else failures + 1
        hurry.tryReceive()
        withTimeoutOrNull(pause(failures, ended)) { hurry.receive() }
      }
    }

    private fun codeOrNull(): String? {
      secrets.problem?.let {
        know(null, StatusProblem(Kind.CODE_NEEDED, it))
        return null
      }
      return secrets.open(row.sealed_code, row.id).also { if (it == null) know(null, StatusProblem(Kind.CODE_NEEDED, CODE_NEEDED)) }
    }

    /** Why the connection ended, or null when it was given up for someone else to connect. */
    private suspend fun connectedUnlessAskedAside(target: PrinterTarget, heard: suspend (Heard) -> Unit): StatusProblem? = coroutineScope {
      val following = async {
        connection(target.serial).withLock {
          try {
            source.follow(target, timing.fullWithin, heard)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            // Whatever it was, the other machines and the server go on. The type alone, as a message can hold anything.
            if (lastLogged != Kind.UNREACHABLE.name) log.error("reading machine '{}' went wrong: {}", row.name, e.javaClass.name)
            StatusProblem(Kind.UNREACHABLE, "The machine could not be read, for a reason the server did not expect.")
          }
        }
      }
      val asked = launch {
        askedToStepAside.first { it > 0 }
        following.cancel()
      }
      try {
        following.await()
      } catch (_: CancellationException) {
        currentCoroutineContext().ensureActive()
        null
      } finally {
        asked.cancel()
      }
    }

    private suspend fun report(heard: Heard.State) {
      try {
        reported(row, heard)
        couldFollowUp = true
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (couldFollowUp) log.error("what machine '{}' said could not be followed up", row.name, e)
        couldFollowUp = false
      }
    }

    private fun pause(failures: Int, problem: StatusProblem): Duration {
      if (problem.kind in NEEDS_A_PERSON) return timing.retryRefused
      val longest = minOf(timing.retryFirst * (1 shl (failures - 1).coerceAtMost(MAX_DOUBLINGS)), timing.retryAtMost)
      return longest * Random.nextDouble(0.5, 1.0)
    }

    /** Passes changes on, no more often than they are worth. The last one is never left out. */
    private suspend fun push() {
      var pushed: MachineStatus? = null
      var at = TimeSource.Monotonic.markNow()
      for (signal in moved) {
        while (true) {
          val status = now() ?: break
          val wait = when (status.differenceFrom(pushed)) {
            Difference.NONE -> break
            Difference.DOING -> Duration.ZERO
            Difference.SOMETHING -> timing.pushEvery - at.elapsedNow()
            Difference.PROGRESS -> timing.pushProgressEvery - at.elapsedNow()
          }
          if (wait > Duration.ZERO) {
            withTimeoutOrNull(wait) { moved.receive() }
            continue
          }
          changed(status)
          pushed = status
          at = TimeSource.Monotonic.markNow()
        }
      }
    }
  }

  /** What is known of the access code a machine is connected to with. */
  private enum class CodeStanding { BEING_TRIED, TAKEN, REFUSED, NOT_KNOWN }

  /** See [link]. */
  class MachineLink(val last: Heard.State, val starter: PrintStarter, val heard: SharedFlow<Heard>)

  private companion object {
    /** How long a connection must have lasted for its end to be no sign of trouble. */
    val HELD = 1.minutes
    const val MAX_DOUBLINGS = 10
    const val BROKEN = "broken"
    val NEEDS_A_PERSON = setOf(Kind.NOT_AUTHORIZED, Kind.CERTIFICATE_CHANGED, Kind.WRONG_PRINTER)
  }
}

/** For the log. The problem's own message can name an address or a serial. */
private fun Kind.logged() = when (this) {
  Kind.UNKNOWN_HOST -> "its address is not known"
  Kind.UNREACHABLE -> "it does not answer"
  Kind.PORT_CLOSED -> "its port is closed"
  Kind.TLS_FAILED -> "no secure connection"
  Kind.WRONG_PRINTER -> "another printer answers"
  Kind.CERTIFICATE_CHANGED -> "its certificate is not the one it was added with"
  Kind.UNKNOWN_ISSUER -> "its certificate is from an unknown authority"
  Kind.NOT_AUTHORIZED -> "the access code was refused"
  Kind.SIGN_IN_FAILED -> "the sign-in failed"
  Kind.NOT_ALLOWED_TO_LISTEN -> "it does not let the server listen"
  Kind.NO_REPORT -> "it is connected but says nothing"
  Kind.CONNECTION_CLOSED -> "the connection was closed"
  Kind.REQUEST_REFUSED -> "it refused to tell its state"
  Kind.CODE_NEEDED -> "the access code must be entered again"
}

private enum class Difference { NONE, PROGRESS, SOMETHING, DOING }

private fun MachineStatus.differenceFrom(old: MachineStatus?): Difference = when {
  old == null || machineName != old.machineName || problem != old.problem -> Difference.DOING
  state?.activityName != old.state?.activityName || state?.jobName != old.state?.jobName -> Difference.DOING
  state?.withoutTime() == old.state?.withoutTime() -> Difference.NONE
  state?.withoutProgress() == old.state?.withoutProgress() -> Difference.PROGRESS
  else -> Difference.SOMETHING
}

private fun PrinterState.withoutTime() = copy(updatedAtEpochMillis = 0)

private fun PrinterState.withoutProgress() = copy(
  updatedAtEpochMillis = 0, progressPercent = null, remainingMinutes = null, layer = null,
  amsUnits = amsUnits.map { it.copy(humidity = null, temperatureCelsius = null) },
  nozzleTemperature = null, bedTemperature = null,
)
