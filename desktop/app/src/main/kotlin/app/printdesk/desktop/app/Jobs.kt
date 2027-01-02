package app.printdesk.desktop.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.printdesk.desktop.Dispatcher
import app.printdesk.desktop.InputFilament
import app.printdesk.desktop.PrintFiles
import app.printdesk.desktop.ServerRefusal
import app.printdesk.engine.SliceChanged
import app.printdesk.desktop.SliceUsage
import app.printdesk.engine.SlicedJob
import app.printdesk.engine.requireEveryFilament
import app.printdesk.engine.requireIntact
import app.printdesk.desktop.sliceInputs
import app.printdesk.model.Adjustment
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.JobPackage
import app.printdesk.model.JobPrint
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintSlice
import app.printdesk.model.PrintStatus
import app.printdesk.model.Project
import app.printdesk.model.ReportSlice
import app.printdesk.model.ReportSliceFailure
import app.printdesk.model.SavePrintJob
import app.printdesk.model.SavePrintMachine
import app.printdesk.model.SliceOn
import app.printdesk.model.Slicing
import app.printdesk.model.isActive
import app.printdesk.model.machineSettings
import app.printdesk.status.LanSendPlan
import app.printdesk.status.SendOverLan
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What a print is waiting for while the server has it as being sliced. */
enum class SlicingHere { Now, Waiting, Elsewhere, OnServer }

/**
 * The server's jobs as last read, and everything the app does with them (D107). Every screen shows
 * jobs from here, so a change is seen everywhere at once. One worker slices, whatever screen is in
 * front. [changed] reads one job again: it is what the server's word that a job changed comes to (D110).
 */
class Jobs(private val services: Services) {
  private val known = mutableStateMapOf<String, PrintJob>()
  /** Deleted here, so that an answer on its way does not bring one back. */
  private val gone = mutableSetOf<String>()
  private var files: PrintFiles? = null
  /** Goes up when the files on this computer change, which nothing else would tell a screen. */
  private var filesSeen by mutableIntStateOf(0)

  /** True once the jobs with something left to do have been read. */
  var loaded by mutableStateOf(false)
    private set
  var finishedLoaded by mutableStateOf(false)
    private set
  /** Why the jobs could not be read the last time, or null. */
  var unread: String? by mutableStateOf(null)
    private set
  /** Why the last thing asked for was not done, until something else is asked for. */
  var refusal: String? by mutableStateOf(null)
  /** The print being handed to the printer app, which can take some seconds. */
  var sending: String? by mutableStateOf(null)
    private set
  private var working: String? by mutableStateOf(null)
  /** The print the server is being asked to send to its machine, until it has answered. From then on the print itself says so. */
  var askingToSend: String? by mutableStateOf(null)
    private set
  /** Why the server would not begin to send a print, by [attempt]. What went wrong after that is in the print's own message. */
  private val notBegun = mutableStateMapOf<Pair<String, String?>, String>()
  /** On another machine it is another matter. */
  private val JobPrint.attempt get() = id to machineId

  /** What can be set on top of the presets when slicing, as the server has it (D112). Null until it could be read. */
  var adjustments: List<Adjustment>? by mutableStateOf(null)
    private set

  /** How the server slices (D115). Null when it is too old to, or has not been asked yet. */
  var slicing: Slicing? by mutableStateOf(null)
    private set
  /** The print whose file is on its way from the server. */
  var fetching: String? by mutableStateOf(null)
    private set

  private val wake = Channel<Unit>(Channel.CONFLATED)
  /** The slicer runs once at a time, also when a connection ended while it ran and another began. */
  private val slicer = Mutex()
  /** What the last slice made, for the copies of the same plate that come after it. */
  private var last: Pair<List<String>, Made>? = null

  /** How often the server failed at a print, by its id. */
  private val tries = HashMap<String, Int>()

  private sealed interface Made {
    data class Slice(val sliced: SlicedJob) : Made
    data class Failed(val why: String) : Made
  }

  /** Starts afresh for [server], with what this computer has kept for it. */
  fun start(server: String) {
    forget()
    files = PrintFiles(services.workRoot, server)
  }

  fun forget() {
    known.clear()
    gone.clear()
    files = null
    last = null
    loaded = false
    finishedLoaded = false
    unread = null
    refusal = null
    sending = null
    working = null
    adjustments = null
    slicing = null
    fetching = null
    askingToSend = null
    notBegun.clear()
  }

