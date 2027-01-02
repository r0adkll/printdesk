package app.printdesk.server

import app.printdesk.engine.SLICED_SUFFIX
import app.printdesk.engine.printFileName
import app.printdesk.model.JobPrint
import app.printdesk.model.LanSendProgress
import app.printdesk.model.LanSendStage
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintStatus
import app.printdesk.model.StatusSource
import app.printdesk.model.plateForFile
import app.printdesk.server.db.Machine as Row
import app.printdesk.server.db.PrintdeskDb
import app.printdesk.status.LanReadiness
import app.printdesk.status.LanSendPlan
import app.printdesk.status.LanSending
import app.printdesk.status.PrinterActivity
import app.printdesk.status.PrinterError
import app.printdesk.status.SendOverLan
import app.printdesk.status.TrayChoice
import app.printdesk.status.TrayPlace
import app.printdesk.status.chooseTrays
import app.printdesk.status.loadedUnits
import app.printdesk.status.place
import app.printdesk.status.planFilaments
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory

/** How long sending waits for things. Tests make it hurry. */
class LanTiming(
  /** For a machine to show that it began the print, or refused it. */
  val confirmWithin: Duration = 90.seconds,
  /** How long after an unanswered start no other is sent to the machine, as it may yet begin that one. */
  val guardFor: Duration = 3.minutes,
  /** Between two messages about an upload's progress. */
  val tellEvery: Duration = 2.seconds,
)

/**
 * Sends prints straight to machines over the local network (D116), where a person switched that on:
 * checks that the machine can print it now, chooses the trays, uploads the file, has it printed, and
 * waits to see it begin. Until then the print stays ready, and whatever goes wrong is said there.
 * From then on it is followed like any other.
 */
