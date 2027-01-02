package app.printdesk.server

import app.printdesk.server.db.Machine as Row
import app.printdesk.server.db.PrintdeskDb
import app.printdesk.status.Camera
import app.printdesk.status.CameraKind
import app.printdesk.status.CameraState
import app.printdesk.status.StatusProblem
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory

/** How long cameras wait for things. Tests make them hurry. */
class CameraTiming(
  /** How long a camera stays connected once nobody watches, for someone who comes right back. */
  val linger: Duration = 5.seconds,
  /** How long a connection must have shown something for its end to be no sign of trouble. */
  val held: Duration = 10.seconds,
  /** The pause after a connection that showed something for a while: some printers end each after a minute. */
  val retrySoon: Duration = 300.milliseconds,
  /** The pause after a first failure. It doubles with each that follows. */
  val retryFirst: Duration = 2.seconds,
  val retryAtMost: Duration = 1.minutes,
  /** The pause once the printer turned the camera's connection away, as it does when another program watches. */
  val retryBusy: Duration = 30.seconds,
  /** How old a still can be before another is taken for someone who asks. */
  val stillFresh: Duration = 2.minutes,
  /** How long no still is tried for after one could not be taken. */
  val stillRetry: Duration = 5.minutes,
  /** How long a request waits for a still, or for how a try goes. */
  val answerWithin: Duration = 20.seconds,
  /** After this someone has to say that they are still watching. */
  val watchFor: Duration = 1.hours,
)

/** What keeps cameras from taking more of the server than they should. */
class CameraLimits(
  /** Connected to at once. */
  val machines: Int = 6,
  /** People watching one machine. */
  val viewers: Int = 8,
)

/**
 * Shows what the machines' cameras see (D121), where a person switched that on. However many watch
 * a machine, there is one connection to its camera, and only while someone does. Nothing is stored:
 * the newest picture of each is kept in memory, and goes when the camera is switched off.
 */