  // What there is

  private val newestFirst = compareByDescending<PrintJob> { it.createdAtEpochMillis }.thenByDescending { it.id }

  val active: List<PrintJob> get() = known.values.filter { it.status.isActive }.sortedWith(newestFirst)
  val finished: List<PrintJob> get() = known.values.filter { !it.status.isActive }.sortedWith(newestFirst)
  fun ofProject(projectId: String): List<PrintJob> = known.values.filter { it.projectId == projectId }.sortedWith(newestFirst)
  fun job(id: String): PrintJob? = known[id]

  /** How many jobs wait for the person: to be sent, or looked at. */
  val waiting: Int get() = known.values.count { it.status.waitsForYou }

  /** The print's sliced file, when it is on this computer. */
  fun local(print: JobPrint): SlicedJob? {
    filesSeen
    return files?.of(print)
  }

  /** Whether the print was sliced on this computer, its file here or not. */
  fun slicedHere(print: JobPrint): Boolean = print.slice?.slicedOn == services.computer || files?.knew(print) == true

  /** Whether the print's file can be had: it is on this computer, or the server has it. */
  fun hasFile(print: JobPrint): Boolean = local(print) != null || print.slice?.file != null

  /** Whether the server can slice this print now. */
  fun serverSlices(print: JobPrint): Boolean = slicing?.let { it.enabled && it.engines.any { has -> has.engine == print.engine } } == true

  fun slicingHere(print: JobPrint): SlicingHere {
    filesSeen
    if (print.sliceOn == SliceOn.SERVER) return SlicingHere.OnServer
    return if (working == print.id) SlicingHere.Now else if (files?.isClaimed(print) == true) SlicingHere.Waiting else SlicingHere.Elsewhere
  }

  /** Takes a job as the server has just sent it, unless what is known is newer. */
  private fun put(job: PrintJob) {
    val before = known[job.id]
    if (job.id in gone || (before != null && before.updatedAtEpochMillis > job.updatedAtEpochMillis)) return
    if (before != job) known[job.id] = job
    if (job.prints.any { it.status == PrintStatus.SLICING }) wake.trySend(Unit)
  }

  // Reading

  /** Reads one job again. One that is no longer there goes. */
  suspend fun changed(id: String) {
    val session = services.session ?: return
    val found = withContext(services.io) { session.jobs.printJob(id) }
    if (services.session !== session) return
    if (found == null) known.remove(id) else put(found)
  }

  /** Reads the jobs with something left to do, and with [projectId] or [finished] those of a project or those that are over as well. */
  suspend fun refresh(projectId: String? = null, finished: Boolean = false) = reading {
    read(null, true)
    loaded = true
    if (projectId != null) read(projectId, null)
    if (finished) {
      read(null, false)
      finishedLoaded = true
    }
  }

  /** Reads what a screen shows, and says in [unread] when that fails. */
  private suspend fun reading(read: suspend () -> Unit): Boolean {
    val session = services.session ?: return false
    return try {
      read()
      unread = null
      true
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      if (services.session === session) unread = if (e is ServerRefusal && e.status == 404) "This server has no jobs yet. Update it to make them." else "The jobs could not be read: ${e.message ?: "the server did not answer"}"
      false
    }
  }

  /** Reads the adjustments again. When that fails, those read before stand. */
  suspend fun learnAdjustments() {
    val session = services.session ?: return
    val found = try {
      withContext(services.io) { session.jobs.adjustments() }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      return
    }
    if (services.session === session) adjustments = found
  }

  /** Asks again how the server slices. When that fails, what was known stands. */
  suspend fun learnSlicing() {
    val session = services.session ?: return
    val found = try {
      withContext(services.io) { session.jobs.slicing() }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      return
    }
    if (services.session === session) slicing = found
  }

  suspend fun refreshJob(id: String): Boolean = reading { changed(id) }

  /** A project was deleted, and its jobs went with it. */
  fun projectGone(projectId: String) {
    known.values.filter { it.projectId == projectId }.forEach { known.remove(it.id) }
  }

