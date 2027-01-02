package app.printdesk.server

import app.printdesk.engine.SliceFailed
import app.printdesk.engine.SliceSource
import app.printdesk.engine.SliceTooLight
import app.printdesk.engine.SlicerEngines
import app.printdesk.engine.requireWeight
import app.printdesk.engine.sliceKey
import app.printdesk.engine.weighing
import app.printdesk.engine.whatCounts
import app.printdesk.model.JobPackage
import app.printdesk.model.PresetRef
import app.printdesk.model.PlateEstimate
import app.printdesk.model.PrintSlice
import app.printdesk.model.Project
import app.printdesk.model.ResolveRequest
import app.printdesk.model.EstimateRequest
import app.printdesk.model.SaveSlicing
import app.printdesk.model.ServerSlicer
import app.printdesk.model.ownSettings
import app.printdesk.server.db.PrintdeskDb
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.supervisorScope
import org.slf4j.LoggerFactory
import app.printdesk.model.Slicing as SlicingState

/**
 * Slices the prints that are the server's to slice (D115). What is waiting is what the database says is,
 * so nothing is forgotten in a restart, and a print that is moved, deleted or taken over by a desktop is
 * no longer waiting: if it was being sliced, its slicer is stopped.
 */
class Slicing(
  private val db: PrintdeskDb,
  private val printJobs: PrintJobs,
  private val projects: Projects,
  private val settings: Settings,
  private val packages: Packages,
  private val files: FileStore,
  private val sliced: SlicedFiles,
  private val engines: SlicerEngines,
  private val versions: List<ServerSlicer>,
  /** Everything in it is deleted on starting. */
  private val scratch: File,
) : SliceSource {
  private val log = LoggerFactory.getLogger(Slicing::class.java)
  private val wake = Channel<Unit>(Channel.CONFLATED)
  private val running = ConcurrentHashMap<String, Running>()
  private var work: Job? = null

  private class Running(val what: ServerSlice, val job: Job)

  // How it is set up

  fun state() = SlicingState(
    enabled = db.slicedFileQueries.setting(ENABLED).executeAsOneOrNull()?.toBooleanStrictOrNull() ?: ENABLED_AT_FIRST,
    concurrency = db.slicedFileQueries.setting(CONCURRENCY).executeAsOneOrNull()?.toIntOrNull() ?: 1,
    engines = versions,
  )

  fun save(request: SaveSlicing): SlicingState {
    if (request.concurrency !in 1..MOST_AT_ONCE) throw InvalidException("the server can slice from 1 to $MOST_AT_ONCE plates at once")
    printJobs.saving {
      db.slicedFileQueries.saveSetting(ENABLED, request.enabled.toString())
      db.slicedFileQueries.saveSetting(CONCURRENCY, request.concurrency.toString())
    }
    look()
    return state()
  }

  // What the engines ask for

  override fun file(hash: String): ByteArray = files.get(hash) ?: error("file $hash is missing from the file store")
  override fun flattenedPreset(ref: PresetRef) = version(ref).flattened
  override fun ownSettings(ref: PresetRef) = version(ref).ownSettings()
  private fun version(ref: PresetRef) = settings.presetVersion(ref.presetId, ref.version) ?: error("preset ${ref.name} v${ref.version} is missing")

  // The work

  /** Has it see what there is to slice now. Never waits. */
  fun look() {
    wake.trySend(Unit)
  }

  fun start(scope: CoroutineScope) {
    scratch.deleteRecursively()
    sliced.reconcile()
    log.info("slicers on this server: {}", versions.joinToString { "${it.engine.label} ${it.version ?: "of an unknown version"}" }.ifEmpty { "none" })
    work = scope.launch(Dispatchers.IO) {
      launch { sweepNowAndThen() }
      supervisorScope {
        while (isActive) {
          try {
            arrange()
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            log.error("what there is to slice could not be seen to", e)
            delay(RETRY)
            look()
          }
          wake.receive()
        }
      }
    }
  }

  /** Stops every slicer. Their prints go on waiting, and are taken up at the next start. */
  suspend fun stop() {
    work?.cancelAndJoin()
  }

  private fun CoroutineScope.arrange() {
    val waiting = printJobs.forServer()
    for (each in running.values) if (waiting.none { it.printId == each.what.printId && it.printerId == each.what.printerId }) each.job.cancel()
    val state = state()
    for (next in waiting) {
      if (running.containsKey(next.printId)) continue
      if (!state.enabled) {
        printJobs.failedHere(next, "Slicing on the server is switched off.")
        continue
      }
      if (running.size >= state.concurrency) return
      // Copies of a plate share a slice, so the others wait for the first.
      if (running.values.any { it.what.isCopyOf(next) }) continue
      val job = launch(start = CoroutineStart.LAZY) { slice(next) }
      running[next.printId] = Running(next, job)
      // Not in the work itself, which never begins when it is called off at once.
      job.invokeOnCompletion {
        running.remove(next.printId)
        look()
      }
      job.start()
    }
  }

  private suspend fun slice(what: ServerSlice) {
    var tooLight = false
    val why = try {
      return make(what)
    } catch (e: CancellationException) {
      throw e
    } catch (e: SliceFailed) {
      tooLight = e is SliceTooLight
      e.message
    } catch (e: InvalidException) {
      e.message
    } catch (e: Exception) {
      if (e.isDatabaseBusy) {
        // That says nothing of the plate. It is still waiting, and what was made of it is found again.
        log.warn("print {} has to wait, as the database is busy", what.printId)
        return delay(RETRY)
      }
      log.error("print {} could not be sliced", what.printId, e)
      "The server could not slice it: ${e.message ?: e::class.simpleName}"
    }
    try {
      // The other copies would only fail alike.
      printJobs.failedHere(what, why?.replaceFirstChar { it.uppercase() } ?: "It could not be sliced.", tooLight)
    } catch (e: Exception) {
      // It is still waiting, and is tried again. Not at once, as whatever this is may take a while to pass.
      log.error("the failure of print {} could not be saved", what.printId, e)
      delay(RETRY)
    }
  }

  private suspend fun make(what: ServerSlice) {
    val job = printJobs.get(what.jobId) ?: return
    val print = job.prints.firstOrNull { it.id == what.printId } ?: return
    val project = projects.get(job.projectId) ?: return
    if (print.engine !in engines.ids) throw SliceFailed("This server does not have ${print.engine.label}.")
    val pkg = packages.build(project, job, print)
    val engine = engines[pkg.engine]
    val key = pkg.sliceKey(engine)
    val made = sliced.earlier(key, what.since) ?: run(pkg, key, what.anyWeight)
    printJobs.slicedHere(what) {
      // Gone again if the last job that had it was deleted this very moment. Then it is made anew.
      if (sliced.find(made.fingerprint) == null) null else PrintSlice(made.seconds, made.grams.sum(), made.grams, made.fingerprint, SLICED_ON, adjustments = pkg.adjustments)
    }
  }

  // What slicing would come to (D119)

  /**
   * What [project]'s plates came to when they were last sliced here exactly as they would be now. Those
   * that never were, or cannot be as they are, are left out. Making a plate's job file is the slow part, and
   * the only way to know that its geometry and seams are the same, so it is made only for one that is the
   * same in all else. It is not kept.
   */
  fun estimates(project: Project, request: EstimateRequest): List<PlateEstimate> {
    val jobs = project.versions.last().jobs.associateBy { it.name }
    return request.plates.distinct().mapNotNull { (plate, printer, parts) ->
      val job = jobs[plate] ?: return@mapNotNull null
      try {
        val draft = packages.draft(project, job.id, ResolveRequest(request.colorway, request.choices, mapOf(plate to printer), request.engines), request.adjustments, parts) ?: return@mapNotNull null
        if (draft.about.printer.id != printer || draft.about.engine !in engines.ids) return@mapNotNull null
        val wanted = draft.about.whatCounts()
        if (sliced.madeLike(draft.about.weighing()).none { it.whatCounts().copy(file = "") == wanted }) return@mapNotNull null
        val pkg = draft.finish(files::hashOf)
        sliced.earlier(pkg.sliceKey(engines[pkg.engine]), since = 0)?.let { PlateEstimate(plate, printer, it.seconds, it.grams.sum(), it.madeAt) }
      } catch (_: InvalidException) {
        null
      }
    }
  }

  private suspend fun run(pkg: JobPackage, key: String, anyWeight: Boolean): KeptSlice {
    // A short name: the sockets of a display lie in it, and their paths cannot be long.
    val folder = File(scratch, UUID.randomUUID().toString().take(8)).absoluteFile
    val began = System.nanoTime()
    try {
      return runInterruptible(Dispatchers.IO) {
        val made = engines[pkg.engine].slice(pkg, this, folder)
        val weighing = pkg.weighing()
        if (!anyWeight) requireWeight(made, sliced.lastWeight(weighing), "accept the lower weight")
        sliced.take(made, key, weighing)
      }.also { log.info("sliced {} for {} with {} in {} s", pkg.jobName, pkg.printer.name, pkg.engine.label, (System.nanoTime() - began) / 1_000_000_000) }
    } finally {
      folder.deleteRecursively()
    }
  }

  private suspend fun sweepNowAndThen() {
    while (true) {
      try {
        sliced.sweep().let { if (it > 0) log.info("deleted {} sliced files that are no longer needed", it) }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        log.error("old sliced files could not be deleted", e)
      }
      delay(SWEEP_EVERY)
    }
  }

  companion object {
    private const val ENABLED = "slicing.enabled"
    private const val CONCURRENCY = "slicing.concurrency"
    private const val MOST_AT_ONCE = 4

    private const val ENABLED_AT_FIRST = true
    private val RETRY = 15.seconds
    private val SWEEP_EVERY = 6.hours

    /** Read as "sliced on the server". */
    const val SLICED_ON = "the server"
  }
}
