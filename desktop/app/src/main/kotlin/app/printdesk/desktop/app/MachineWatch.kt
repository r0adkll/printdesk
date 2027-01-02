package app.printdesk.desktop.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.printdesk.desktop.app.screens.Mark
import app.printdesk.desktop.app.screens.fewWords
import app.printdesk.model.Printer
import app.printdesk.status.Machine
import app.printdesk.status.MachineStatus
import app.printdesk.status.Machines
import app.printdesk.status.PrinterActivity
import app.printdesk.status.PrinterState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** The machines of one printer as last read, and whether they are being read now. [problem] is why they could not be. */
data class PrinterReading(val reading: Boolean, val statuses: List<MachineStatus>? = null, val problem: String? = null, val at: Long = 0)

/**
 * The printers and machines there are, and what each machine last said, for every screen that shows
 * or offers one. It only informs: nothing waits for it, and a server without machines leaves it empty.
 *
 * The server tells of every change as it happens (D110), and then nothing has to be read but what it
 * has not told of. While it cannot be heard, machines are read when a screen that shows them opens,
 * not more than once a minute unless asked for (D98).
 */
class MachineWatch(private val services: Services) {
  /** Null while that is not known, or when the server has no such thing. */
  var machines: Machines? by mutableStateOf(null)
    private set
  var printers: List<Printer> by mutableStateOf(emptyList())
    private set
  /** By printer id. A printer not here has not been read. */
  val readings = mutableStateMapOf<String, PrinterReading>()
  private val reads = HashMap<String, Job>()
  /** What the server last told of each machine, by its id. */
  private val told = mutableStateMapOf<String, MachineStatus>()

  /** True once it was asked which machines there are. */
  var isListed = false
    private set

  /** Takes what the server says a machine says now. */
  fun hear(status: MachineStatus) {
    told[status.machineId] = status
  }

  /** What the server has told of a machine, when it is no older than [read]. */
  fun newer(machineId: String, read: MachineStatus?): MachineStatus? = told[machineId]?.takeIf { read == null || it.readAtEpochMillis >= read.readAtEpochMillis }

  /** True while the server tells of every change and something has been heard, so that what is shown is how it is. */
  val isLive: Boolean get() = services.live.isUp && told.isNotEmpty()

  fun forget() {
    told.clear()
    isListed = false
    reads.values.forEach { it.cancel() }
    reads.clear()
    readings.clear()
    machines = null
    printers = emptyList()
  }

  /** Asks which printers and machines there are. It contacts no machine. */
  suspend fun list() {
    val session = services.session ?: return
    isListed = true
    val known = quietly { session.presets.printers() }
    val found = quietly { session.machines.machines() }
    if (services.session !== session) return
    if (known != null) printers = known
    machines = found
    if (found != null) told.keys.retainAll(found.machines.map { it.id }.toSet())
    if (found == null || found.statusUnavailable != null) {
      reads.values.forEach { it.cancel() }
      reads.clear()
      readings.clear()
    }
  }

  private suspend fun <T> quietly(ask: () -> T): T? = try {
    withContext(services.io) { ask() }
  } catch (e: CancellationException) {
    throw e
  } catch (_: Exception) {
    null
  }

  /** Has the machines of these printers read: those not told of nor read in the last minute, or with [again] all of them. */
  fun read(printerIds: Collection<String>, again: Boolean = false) {
    val session = services.session ?: return
    val all = machines ?: return
    if (all.statusUnavailable != null) return
    for (id in printerIds.toSet()) {
      val its = all.machines.filter { it.printerId == id }
      if (its.isEmpty() || (!again && services.live.isUp && its.all { it.id in told })) continue
      val last = readings[id]
      if (!again && last != null && (last.reading || services.now() - last.at < FRESH_MS)) continue
      reads[id]?.cancel()
      readings[id] = PrinterReading(true, last?.statuses, at = last?.at ?: 0)
      reads[id] = services.scope.launch {
        val result = try {
          PrinterReading(false, runInterruptible(services.io) { session.api.machineStatuses(id) }.orEmpty(), at = services.now())
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          PrinterReading(false, problem = e.message ?: "the server did not answer", at = services.now())
        }
        if (services.session === session) readings[id] = result
      }
    }
  }

  fun printer(id: String): Printer? = printers.firstOrNull { it.id == id }

  /** Takes printers the server named elsewhere, in case the list of them could not be read. */
  fun met(others: Collection<Printer>) {
    val new = others.distinctBy { it.id }.filter { printer(it.id) == null }
    if (new.isNotEmpty()) printers = printers + new
  }

  /** Whether the server may send prints straight to a machine (D116). */
  fun takesFromServer(machineId: String?): Boolean = machines?.machines?.firstOrNull { it.id == machineId }?.lanSend == true

  /** The machine, when its camera may be looked through (D121). */
  fun withCamera(machineId: String?): Machine? = machines?.machines?.firstOrNull { it.id == machineId && it.camera }

  /** Null when it is not known which machines there are. */
  fun of(printerId: String): List<Machine>? = machines?.machines?.filter { it.printerId == printerId }

  /** The newest there is of a machine, told or read. */
  fun status(machineId: String): MachineStatus? {
    val read = readings.values.firstNotNullOfOrNull { reading -> reading.statuses?.firstOrNull { it.machineId == machineId } }
    return newer(machineId, read) ?: read
  }

  fun state(machineId: String): PrinterState? = status(machineId)?.state

  /** What a machine last said: its mark and a few words. Null until it has said anything. */
  internal fun said(machine: Machine): Pair<Mark, String>? {
    val status = status(machine.id)
    val state = status?.state
    return when {
      state != null -> when (state.activity) {
        PrinterActivity.IDLE, PrinterActivity.FINISHED, PrinterActivity.FAILED -> Mark.Idle
        PrinterActivity.PREPARING, PrinterActivity.PRINTING -> Mark.Busy(state.progressPercent)
        PrinterActivity.PAUSED -> Mark.Busy(state.progressPercent, paused = true)
        PrinterActivity.OTHER, null -> Mark.Unclear
      } to state.fewWords()
      status != null || readings[machine.printerId]?.problem != null -> Mark.Unread to "could not be read"
      else -> null
    }
  }

  val reading: Boolean get() = readings.values.any { it.reading }

  /** When the machines were read, by the oldest of them, so that nothing shown is older than it says. */
  val readAt: Long? get() = (readings.values.flatMap { it.statuses.orEmpty() }.map { it.machineId } + told.keys).distinct().mapNotNull(::status).minOfOrNull { it.readAtEpochMillis }

  private companion object {
    const val FRESH_MS = 60_000L
  }
}