  /** Jobs carry their project's name, so those of one that has another name now are read again. */
  suspend fun renamed(projects: List<Project>) {
    for (project in projects) if (known.values.any { it.projectId == project.id && it.projectName != project.name }) refresh(project.id)
  }

  private suspend fun read(projectId: String?, active: Boolean?) {
    val session = services.session ?: return
    val found = mutableListOf<PrintJob>()
    var complete: Boolean
    do {
      val page = withContext(services.io) { session.jobs.printJobs(projectId, active, PAGE, found.lastOrNull()?.id) }
      if (services.session !== session) return
      found += page
      complete = page.size < PAGE
    } while (!complete && active == true) // History is read only as far back as one page.
    found.forEach(::put)
    // One that is no longer among them was deleted, or has become something else.
    val ids = found.map { it.id }.toSet()
    val oldest = found.lastOrNull()?.createdAtEpochMillis ?: 0
    val missing = known.values.filter { job ->
      job.id !in ids && (projectId == null || job.projectId == projectId) && (active == null || job.status.isActive == active) && (complete || job.createdAtEpochMillis > oldest)
    }
    for (job in missing) changed(job.id)
  }

  // Doing

  /** Makes a job, which the server then slices, or this computer when the server is too old to (D115). Throws what the server answers. */
  suspend fun create(request: CreatePrintJob): PrintJob {
    val session = services.session ?: throw IllegalStateException("Not connected.")
    if (slicing == null) learnSlicing()
    val asked = if (slicing != null) request.copy(sliceOn = SliceOn.SERVER) else request
    val job = withContext(services.io) { session.jobs.createPrintJob(asked).also { made -> files?.claim(made.id, made.prints.filter { it.sliceOn == SliceOn.DESKTOP }) } }
    filesSeen++
    put(job)
    return job
  }

  /** Does something to a job, not held to the screen that asked. What goes wrong is said in [refusal], and the job read again. */
  private fun act(jobId: String, action: suspend (Session) -> Unit) {
    val session = services.session ?: return
    refusal = null
    services.scope.launch {
      try {
        action(session)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (services.session !== session) return@launch
        refusal = (e.message ?: "The server did not answer.").replaceFirstChar { it.uppercase() }
        reading { changed(jobId) }
      }
    }
  }

  private suspend fun ask(change: () -> PrintJob) = put(withContext(services.io) { change() })

  fun saveDetails(job: PrintJob, name: String, orderRef: String?, note: String?, saved: () -> Unit = {}) = act(job.id) { session ->
    ask { session.jobs.savePrintJob(job.id, SavePrintJob(name, note, orderRef)) }
    saved()
  }

  fun delete(job: PrintJob, deleted: () -> Unit = {}) = act(job.id) { session ->
    withContext(services.io) {
      session.jobs.deletePrintJob(job.id)
      files?.forgetJob(job.id)
    }
    gone += job.id
    known.remove(job.id)
    filesSeen++
    deleted()
  }

  /** Has prints sliced anew: by the server where it can, and otherwise here, whatever is on disk. Copies of a plate still share the one new slice. */
  fun reslice(job: PrintJob) = act(job.id) { session ->
    val (there, prints) = job.prints.filter { it.status == PrintStatus.READY || it.status == PrintStatus.FAILED }.partition(::serverSlices)
    for (print in there) ask { session.jobs.reslicePrint(job.id, print.id, SliceOn.SERVER) }
    if (prints.isEmpty()) return@act
    last = null
    withContext(services.io) {
      files?.forgetSlices(prints)
      files?.claim(job.id, prints)
    }
    filesSeen++
    for (print in prints) ask { session.jobs.reslicePrint(job.id, print.id) }
  }

  /** Has the server try a print once more. With [anyWeight] it takes a slice far lighter than before. */
  fun sliceThere(job: PrintJob, print: JobPrint, anyWeight: Boolean = false) = act(job.id) { session ->
    ask { session.jobs.reslicePrint(job.id, print.id, SliceOn.SERVER, anyWeight) }
  }

  /** Has this computer slice prints that the server or another computer sliced, or was to. */
  fun sliceHere(job: PrintJob, prints: List<JobPrint>) = act(job.id) { session ->
    last = null
    withContext(services.io) { files?.claim(job.id, prints) }
    filesSeen++
    for (print in prints) {
      if (print.status == PrintStatus.SLICING && print.sliceOn == SliceOn.DESKTOP) wake.trySend(Unit) else ask { session.jobs.reslicePrint(job.id, print.id) }
    }
  }