class Cameras(
  private val scope: CoroutineScope,
  private val db: PrintdeskDb,
  private val watch: MachineWatch,
  private val secrets: Secrets,
  private val source: CameraSource,
  private val clock: () -> Long,
  private val timing: CameraTiming = CameraTiming(),
  private val limits: CameraLimits = CameraLimits(),
) {
  private val log = LoggerFactory.getLogger(Cameras::class.java)
  private val relays = HashMap<String, Relay>()

  /** One per serial, held while connected, as many printers allow one connection to their camera. */
  private val connections = ConcurrentHashMap<String, Mutex>()

  val watchFor: Duration get() = timing.watchFor

  /** How many cameras the server is connected to, or is about to be. */
  val connectedCount: Int @Synchronized get() = relays.values.count { it.isRunning }

  // ---- What can be asked ----

  /** Null when there is no such machine. Contacts nothing. */
  @Synchronized
  fun camera(machineId: String): Camera? = row(machineId)?.let { row -> relay(row)?.camera() ?: off(row) }

  fun switch(machineId: String, on: Boolean): Camera? {
    row(machineId) ?: return null
    db.machineQueries.setCamera(if (on) 1 else 0, machineId)
    return camera(machineId)
  }

  /** Connects now, whatever went wrong before, and answers how that went. Only for a person who asks. */
  suspend fun test(machineId: String): Camera? {
    val relay = synchronized(this) { relay(row(machineId) ?: return null) } ?: return camera(machineId)
    relay.tryNow()
    return relay.camera()
  }

  class Still(val bytes: ByteArray, val contentType: String, val takenAt: Long)

  /** The newest picture, or a new one when that is old and there is no known reason why none could be had. Null when there is none. */
  suspend fun still(machineId: String): Still? = synchronized(this) { row(machineId)?.let(::relay) }?.still()

  /** Why [still] had none. */
  @Synchronized
  fun whyNoStill(machineId: String): String? = row(machineId)?.let { row -> relay(row)?.whyNoStill ?: off(row).message }

  /** Joins those who watch a machine; null when there is no such machine. To be given to [leave] in the end. */
  @Synchronized
  internal fun join(machineId: String, tokenId: String?): Viewer? {
    val row = row(machineId) ?: return null
    val viewer = Viewer(tokenId)
    relay(row)?.join(viewer) ?: viewer.end(off(row))
    return viewer
  }

  internal fun leave(viewer: Viewer) = synchronized(this) { relays.values.forEach { it.leave(viewer) } }

  /** What to say to a viewer that has watched for [watchFor]. */
  internal fun paused(machineId: String): Camera? =
    camera(machineId)?.copy(state = CameraState.PAUSED, message = "Paused after ${timing.watchFor}, so that a forgotten window does not keep the camera busy.")

  // ---- What can change ----

  /** To be called when machines were saved or deleted. Who watches one that is gone, or switched off, is told so. */
  @Synchronized
  fun machinesChanged() {
    val rows = db.machineQueries.machines().executeAsList().associateBy { it.id }
    for (id in relays.keys.toList()) rows[id]?.let(::relay) ?: relays.remove(id)?.close(null)
  }

  /** Ends what is watched with a token that has just been revoked. */
  @Synchronized
  fun tokenRevoked(tokenId: String) = relays.values.forEach { it.endThoseWith(tokenId) }

  /** Ends every connection, and waits until they are closed. */
  suspend fun stop() {
    val jobs = synchronized(this) { relays.values.mapNotNull { it.close(null) }.also { relays.clear() } }
    jobs.forEach { it.cancelAndJoin() }
  }

  private fun row(id: String): Row? = db.machineQueries.machineById(id).executeAsOneOrNull()

  /** The relay of a machine as it is now, or null where the camera is off. Call with the lock held. */
  private fun relay(row: Row): Relay? {
    val old = relays[row.id]
    if (row.camera != 0L) {
      if (old != null && old.connectsAs(row)) return old
      old?.close(null)
      return Relay(row).also { relays[row.id] = it }
    }
    relays.remove(row.id)?.close(off(row))
    return null
  }

  private fun off(row: Row) = Camera(
    row.id, enabled = false, kind = kindsOf(row).singleOrNull(), state = CameraState.OFF,
    message = "The camera is switched off in Printdesk.", needs = needsOf(kindsOf(row)), offSinceMachineChanged = row.camera_ended != 0L,
  )

  private fun kindsOf(row: Row) = cameraKinds(db.settingsQueries.printerById(row.printer_id).executeAsOneOrNull()?.model.orEmpty())

  /** One machine's camera, for as long as how it is reached stays the same. Its fields are guarded by the lock of [Cameras]. */
  private inner class Relay(private val row: Row) {
    private val kinds = kindsOf(row)
    private val viewers = mutableSetOf<Viewer>()
    private val count = MutableStateFlow(0)
    private var job: Job? = null
    private var state = CameraState.READY
    private var message = READY
    /** How the last try failed, until one goes well. */
    private var trouble: Pair<CameraState, String>? = null
    private var lastTried: Long? = null
    private var still: Still? = null
    /** What only a person can put right, until one asks to try again. */
    @Volatile private var stuck: CameraProblem? = null
    @Volatile private var stillFailed: TimeSource.Monotonic.ValueTimeMark? = null
    private val hurry = Channel<Unit>(Channel.CONFLATED)
    /** Goes up each time it is known how a try went. */
    private val outcomes = MutableStateFlow(0)
    private val stills = MutableStateFlow(0)
    private var lastLogged: CameraState? = null

    val isRunning get() = job != null

    val whyNoStill get() = synchronized(this@Cameras) { trouble?.second ?: "There is no picture yet." }

    fun connectsAs(other: Row) = row.host == other.host && row.serial == other.serial && row.fingerprint == other.fingerprint &&
      row.sealed_code == other.sealed_code && row.printer_id == other.printer_id && kinds == kindsOf(other)

    fun camera(): Camera = synchronized(this@Cameras) {
      Camera(row.id, enabled = true, kinds.singleOrNull(), state, message, needsOf(kinds), lastTried, still?.takenAt)
    }

    /** True once it is among the viewers; false when it is one too many, which it has then been told. */
    fun join(viewer: Viewer): Boolean {
      val tooMany = when {
        viewer.isPerson && viewers.count { it.isPerson } >= limits.viewers -> "${limits.viewers} people are watching this camera already, which is as many as the server lets."
        job == null && connectedCount >= limits.machines -> "The server shows ${limits.machines} cameras already, which is as many as it will at once."
        else -> null
      }
      if (tooMany != null) {
        viewer.end(camera().copy(state = CameraState.TOO_MANY, message = tooMany))
        return false
      }
      viewers += viewer
      count.value = viewers.size
      if (job == null) {
        // What went wrong the last time is no news any more, unless it stands.
        if (stuck == null) become(CameraState.CONNECTING, CONNECTING)
        job = scope.launch { run() }
      }
      viewer.tell(camera())
      if (state == CameraState.LIVE) still?.let { viewer.offer(CameraPart.Picture(it.bytes)) }
      return true
    }

    fun leave(viewer: Viewer) {
      viewers -= viewer
      count.value = viewers.size
    }

    fun endThoseWith(tokenId: String) = viewers.filter { it.tokenId == tokenId }.forEach {
      leave(it)
      it.end(null)
    }

    /** Ends it for good, saying [last] to whoever watches. */
    fun close(last: Camera?): Job? {
      viewers.forEach { it.end(last) }
      viewers.clear()
      count.value = 0
      still = null
      return job.also { job = null; it?.cancel() }
    }

    suspend fun tryNow() {
      stuck = null
      stillFailed = null
      val before = outcomes.value
      whileWatching {
        if (camera().state == CameraState.LIVE) return@whileWatching
        hurry.trySend(Unit)
        withTimeoutOrNull(timing.answerWithin) { outcomes.first { it > before } }
      }
    }

    suspend fun still(): Still? {
      val had = synchronized(this@Cameras) { still }
      val isFresh = had != null && clock() - had.takenAt < timing.stillFresh.inWholeMilliseconds
      val isHopeless = stuck != null || watch.problem(row.id) != null || stillFailed?.let { it.elapsedNow() < timing.stillRetry } == true
      if (isFresh || isHopeless) return had
      val before = stills.value
      val couldTry = whileWatching {
        val outcome = outcomes.value
        withTimeoutOrNull(timing.answerWithin) {
          coroutineScope {
            val failing = launch { outcomes.first { it > outcome && camera().state != CameraState.LIVE } }
            val taking = launch { stills.first { it > before } }
            failing.invokeOnCompletion { taking.cancel() }
            taking.join()
            failing.cancel()
          }
        }
      }
      if (couldTry && stills.value == before) stillFailed = TimeSource.Monotonic.markNow()
      return synchronized(this@Cameras) { still }
    }

    /** Keeps the camera connected during [block], as someone watching would. False when it could not. */
    private suspend fun whileWatching(block: suspend () -> Unit): Boolean {
      val viewer = Viewer(null, isPerson = false)
      if (!synchronized(this@Cameras) { relays[row.id] === this && join(viewer) }) return false
      try {
        block()
      } finally {
        this@Cameras.leave(viewer)
      }
      return true
    }

    private suspend fun run() = coroutineScope {
      val working = launch { keepConnected() }
      while (true) {
        count.first { it == 0 }
        if (withTimeoutOrNull(timing.linger) { count.first { it > 0 } } == null && retire()) break
      }
      working.cancelAndJoin()
      synchronized(this@Cameras) { if (job == null && state in RUNNING) trouble?.let { become(it.first, it.second) } ?: become(CameraState.READY, READY) }
    }

    /** False when someone has come after all. */
    private fun retire(): Boolean = synchronized(this@Cameras) {
      if (viewers.isNotEmpty()) return false
      job = null
      true
    }

    private suspend fun keepConnected() {
      var failures = 0
      while (true) {
        hurry.tryReceive()
        val before = stuck ?: reasonNotToTry()
        val started = TimeSource.Monotonic.markNow()
        var hasShown = false
        val problem = before ?: connect { part ->
          hasShown = true
          show(part)
        }
        if (problem.kind == CameraProblem.Kind.REFUSED || problem.kind == CameraProblem.Kind.NOT_TRUSTED) if (before == null) stuck = problem
        failures = if (hasShown && started.elapsedNow() >= timing.held) 0 else failures + 1
        // Most breaks are over before anyone needs to hear of them.
        if (failures == 0) settle(CameraState.CONNECTING, "Connecting to the camera again…", isOutcome = false)
        else settle(problem.state(), problem.message, isOutcome = true)
        if (stuck != null) hurry.receive() else withTimeoutOrNull(pause(failures, problem)) { hurry.receive() }
      }
    }

    private suspend fun connect(seen: (CameraPart) -> Unit): CameraProblem {
      val code = secrets.open(row.sealed_code, row.id) ?: return CameraProblem(CameraProblem.Kind.REFUSED, secrets.problem ?: CODE_NEEDED)
      val problem = connections.computeIfAbsent(row.serial) { Mutex() }.withLock {
        settle(CameraState.CONNECTING, CONNECTING, isOutcome = false)
        synchronized(this@Cameras) { lastTried = clock() }
        try {
          source.watch(PrinterTarget(row.host, row.serial, code, pinnedSha256 = row.fingerprint), kinds.last(), seen)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          // The type alone, as a message can hold anything.
          log.error("the camera of machine '{}' went wrong: {}", row.name, e.javaClass.name)
          CameraProblem(CameraProblem.Kind.DROPPED, "The camera could not be shown, for a reason the server did not expect.")
        }
      }
      if (problem.kind != CameraProblem.Kind.TURNED_AWAY) return problem
      // The status is read with the same access code. While that works, the code is not what is wrong.
      return if (watch.link(row.id) != null) CameraProblem(
        CameraProblem.Kind.TURNED_AWAY,
        "The printer ended the camera's connection. Another program may be watching, such as Bambu Studio: many printers show their camera to one at a time.",
      ) else CameraProblem(
        CameraProblem.Kind.REFUSED,
        "The printer ended the camera's connection right after the sign-in, most likely because the access code is wrong. It is not tried again by itself, as a printer can shut out whoever keeps sending a wrong code.",
      )
    }

    /** What the machine's status says already, so that the camera need not be asked. */
    private fun reasonNotToTry(): CameraProblem? = when (watch.problem(row.id)?.kind) {
      StatusProblem.Kind.NOT_AUTHORIZED, StatusProblem.Kind.CODE_NEEDED ->
        CameraProblem(CameraProblem.Kind.REFUSED, "The printer does not take the access code Printdesk has, so the camera was not tried. Enter it again under Setup.")
      StatusProblem.Kind.WRONG_PRINTER, StatusProblem.Kind.CERTIFICATE_CHANGED ->
        CameraProblem(CameraProblem.Kind.NOT_TRUSTED, "Another device than the printer that was added answers at its address, so the camera was not tried.")
      else -> null
    }

    private fun show(part: CameraPart) {
      synchronized(this@Cameras) {
        // Of a connection that is on its way out.
        if (relays[row.id] !== this) return
        still = Still(part.bytes, "image/jpeg", clock())
        if (state != CameraState.LIVE) settle(CameraState.LIVE, LIVE_FRAMES, isOutcome = true)
        viewers.forEach { it.offer(part) }
      }
      stillFailed = null
      stills.update { it + 1 }
    }

    private fun settle(state: CameraState, message: String, isOutcome: Boolean) {
      synchronized(this@Cameras) {
        become(state, message)
        if (isOutcome) trouble = if (state == CameraState.LIVE) null else state to message
        viewers.forEach { it.tell(camera()) }
      }
      if (!isOutcome) return
      outcomes.update { it + 1 }
      if (state == lastLogged) return
      lastLogged = state
      log.info("the camera of machine '{}' is now {}", row.name, state.name.lowercase().replace('_', ' '))
    }

    private fun become(state: CameraState, message: String) {
      this.state = state
      this.message = message
    }

    private fun pause(failures: Int, problem: CameraProblem): Duration = when {
      failures == 0 -> timing.retrySoon
      problem.kind in SLOW -> timing.retryBusy
      else -> minOf(timing.retryFirst * (1 shl (failures - 1).coerceAtMost(MAX_DOUBLINGS)), timing.retryAtMost) * Random.nextDouble(0.5, 1.0)
    }
  }

  /**
   * Someone watching. What they are to be told waits here, and never grows: a slow one misses
   * pictures, and gets the newest.
   */
  internal class Viewer(val tokenId: String?, val isPerson: Boolean = true) {
    private var camera: Camera? = null
    private var part: CameraPart? = null
    private var isOver = false
    private val wake = Channel<Unit>(Channel.CONFLATED)

    sealed interface Next {
      class State(val camera: Camera) : Next
      class Part(val part: CameraPart) : Next
    }

    @Synchronized
    fun tell(camera: Camera) {
      if (isOver) return
      this.camera = camera
      wake.trySend(Unit)
    }

    @Synchronized
    fun offer(part: CameraPart) {
      if (isOver) return
      this.part = part
      wake.trySend(Unit)
    }

    /** Ends it, once [last] has been said. */
    @Synchronized
    fun end(last: Camera?) {
      if (last != null) tell(last)
      part = null
      isOver = true
      wake.trySend(Unit)
    }

    /** Waits for the next thing to tell; null when that was all. */
    suspend fun next(): Next? {
      while (true) {
        synchronized(this) {
          camera?.let { camera = null; return Next.State(it) }
          part?.let { part = null; return Next.Part(it) }
          if (isOver) return null
        }
        wake.receive()
      }
    }
  }

  private companion object {
    const val READY = "The camera is not being watched."
    const val CONNECTING = "Connecting to the camera…"
    const val LIVE_FRAMES = "Slow feed: this model sends about one picture a second."

    const val MAX_DOUBLINGS = 10
    val RUNNING = setOf(CameraState.LIVE, CameraState.CONNECTING)
    val SLOW = setOf(
      CameraProblem.Kind.TURNED_AWAY, CameraProblem.Kind.OFF_ON_PRINTER, CameraProblem.Kind.NOT_SUPPORTED, CameraProblem.Kind.REFUSED, CameraProblem.Kind.NOT_TRUSTED,
    )
  }
}