class LanSends(
  private val scope: CoroutineScope,
  private val db: PrintdeskDb,
  private val jobs: PrintJobs,
  private val slicedFiles: SlicedFiles,
  private val watch: MachineWatch,
  private val secrets: Secrets,
  private val files: PrinterFiles,
  private val clock: () -> Long,
  private val timing: LanTiming,
  /** Told when how far a print is has changed, and nothing that is stored. */
  private val moved: (jobId: String, projectId: String) -> Unit,
) {
  private val log = LoggerFactory.getLogger(LanSends::class.java)
  private val starts get() = db.lanStartQueries

  /** By machine, as each can be sent one print at a time. */
  private val underWay = ConcurrentHashMap<String, Sending>()

  private class Sending(val jobId: String, val projectId: String, val printId: String, val code: String) {
    @Volatile var progress = LanSendProgress(LanSendStage.UPLOADING, 0)
    /** From just before the machine is told: then it can no longer be called off. */
    @Volatile var isStarted = false
    lateinit var work: Job
  }

  fun progressOf(printId: String): LanSendProgress? = underWay.values.firstOrNull { it.printId == printId }?.progress

  // ---- The switch ----

  /** Null when there is no such machine. */
  fun sending(machineId: String): LanSending? = machine(machineId)?.let(::sendingOf)

  fun switch(machineId: String, on: Boolean): LanSending? {
    machine(machineId) ?: return null
    jobs.saving { db.machineQueries.setLanSend(if (on) 1 else 0, machineId) }
    return sending(machineId)
  }

  private fun sendingOf(row: Row): LanSending {
    val link = watch.link(row.id)
    val (readiness, explanation) = when {
      link == null -> LanReadiness.UNKNOWN to "The machine is not connected right now."
      else -> when (link.last.control.acceptsCommands) {
        true -> LanReadiness.ACCEPTS to "The machine says that it takes prints from other software: Developer Mode is on."
        false -> LanReadiness.REFUSES to NOT_IN_DEVELOPER_MODE
        null -> LanReadiness.UNKNOWN to "This machine does not say whether Developer Mode is on. Sending a print will tell."
      }
    }
    return LanSending(row.id, row.lan_send != 0L, readiness, explanation, offSinceMachineChanged = row.lan_send == 0L && row.lan_send_ended != 0L)
  }

  private fun machine(id: String) = db.machineQueries.machineById(id).executeAsOneOrNull()

  // ---- Before sending ----

  /** What [plan] found, with what sending needs of it. */
  private class Checked(val plan: LanSendPlan, val row: Row?, val file: File?, val content: SendableFile?, val trays: List<TrayPlace?>, val link: MachineWatch.MachineLink?)

  /** What sending would do. Changes nothing, and asks the machine nothing. Null when there is no such print. */
  fun plan(jobId: String, printId: String, request: SendOverLan): LanSendPlan? {
    val (job, print) = find(jobId, printId) ?: return null
    return check(job, print, request).plan
  }

  private fun find(jobId: String, printId: String): Pair<PrintJob, JobPrint>? =
    jobs.get(jobId)?.let { job -> job.prints.firstOrNull { it.id == printId }?.let { job to it } }

  private fun check(job: PrintJob, print: JobPrint, request: SendOverLan, mine: Sending? = null): Checked {
    val problems = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    if (print.status != PrintStatus.READY) problems += "Print ${print.code} is not ready to be sent: its status is ${print.status.name.lowercase()}."

    val row = print.machineId?.let(::machine)
    if (row == null) problems += "Print ${print.code} has no machine. Choose one first."
    if (row != null) {
      if (row.printer_id != print.printerId) problems += "${row.name} is no longer of the printer that print ${print.code} is sliced for."
      if (row.lan_send == 0L) problems += "Sending over the local network is switched off for ${row.name}."
      underWay[row.id]?.takeIf { it !== mine }?.let { problems += "Print ${it.code} is being sent to ${row.name} right now." }
      starts.lastOnMachine(row.id).executeAsOneOrNull()?.takeIf { clock() - it.at in 0 until timing.guardFor.inWholeMilliseconds }?.let {
        problems += "${row.name} was told to start a print a moment ago and has not answered. Look at the machine, and try again in a few minutes."
      }
    }

    val file = print.slice?.let { slicedFiles.find(it.fingerprint) }
    val content = file?.let(SendableFile::read)
    if (file == null) {
      problems += "The server does not have the sliced file of print ${print.code}. Slice it again on the server."
    } else if (content == null) {
      problems += "The sliced file cannot be sent this way: it does not hold exactly one sliced plate, or does not say what it is for."
    } else {
      // The slice has a weight for each filament the plate is to be printed with, also for one that went unused (D123).
      val wanted = print.slice?.filamentGrams?.size ?: 0
      if (content.used.size < wanted) {
        problems += "This slice uses ${content.used.size} ${if (content.used.size == 1) "filament" else "filaments"}, but the plate has parts in $wanted, so some would come out in the wrong color. Slice it again before sending it."
      }
    }

    val link = row?.let { watch.link(it.id) }
    if (row != null) checkMachine(row, print, content, link, problems, warnings)
    val choices = if (content != null && link != null) chooseTrays(content.used, link.last.state, byHand(request, content, problems)) else emptyList()
    for (choice in choices) {
      when (choice) {
        is TrayChoice.Chosen -> choice.warning?.let { warnings += it }
        is TrayChoice.Refused -> problems += choice.reason
      }
    }
    val places = choices.map { (it as? TrayChoice.Chosen)?.tray?.place }
    val trays = content?.let { MutableList<TrayPlace?>(it.filamentCount) { null } }.orEmpty().toMutableList()
    content?.used?.zip(places)?.forEach { (filament, place) -> trays[filament.number - 1] = place }
    val state = link?.last?.state
    val nameOf = colorNames(job)
    val plan = LanSendPlan(
      problems.isEmpty(), problems, warnings, remoteName(job, print), file?.length(),
      planFilaments(content?.used.orEmpty(), choices, state, nameOf), state?.let { loadedUnits(it, nameOf) }.orEmpty(),
    )
    return Checked(plan, row, file, content, trays, link)
  }

  /** What a color is called: in the job, or failing that in the color list when it has one name there. */
  private fun colorNames(job: PrintJob): (String) -> String? {
    val listed by lazy { db.optionsQueries.colors().executeAsList().groupBy({ it.hex.uppercase() }, { it.name }) }
    return { hex -> job.slots.firstOrNull { it.hex.equals(hex, ignoreCase = true) }?.colorName ?: listed[hex.uppercase()]?.distinct()?.singleOrNull() }
  }

  private fun byHand(request: SendOverLan, content: SendableFile, problems: MutableList<String>): Map<Int, TrayPlace> {
    val used = content.used.map { it.number }.toSet()
    for (number in request.trays.map { it.filament }.distinct()) {
      if (number !in used) problems += "A tray was chosen for filament $number, which the print does not use."
      if (request.trays.count { it.filament == number } > 1) problems += "More than one tray was chosen for filament $number."
    }
    return request.trays.associate { it.filament to TrayPlace(it.unit, it.position) }
  }

  private fun checkMachine(row: Row, print: JobPrint, content: SendableFile?, link: MachineWatch.MachineLink?, problems: MutableList<String>, warnings: MutableList<String>) {
    if (content != null) {
      val supported = MODELS[content.printerModel.lowercase()]
      val model = db.settingsQueries.printerById(row.printer_id).executeAsOneOrNull()?.model.orEmpty().trim()
      when {
        supported == null -> problems += "Sending over the local network is known to work like this only for the P1S and the P2S, and the file is sliced for '${content.printerModel}'."
        // The serial begins with the kind of machine, so it is surer than what someone entered.
        !content.printerModel.equals(model, ignoreCase = true) || !row.serial.startsWith(supported.serialPrefix) ->
          problems += "The file is sliced for '${content.printerModel}', and ${row.name} is another kind of machine."
      }
    }
    if (link == null) {
      problems += "${row.name} is not connected right now."
      return
    }
    val state = link.last.state
    when (state.activity) {
      PrinterActivity.IDLE, PrinterActivity.FINISHED, PrinterActivity.FAILED -> Unit
      PrinterActivity.PREPARING, PrinterActivity.PRINTING, PrinterActivity.PAUSED -> problems += "${row.name} is busy with another print."
      else -> problems += "${row.name} does not say that it is idle."
    }
    when (link.last.control.acceptsCommands) {
      false -> problems += NOT_IN_DEVELOPER_MODE
      null -> warnings += "${row.name} does not say whether Developer Mode is on. Without it, the machine will not take the print."
      true -> Unit
    }
    if (link.last.control.hasStorage == false) {
      when (content?.let { MODELS[it.printerModel.lowercase()] }?.storage) {
        Storage.SD_CARD -> problems += "There is no SD card in ${row.name}."
        // No more than a warning, as it is not known to say this rightly (D122). The file is refused if it does.
        Storage.USB_DRIVE -> warnings += "${row.name} says that no USB drive is plugged in. It needs one to receive files over the network."
        null -> Unit
      }
    }
    val nozzles = state.nozzles.mapNotNull { it.diameterMm }
    val nozzle = content?.nozzle
    if (nozzle != null && nozzles.isNotEmpty() && nozzles.none { abs(it - nozzle) < 0.01 }) {
      problems += "The file is sliced for a $nozzle mm nozzle, and ${row.name} says it has ${nozzles.joinToString(" and ")} mm."
    }
    if (nozzle != null && nozzles.isEmpty()) warnings += "${row.name} does not say which nozzle it has. The file is sliced for $nozzle mm."
    if (state.printCode() == print.code && state.activity != PrinterActivity.IDLE) warnings += "${row.name} has printed this print before. Is the plate clear?"
  }

  /** No spaces, as it also goes into an address. */
  private fun remoteName(job: PrintJob, print: JobPrint) = nameOf(job, print).replace(' ', '_') + SLICED_SUFFIX

  private fun nameOf(job: PrintJob, print: JobPrint) = printFileName(job.projectName, print.plateForFile(), print.code).removeSuffix(SLICED_SUFFIX)

  // ---- Sending ----

  /**
   * Begins to send a print, and answers its job at once. Refused with a [PrintNotReadyException] when
   * something speaks against it. Asked again meanwhile, it only answers the job. Null when there is no such print.
   */
  fun send(jobId: String, printId: String, request: SendOverLan): PrintJob? {
    if (progressOf(printId) != null) return jobs.get(jobId)
    val (job, print) = find(jobId, printId) ?: return null
    val checked = check(job, print, request)
    if (!checked.plan.canSend) {
      // Someone else asked for the same in the meantime, and that is then what speaks against it.
      if (progressOf(printId) != null) return jobs.get(jobId)
      throw PrintNotReadyException(checked.plan.problems.joinToString(" "))
    }
    val machineId = checked.row!!.id
    val sending = Sending(jobId, job.projectId, printId, print.code)
    sending.work = scope.launch(start = CoroutineStart.LAZY) { work(sending, machineId, request) }
    underWay.putIfAbsent(machineId, sending)?.let { other ->
      sending.work.cancel()
      if (other.printId == printId) return jobs.get(jobId)
      throw PrintNotReadyException("Print ${other.code} is being sent to ${checked.row.name} right now.")
    }
    sending.work.invokeOnCompletion {
      underWay.remove(machineId, sending)
      moved(jobId, job.projectId)
    }
    sending.work.start()
    moved(jobId, job.projectId)
    return jobs.get(jobId)
  }

  /** Said to a person, on the print. */
  private class NotSent(message: String, val logged: String = "something spoke against it") : Exception(message)

  private suspend fun work(sending: Sending, machineId: String, request: SendOverLan) {
    val failure = try {
      sendNow(sending, machineId, request)
      null
    } catch (e: CancellationException) {
      throw e
    } catch (e: NotSent) {
      // The message can hold what the printer said, or an address.
      log.warn("print {} was not sent to machine '{}': {}", sending.code, machine(machineId)?.name, e.logged)
      e.message
    } catch (e: Exception) {
      // The type alone, as a message can hold anything.
      log.error("sending print {} to machine '{}' went wrong: {}", sending.code, machine(machineId)?.name, e.javaClass.name)
      "It could not be sent, for a reason the server did not expect."
    }
    // Before telling, so that nobody reads the reason beside a send that still seems to go on.
    underWay.remove(machineId, sending)
    if (failure != null) jobs.changeFromMachine(sending.jobId, sending.printId) { it.notSent(failure) }
  }

  private suspend fun sendNow(sending: Sending, machineId: String, request: SendOverLan) {
    jobs.changeFromMachine(sending.jobId, sending.printId) { it.notSent(null) }
    val before = checkedAgain(sending, request)
    val file = before.file!!
    val target = target(before.row!!)
    val name = before.plan.fileName
    log.info("sending print {} to machine '{}'", sending.code, before.row.name)

    var isThere = false
    try {
      val md5 = try {
        files.upload(target, name, file, progress(sending, file.length()))
      } catch (e: PrinterFilesException) {
        e.log(sending.code, before.row.name, before.link?.last?.control?.hasStorage)
        val why = if (e.cannotWrite) MODELS.getValue(before.content!!.printerModel.lowercase()).storage.refused(before.row.name, PrinterFilesException.answered(e.code, e.reply)) else e.message
        throw NotSent(why + if (e.leftBehind) " Part of the file may be left on the machine." else "", e.kind.logged())
      }
      isThere = true
      log.info("the file of print {} is on machine '{}'", sending.code, before.row.name)
      // A lot can have happened during the upload.
      val now = checkedAgain(sending, request)
      val expected = find(sending.jobId, sending.printId)?.second?.slice?.file?.md5
      if (now.row!!.id != machineId || now.file != file || (expected != null && expected != md5)) throw NotSent("The print was changed while it was being sent.")
      val (job, print) = find(sending.jobId, sending.printId) ?: throw NotSent("The print is gone.")
      val command = StartCommand(
        fileName = name, name = nameOf(job, print), gcode = now.content!!.gcode, md5 = md5, taskId = Random.nextInt(1, Int.MAX_VALUE).toString(), trays = now.trays,
        levelBed = request.levelBed, timelapse = request.timelapse, calibratesVibration = MODELS.getValue(now.content.printerModel.lowercase()).calibratesVibration,
      )
      commit(sending, machineId, print)
      command.log(sending.code, now.row.name)
      sending.progress = LanSendProgress(LanSendStage.STARTING, 100)
      moved(sending.jobId, sending.projectId)

      when (val outcome = start(now.link!!, command, sending.code)) {
        Outcome.Began -> {
          isThere = false // and is the machine's from now on
          jobs.changeFromMachine(sending.jobId, sending.printId) { it.sentOverLan(clock()) }
          starts.delete(sending.printId)
          log.info("machine '{}' began print {}", now.row.name, sending.code)
        }
        is Outcome.Refused -> {
          starts.delete(sending.printId)
          throw NotSent(outcome.why, "the machine did not take it")
        }
        Outcome.Unanswered -> {
          isThere = false // as it may yet be printed
          throw NotSent(
            "${now.row.name} has the file, but did not show within ${timing.confirmWithin.inWholeSeconds} seconds that it began to print. Look at the machine before sending again: it may still start. " +
              "If it does nothing at all, Developer Mode is probably off.",
            "the machine has the file but did not show that it began",
          )
        }
      }
    } finally {
      if (isThere) withContext(NonCancellable) { files.delete(target, name) }
    }
  }

  private fun checkedAgain(sending: Sending, request: SendOverLan): Checked {
    val (job, print) = find(sending.jobId, sending.printId) ?: throw NotSent("The print is gone.")
    return check(job, print, request, mine = sending).also { if (!it.plan.canSend) throw NotSent(it.plan.problems.joinToString(" ")) }
  }

  private fun target(row: Row): PrinterTarget {
    val code = secrets.open(row.sealed_code, row.id) ?: throw NotSent(CODE_NEEDED)
    return PrinterTarget(row.host, row.serial, code, FtpsPrinterFiles.PORT, pinnedSha256 = row.fingerprint)
  }

  private fun progress(sending: Sending, size: Long): (Long) -> Unit {
    var toldAt = clock()
    return { sent ->
      val percent = if (size == 0L) 100 else (sent * 100 / size).toInt()
      if (percent != sending.progress.percent) {
        sending.progress = LanSendProgress(LanSendStage.UPLOADING, percent)
        val now = clock()
        if (now - toldAt >= timing.tellEvery.inWholeMilliseconds) {
          toldAt = now
          moved(sending.jobId, sending.projectId)
        }
      }
    }
  }

  /** The point of no return. Looked at and written in one step with everything else that changes prints, so the two cannot cross. */
  private fun commit(sending: Sending, machineId: String, print: JobPrint) = jobs.saving {
    val now = find(sending.jobId, sending.printId)?.second
    if (now == null || now.status != PrintStatus.READY || now.machineId != machineId || now.slice?.fingerprint != print.slice?.fingerprint) {
      throw NotSent("The print was changed while it was being sent.")
    }
    if (machine(machineId)?.lan_send != 1L) throw NotSent("Sending over the local network was switched off meanwhile.")
    starts.insert(sending.printId, machineId, clock())
    sending.isStarted = true
  }

  private sealed interface Outcome {
    data object Began : Outcome
    class Refused(val why: String) : Outcome
    data object Unanswered : Outcome
  }

  /** Tells the machine, once, and waits for what it does. */
  private suspend fun start(link: MachineWatch.MachineLink, command: StartCommand, code: String): Outcome {
    val errorBefore = link.last.state.error
    var last: Heard.State = link.last
    val outcome = withTimeoutOrNull(timing.confirmWithin) {
      link.heard
        // Whether it got away is not looked at: if it did not, no answer comes, and it is never sent twice.
        .onSubscription { link.starter.start(command) }
        .mapNotNull { heard ->
          when (heard) {
            is Heard.Answered -> refusal(heard, command)
            is Heard.State -> {
              last = heard
              outcomeOf(heard, command, code, errorBefore)
            }
            else -> null
          }
        }
        .first()
    }
    // Something else is what it prints, so it will not begin this any more.
    return outcome ?: if (last.state.activity in BUSY) Outcome.Refused("The machine began another print instead.") else Outcome.Unanswered
  }

  private fun refusal(heard: Heard.Answered, command: StartCommand): Outcome? {
    val answer = heard.answer
    if (answer.command != StartCommand.COMMAND || answer.isAccepted || (answer.sequenceId != null && answer.sequenceId != command.sequenceId)) return null
    val reason = answer.reason?.filterNot(Char::isISOControl)?.take(MAX_REASON)
    return Outcome.Refused(if (reason?.contains("verif", ignoreCase = true) == true) NOT_IN_DEVELOPER_MODE else "The machine refused the print" + (reason?.let { ": \"$it\"." } ?: "."))
  }

  private fun outcomeOf(heard: Heard.State, command: StartCommand, code: String, errorBefore: PrinterError?): Outcome? {
    val control = heard.control
    val error = heard.state.error?.takeIf { it != errorBefore }
    val activity = heard.state.activity
    val isOurs = control.taskId == command.taskId
    return when {
      activity in BUSY -> if (isOurs || heard.state.printCode() == code) Outcome.Began else null
      control.acceptsCommands == false -> Outcome.Refused(NOT_IN_DEVELOPER_MODE)
      // Only errors that are known to end a start. Another can come and go while it gets ready.
      error?.code in START_ERRORS -> Outcome.Refused("The machine did not start the print. ${error?.message ?: START_ERRORS[error?.code]} (${error?.code})")
      activity == PrinterActivity.FAILED && isOurs -> Outcome.Refused("The machine gave up the print before it began" + (error?.let { " (${it.code})." } ?: "."))
      else -> null
    }
  }

  // ---- What happens around it ----

  /** Calls off sending a print that is no longer there to be sent, and recognizes one that began after all. */
  fun jobChanged(before: PrintJob?, after: PrintJob?) {
    val jobId = (after ?: before ?: return).id
    val prints = after?.prints.orEmpty().associateBy { it.id }
    for (sending in underWay.values) {
      if (sending.jobId == jobId && !sending.isStarted && prints[sending.printId]?.status != PrintStatus.READY) sending.work.cancel()
    }
    for (was in before?.prints.orEmpty()) {
      val now = prints[was.id] ?: continue
      val hasBegun = was.status == PrintStatus.READY && now.status == PrintStatus.PRINTING && now.statusSource == StatusSource.MACHINE
      if (!hasBegun || progressOf(now.id) != null || starts.byPrint(now.id).executeAsOneOrNull() == null) continue
      // Not from in here, which is where the change is being told of.
      scope.launch {
        jobs.changeFromMachine(jobId, now.id) { it.sentOverLan(clock()) }
        starts.delete(now.id)
      }
    }
  }

  /** Says what is not known of prints that were being started when the server stopped. To be called before anything is sent. */
  fun afterRestart() {
    for (start in starts.all().executeAsList()) {
      val jobId = db.printJobQueries.jobOfPrint(start.print_id).executeAsOneOrNull()
      val print = jobId?.let { find(it, start.print_id) }?.second
      if (print?.status != PrintStatus.READY) {
        starts.delete(start.print_id)
      } else if (print.message == null) {
        jobs.changeFromMachine(jobId, print.id) { it.notSent("The server stopped just as it told ${print.machineName ?: "the machine"} to start this. Look at the machine before sending it again.") }
      }
    }
  }

  private class Model(val serialPrefix: String, val storage: Storage, val calibratesVibration: Boolean)

  /** Where a model keeps what its file service is given. Nothing else in it can be written to that way. */
  private enum class Storage {
    SD_CARD {
      override fun refused(machine: String, answer: String?) =
        "$machine could not write the file ($answer). Check that its SD card is in, is formatted as FAT32 or exFAT, and is not full or write-protected."
    },
    USB_DRIVE {
      override fun refused(machine: String, answer: String?) =
        "$machine could not write the file ($answer). It needs a USB drive plugged in to receive files over the network, as its built-in storage cannot be reached this way. " +
          "If there is one, check that it is formatted as FAT32 or exFAT, and is not full or write-protected."
    };

    abstract fun refused(machine: String, answer: String?): String
  }

  private companion object {
    const val NOT_IN_DEVELOPER_MODE =
      "The machine only takes prints from Bambu Lab's own software. Printdesk can send to it when it is in LAN-only mode with Developer Mode switched on."
    const val MAX_REASON = 200
    val BUSY = setOf(PrinterActivity.PREPARING, PrinterActivity.PRINTING, PrinterActivity.PAUSED)

    /** Those whose ways are known well enough from public sources. */
    val MODELS = mapOf(
      "bambu lab p1s" to Model("01P", storage = Storage.SD_CARD, calibratesVibration = true),
      "bambu lab p2s" to Model("22E", storage = Storage.USB_DRIVE, calibratesVibration = false),
    )

    /** Those that end a start, with what they mean where [PrinterError] does not know it. */
    val START_ERRORS = mapOf(
      "0500-4002" to "It did not find the file under the address it was given.",
      "0500-4003" to null,
      "0500-4004" to null,
      "0500-4006" to null,
      "0500-400B" to null,
      "0500-4037" to null,
      "0500-4038" to null,
      "0500-C010" to "Its storage could not be read or written.",
      "0700-8012" to "It did not accept the choice of trays.",
      "07FF-8012" to "It did not accept the choice of trays.",
    )
  }
}

private fun PrinterFilesException.Kind.logged() = when (this) {
  PrinterFilesException.Kind.UNREACHABLE -> "its file service does not answer"
  PrinterFilesException.Kind.NOT_TRUSTED -> "its file service shows another certificate"
  PrinterFilesException.Kind.NOT_AUTHORIZED -> "its file service refused the access code"
  PrinterFilesException.Kind.STORAGE -> "its storage could not take the file"
  PrinterFilesException.Kind.REFUSED -> "its file service refused"
  PrinterFilesException.Kind.DROPPED -> "the connection broke during the upload"
}