  fun sliceHere(job: PrintJob, print: JobPrint) = sliceHere(job, listOf(print))

  fun move(job: PrintJob, print: JobPrint, to: Target) = act(job.id) { session ->
    // For another printer it is sliced again: by the server if it is the server's, and otherwise here, where the person is. One that was being sliced stays with whoever has it.
    if (to.printerId != print.printerId && print.status != PrintStatus.SLICING && print.sliceOn == SliceOn.DESKTOP) {
      withContext(services.io) { files?.claim(job.id, listOf(print)) }
      filesSeen++
    }
    ask { session.jobs.savePrintMachine(job.id, print.id, SavePrintMachine(to.machineId, to.printerId)) }
  }

  fun setStatus(job: PrintJob, print: JobPrint, status: PrintStatus) = act(job.id) { session ->
    if (status == PrintStatus.SLICING && print.sliceOn == SliceOn.DESKTOP) {
      withContext(services.io) { files?.claim(job.id, listOf(print)) }
      filesSeen++
    }
    ask { session.jobs.savePrintStatus(job.id, print.id, status) }
  }

  fun markDone(job: PrintJob) = act(job.id) { session ->
    for (print in job.prints) if (print.status.isActive) ask { session.jobs.savePrintStatus(job.id, print.id, PrintStatus.DONE) }
  }

  /** Lets the printer app start, since a print is likely to be sent soon. */
  fun prepareToSend() {
    services.scope.launch { withContext(services.io) { runCatching { services.driver.prepare() } } }
  }

  /** Gets a print's file from the server unless it is here, and then goes on with [then]. */
  fun fetch(job: PrintJob, print: JobPrint, then: () -> Unit) {
    if (fetching != null) return
    act(job.id) { session ->
      fetched(session, job, print)
      then()
    }
  }

  private suspend fun fetched(session: Session, job: PrintJob, print: JobPrint): SlicedJob {
    local(print)?.let { return it }
    fetching = print.id
    return try {
      withContext(services.io) {
        (files ?: throw IllegalStateException("Not connected.")).fetch(job, print, { session.jobs.sliceRecord(job.id, print.id) }) { into -> session.jobs.downloadSliced(job.id, print.id, into) }
      }
    } finally {
      fetching = null
      filesSeen++
    }
  }

  /** Hands a print's file to the printer app, and then tells the server. */
  fun send(job: PrintJob, print: JobPrint) {
    if (sending != null || !hasFile(print)) return
    act(job.id) { session ->
      sending = print.id
      try {
        val made = fetched(session, job, print)
        withContext(services.io) {
          made.requireIntact()
          made.requireEveryFilament()
          try {
            services.driver.send(made)
          } catch (e: SliceChanged) {
            throw e
          } catch (e: Exception) {
            throw IllegalStateException("${services.driver.name} could not be opened: ${e.message ?: e::class.simpleName}", e)
          }
        }
        try {
          ask { session.jobs.markPrintSent(job.id, print.id) }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          throw IllegalStateException("${print.plateName} was opened in ${services.driver.name}, but the server was not told: ${e.message ?: "it did not answer"}", e)
        }
      } finally {
        sending = null
      }
    }
  }

  // Sending from the server (D118)

  /** Whether the server can send this print to its machine: that is switched on there, and the server has the file. */
  fun serverSends(print: JobPrint): Boolean = print.slice?.file != null && services.watch.takesFromServer(print.machineId)

  /** True from the press until the machine prints it or the server says why not. Meanwhile nothing else may send it. */
  fun isServerSending(print: JobPrint): Boolean = askingToSend == print.id || print.lanSend != null

  val isServerSending: Boolean get() = known.values.any { job -> job.prints.any { it.lanSend != null } }

  /** Why a print that is ready was not sent the last time. */
  fun whyNotSent(print: JobPrint): String? = if (print.status == PrintStatus.READY && !isServerSending(print)) notBegun(print) ?: print.message else null

  fun forgetNotBegun(print: JobPrint) { notBegun.remove(print.attempt) }
  fun notBegun(print: JobPrint): String? = notBegun[print.attempt]

