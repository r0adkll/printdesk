package app.printdesk.server

import app.printdesk.model.JobPrint
import app.printdesk.model.PrintStatus
import app.printdesk.model.StatusSource
import app.printdesk.model.printCodeIn
import app.printdesk.server.db.Machine as Row
import app.printdesk.server.db.PrintdeskDb
import app.printdesk.status.PrinterActivity
import app.printdesk.status.PrinterState
import java.sql.SQLException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory

/** What a machine says of the print whose code it names. */
class Sighting(
  val machineId: String,
  val machineName: String,
  val activity: PrinterActivity,
  val percent: Int?,
  /**
   * For a print that has ended: that the server was not listening when it did, and so cannot have
   * counted it already. A machine goes on naming what it printed last for as long as it has nothing
   * else, also when the same print has been sent again.
   */
  val endedUnseen: Boolean,
)

private val underWay = setOf(PrinterActivity.PREPARING, PrinterActivity.PRINTING, PrinterActivity.PAUSED)

/** The print as it is after being seen at a machine, or null when that changes nothing (D108). */
fun JobPrint.seen(at: Sighting, now: Long): JobPrint? = when (at.activity) {
  in underWay -> if (canBePrinting(at)) printingAt(at, now) else null
  PrinterActivity.FINISHED -> if (canHaveEnded(at)) {
    atMachine(at).copy(status = PrintStatus.DONE, progress = 100, message = null, finishedAtEpochMillis = now)
  } else {
    null
  }
  PrinterActivity.FAILED -> if (canHaveEnded(at)) {
    val percent = at.percent?.takeIf { it > 0 } ?: progress
    val message = "Stopped on the printer" + (percent?.let { " at $it%" } ?: "")
    atMachine(at).copy(status = PrintStatus.ATTENTION, progress = percent, message = message, finishedAtEpochMillis = now)
  } else {
    null
  }
  else -> null
}?.takeIf { it != this }

private fun JobPrint.canBePrinting(at: Sighting) = when (status) {
  PrintStatus.READY, PrintStatus.SENT -> true
  // Seen on two machines at once it stays with the first, or it would go back and forth.
  PrintStatus.PRINTING -> statusSource != StatusSource.MACHINE || machineId == at.machineId
  // Started again at the machine. Only once it is really printing: while it prepares, it can still
  // name the print before.
  PrintStatus.ATTENTION -> statusSource == StatusSource.MACHINE && at.activity == PrinterActivity.PRINTING
  else -> false
}

private fun JobPrint.canHaveEnded(at: Sighting) = when (status) {
  PrintStatus.SENT -> at.endedUnseen
  PrintStatus.PRINTING -> if (statusSource == StatusSource.MACHINE) machineId == at.machineId else at.endedUnseen
  else -> false
}

private fun JobPrint.printingAt(at: Sighting, now: Long): JobPrint {
  val isNew = status != PrintStatus.PRINTING
  return atMachine(at).copy(
    status = PrintStatus.PRINTING,
    // While it prepares, the percentage can be that of the print before.
    progress = if (at.activity == PrinterActivity.PREPARING) 0 else at.percent ?: progress,
    message = if (at.activity == PrinterActivity.PAUSED) "Paused on the printer" else null,
    startedAtEpochMillis = if (isNew) now else startedAtEpochMillis ?: now,
    finishedAtEpochMillis = null,
  )
}

private fun JobPrint.atMachine(at: Sighting) = copy(machineId = at.machineId, machineName = at.machineName, statusSource = StatusSource.MACHINE)

/** The machine it was printing on has been at something else for a while, and nobody saw how it ended. */
fun JobPrint.lostSight(now: Long): JobPrint? {
  if (status != PrintStatus.PRINTING || statusSource != StatusSource.MACHINE) return null
  val last = progress?.let { ", last seen at $it%" } ?: ""
  return copy(status = PrintStatus.ATTENTION, message = "No longer printing$last. How it ended was not seen.", finishedAtEpochMillis = now)
}

/**
 * Finds the print a machine is at by the code in the name the machine gives, and keeps the print's
 * status up with it (D105, D108). The code is trusted over the machine the print was meant for.
 */
class PrintFollower(private val jobs: PrintJobs, private val db: PrintdeskDb, private val clock: () -> Long) {
  private val log = LoggerFactory.getLogger(PrintFollower::class.java)
  private val machines = ConcurrentHashMap<String, Memory>()

  /** The end of a print: its code, and the machine's own id for that run of it, where there is one. */
  private data class End(val code: String, val taskId: String?) {
    /** A print that was sent again has the same code, and only its task tells that it is another run. */
    fun isOf(code: String, taskId: String?) = this.code == code && (this.taskId == null || taskId == null || this.taskId == taskId)
  }

  /** What is remembered of one machine. Used by one report at a time. */
  private class Memory(
    /** The print whose end has been counted, for as long as the machine names it and prints nothing. Also in the database, for after a restart. */
    var ended: End?,
  ) {
    /** Until its first report since the server started. */
    var isNew = true
    var logged: String? = null
    val missingSince = mutableMapOf<String, Long>()
    val savedProgressAt = mutableMapOf<String, Long>()
  }