private fun CameraProblem.state() = when (kind) {
  CameraProblem.Kind.UNREACHABLE -> CameraState.UNREACHABLE
  CameraProblem.Kind.NOT_TRUSTED -> CameraState.NOT_TRUSTED
  CameraProblem.Kind.REFUSED -> CameraState.REFUSED
  CameraProblem.Kind.TURNED_AWAY -> CameraState.BUSY
  CameraProblem.Kind.OFF_ON_PRINTER -> CameraState.OFF_ON_PRINTER
  CameraProblem.Kind.NOT_SUPPORTED -> CameraState.NOT_SUPPORTED
  CameraProblem.Kind.DROPPED -> CameraState.INTERRUPTED
}

/** How a model sends what its camera sees, going by its name. For one that is not known, every way there is, in the order to try them. */
internal fun cameraKinds(model: String): List<CameraKind> {
  val name = model.uppercase().replace("BAMBU LAB", "").filter(Char::isLetterOrDigit)
  return when {
    listOf("P1", "A1", "A2").any(name::startsWith) -> listOf(CameraKind.FRAMES)
    listOf("X1", "X2", "P2", "P3", "H2", "H3").any(name::startsWith) -> listOf(CameraKind.VIDEO)
    else -> listOf(CameraKind.VIDEO, CameraKind.FRAMES)
  }
}

private fun needsOf(kinds: List<CameraKind>): String = when (kinds.singleOrNull()) {
  CameraKind.FRAMES ->
    "The server must be able to reach this printer on TCP port ${PrinterCameras.FRAMES_PORT}. There is no camera setting for the local network on this model that is publicly known."
  CameraKind.VIDEO ->
    "On the printer's screen, switch on LAN Mode Liveview (also called LAN Only Liveview) under Settings. The server must be able to reach this printer on TCP port ${PrinterCameras.VIDEO_PORT}."
  null ->
    "Printdesk does not know this model, and tries both ways there are. The server must be able to reach the printer on TCP port ${PrinterCameras.VIDEO_PORT} or ${PrinterCameras.FRAMES_PORT}. If it has a setting called LAN Mode Liveview, switch that on."
}