  /** What the server would do with a print now. Throws what it answers. */
  suspend fun checkSend(job: PrintJob, print: JobPrint, how: SendOverLan): LanSendPlan {
    val session = services.session ?: throw IllegalStateException("Not connected.")
    return withContext(services.io) { session.jobs.checkSendOverLan(job.id, print.id, how) }
  }

  /** Has the server send a print to its machine and start it. Does nothing while that is already going on. */
  fun sendFromServer(job: PrintJob, print: JobPrint, how: SendOverLan) {
    val session = services.session ?: return
    val now = known[job.id]?.prints?.firstOrNull { it.id == print.id } ?: return
    if (askingToSend != null || sending == print.id || now.status != PrintStatus.READY || now.lanSend != null) return
    askingToSend = print.id
    notBegun.remove(print.attempt)
    services.scope.launch {
      try {
        ask { session.jobs.sendOverLan(job.id, print.id, how) }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (services.session !== session) return@launch
        // It can have begun all the same, when only the answer was lost. Then the print says so.
        reading { changed(job.id) }
        notBegun[print.attempt] = (e.message ?: "The server did not answer.").replaceFirstChar { it.uppercase() }
      } finally {
        if (services.session === session) askingToSend = null
      }
    }
  }

  // Old files

  /** Earlier slices, and the files of jobs that are over. Nothing until it is known which those are. */
  suspend fun oldFiles(): SliceUsage {
    if (!loaded) return SliceUsage(0, 0)
    val needed = active.map { it.id }.toSet()
    return withContext(services.io) { runCatching { files?.old(needed) }.getOrNull() ?: SliceUsage(0, 0) }
  }

  /** Clears them, after asking afresh which jobs still need theirs. */
  suspend fun clearOldFiles(): SliceUsage {
    read(null, true)
    val needed = active.map { it.id }.toSet()
    // Not while the slicer is at work in one of the folders.
    return slicer.withLock { withContext(services.io) { files?.clearOld(needed) ?: SliceUsage(0, 0) } }.also { filesSeen++ }
  }

  // Slicing

  private fun next(): Pair<PrintJob, JobPrint>? = known.values.sortedWith(newestFirst.reversed()).firstNotNullOfOrNull { job ->
    job.prints.firstOrNull { it.status == PrintStatus.SLICING && it.sliceOn == SliceOn.DESKTOP && files?.isClaimed(it) == true }?.let { job to it }
  }

  /**
   * Slices what this computer is to slice, one at a time, for as long as [session] lasts. Prints left
   * over from before are among the first jobs read, so they are taken up again at launch. While the
   * server cannot be reached nothing is given up: it is tried again.
   */
  suspend fun work(session: Session) {
    learnSlicing()
    while (true) {
      if (!loaded && !refresh()) {
        delay(RETRY)
        continue
      }
      val (job, print) = next() ?: run { wake.receive(); null } ?: continue
      working = print.id
      try {
        slice(session, job, print)
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        // The server is out of reach. What was made is kept in [last], so it is only reported the next time.
        working = null
        delay(RETRY)
        refresh()
      } finally {
        working = null
      }
    }
  }

  /** Slices one print and tells the server how that went. Throws only when the server could not be told. */
  private suspend fun slice(session: Session, job: PrintJob, print: JobPrint) {
    suspend fun failed(why: String) = ask { session.jobs.reportSliceFailure(job.id, print.id, ReportSliceFailure(print.printerId, why)) }
    try {
      val same = listOf(job.id, print.plateId, print.printerId)
      val made = last?.takeIf { it.first == same }?.second ?: slicer.withLock { withContext(services.io) { make(session, job, print) } }
      last = same to made
      when (made) {
        is Made.Failed -> failed(made.why)
        is Made.Slice -> {
          val sliced = made.sliced
          val why = withContext(services.io) {
            try {
              files?.add(job, print, sliced)
              null
            } catch (e: Exception) {
              // The shared slice is not what it was, so it is no use to the next copy either.
              last = null
              e.message ?: "its file could not be kept"
            }
          }
          filesSeen++
          if (why != null) return failed("The sliced file could not be kept: $why")
          val slice = PrintSlice(sliced.printSeconds, sliced.grams.sum(), sliced.grams, sliced.fingerprint, services.computer, adjustments = sliced.job.adjustments)
          ask { session.jobs.reportSlice(job.id, print.id, ReportSlice(print.printerId, slice)) }
          share(session, job, print)
        }
      }
    } catch (_: kotlinx.serialization.SerializationException) {
      // An answer this app does not understand will not get better by asking again.
      failed("The server's answer was not understood. This app may be older than the server.")
    } catch (e: ServerRefusal) {
      when (e.status) {
        // Someone changed the print meanwhile; what it is now decides what comes next.
        409 -> changed(job.id)
        404 -> {
          changed(job.id)
          if (known[job.id]?.prints?.any { it.id == print.id } == true) failed("The server could not say what to slice: ${e.message}")
        }
        // Perhaps out of sorts for a moment. But one print it never manages must not hold up the others.
        else -> {
          val tried = (tries[print.id] ?: 0) + 1
          tries[print.id] = tried
          if (tried < TRIES) throw e
          tries.remove(print.id)
          failed("The server could not do its part: ${e.message}")
        }
      }
    }
  }