  suspend fun reported(machine: Row, heard: Heard.State) {
    val state = heard.state
    val activity = state.activity ?: return
    val memory = machines[machine.id] ?: retrying { Memory(db.machineQueries.endAt(machine.id, ::End).executeAsOneOrNull()) }.also { machines[machine.id] = it }
    val code = state.printCode()
    logNewTask(machine, state, code, memory)
    memory.isNew = false

    val isEnded = activity == PrinterActivity.FINISHED || activity == PrinterActivity.FAILED
    if (code != null) {
      val sighting = Sighting(machine.id, machine.name, activity, state.progressPercent, endedUnseen = isEnded && heard.isFirst && memory.ended?.isOf(code, heard.control.taskId) != true)
      retrying { see(code, sighting, memory) }
    }
    // Only once that was saved, or the end would be taken for one already counted.
    val ended = if (isEnded) code?.let { End(it, heard.control.taskId) } else if (activity in underWay) null else memory.ended
    if (ended != memory.ended) {
      retrying { if (ended == null) db.machineQueries.forgetEnd(machine.id) else db.machineQueries.saveEnd(machine.id, ended.code, ended.taskId) }
      memory.ended = ended
    }
    if (activity != PrinterActivity.OTHER) retrying { lookForMissing(machine.id, code.takeIf { activity != PrinterActivity.IDLE }, memory) }
  }

  private fun see(code: String, sighting: Sighting, memory: Memory) {
    val (jobId, print) = jobs.findPrint(code) ?: return
    val now = clock()
    fun step(print: JobPrint): JobPrint? {
      val after = print.seen(sighting, now) ?: return null
      val isOnlyProgress = after.copy(progress = print.progress) == print
      val savedAt = memory.savedProgressAt[code]
      return after.takeUnless { isOnlyProgress && savedAt != null && now - savedAt in 0 until PROGRESS_EVERY_MILLIS }
    }
    // Looked at first, as there is mostly nothing to change and then no need to lock anything.
    if (step(print) == null) return
    jobs.changeFromMachine(jobId, print.id, ::step)
    if (sighting.activity in underWay) memory.savedProgressAt[code] = now else memory.savedProgressAt.remove(code)
  }

  /**
   * Prints that should be at this machine while it names another, or is idle. Given a while, since
   * the name and the activity can arrive one after the other.
   */
  private fun lookForMissing(machineId: String, code: String?, memory: Memory) {
    val now = clock()
    val missing = jobs.printsSeenPrintingOn(machineId).filter { (_, print) -> print.code != code }
    memory.missingSince.keys.retainAll(missing.map { it.second.code }.toSet())
    for ((jobId, print) in missing) {
      if (now - memory.missingSince.getOrPut(print.code) { now } < MISSING_FOR_MILLIS) continue
      jobs.changeFromMachine(jobId, print.id) { it.lostSight(now) }
    }
  }

  /** Once for each print begun, and once more after a restart, so that what really arrives in these fields can be seen. */
  private fun logNewTask(machine: Row, state: PrinterState, code: String?, memory: Memory) {
    if (state.activity !in underWay) {
      memory.logged = null
      return
    }
    val task = "${state.jobName}\n${state.fileName}"
    if (task == memory.logged) return
    memory.logged = task
    // The access code is not at hand here, and is not opened for this: a print's name has no cause to hold it.
    val redactor = ReportRedactor(PrinterTarget(machine.host, machine.serial, ReportRedactor.PLACEHOLDER_CODE))
    fun shown(text: String?) = text?.let { redactor.clean(it).filterNot(Char::isISOControl).take(MAX_SHOWN) }?.let { "'$it'" } ?: "none"
    log.info("machine '{}' {}: name {}, file {}, print code {}", machine.name, news(machine, code, memory), shown(state.jobName), shown(state.fileName), code ?: "none")
  }

  /** What a print being there means. After a start, only for Printdesk's own can it be known whether it was there before. */
  private fun news(machine: Row, code: String?, memory: Memory): String {
    if (!memory.isNew) return "has a new print"
    val print = code?.let(jobs::findPrint)?.second
    return when {
      print?.status == PrintStatus.PRINTING && print.statusSource == StatusSource.MACHINE && print.machineId == machine.id -> "is still at the print it was at before the restart"
      print?.status == PrintStatus.READY || print?.status == PrintStatus.SENT -> "has a new print"
      else -> "was already printing when first heard from"
    }
  }

  /** The database turns a writer away when another is in the middle of something. The end of a print is not said twice. */
  private suspend fun <T> retrying(block: () -> T): T {
    repeat(RETRIES) {
      try {
        return block()
      } catch (_: SQLException) {
        delay(RETRY_AFTER)
      }
    }
    return block()
  }

  private companion object {
    const val PROGRESS_EVERY_MILLIS = 10_000L
    const val MISSING_FOR_MILLIS = 60_000L
    const val MAX_SHOWN = 200
    const val RETRIES = 5
    val RETRY_AFTER = 200.milliseconds
  }
}

/** The name given to the print comes first. The file can be one inside what was sent, with a name of its own. */
fun PrinterState.printCode(): String? = jobName?.let(::printCodeIn) ?: fileName?.let(::printCodeIn)