  /** Gives the server the file of a print sliced here, unless it has it from another copy. It is for other computers and for later, so nothing is said when it fails. */
  private suspend fun share(session: Session, job: PrintJob, print: JobPrint) {
    val sliced = known[job.id]?.prints?.firstOrNull { it.id == print.id } ?: return
    if (slicing == null || sliced.slice == null || sliced.slice?.file != null) return
    val here = local(sliced) ?: return
    try {
      withContext(services.io) { session.jobs.uploadSliced(job.id, print.id, here.file) }
      changed(job.id)
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
    }
  }

  /** Throws when the server cannot be reached to say what to slice; whatever goes wrong after that is the print's failure. */
  private fun make(session: Session, job: PrintJob, print: JobPrint): Made {
    val pkg = try {
      session.jobs.printPackage(job.id, print.id)
    } catch (e: ServerRefusal) {
      return if (e.status == 422) Made.Failed(e.message ?: "the server will not have it sliced") else throw e
    }
    return try {
      Made.Slice(Dispatcher(session.api, services.slicers, services.workRoot).slice(pkg, inputsOf(pkg, job)))
    } catch (e: ServerRefusal) {
      throw e
    } catch (e: Exception) {
      if (e is java.net.SocketException || e is java.net.http.HttpTimeoutException) throw e
      Made.Failed(e.message ?: "Slicing failed.")
    }
  }

  private fun inputsOf(pkg: JobPackage, job: PrintJob): String {
    val seams = services.recent.firstOrNull { it.id == job.projectId }?.seams.orEmpty().filter { it.job == pkg.jobName }
    return sliceInputs(pkg.jobId, pkg.printer.id, pkg.machine, pkg.process, pkg.filaments.map { InputFilament(it.slot, it.color.hex, it.preset) }, seams, services.slicers[pkg.engine], pkg.adjustments.machineSettings, pkg.parts)
  }

  private companion object {
    const val PAGE = 200
    val RETRY = 15.seconds
    const val TRIES = 3
  }
}

/** Where a print goes: a machine, or only the printer it is sliced for when none is chosen. */
data class Target(val printerId: String, val machineId: String? = null)

/** Whether a job with this overall status is the person's turn. */
val PrintStatus.waitsForYou: Boolean get() = this == PrintStatus.READY || this == PrintStatus.FAILED || this == PrintStatus.ATTENTION

internal val POLL = 15.seconds

/**
 * Keeps what a screen shows of the jobs up to date while it is in front: read at once, and then as
 * the server says what changes (D110). While it cannot be heard they are read every 15 seconds.
 * [asked] going up reads at once.
 */
@Composable
internal fun KeepJobsFresh(services: Services, asked: Int, projectId: String? = null, jobId: String? = null, finished: Boolean = false) {
  val live = services.live
  // A send is soon over, so without the connection it is asked about more often.
  val hurried = !live.isUp && services.jobs.isServerSending
  LaunchedEffect(services.session, asked, projectId, jobId, finished, live.rounds, live.isUp, hurried) {
    while (true) {
      services.jobs.refresh(projectId, finished)
      // A job that is over is not among the active ones.
      if (jobId != null) services.jobs.refreshJob(jobId)
      if (live.isUp && services.jobs.unread == null) awaitCancellation()
      delay(if (hurried) 2.seconds else POLL)
    }
  }
}
