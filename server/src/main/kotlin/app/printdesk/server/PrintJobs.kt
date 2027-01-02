package app.printdesk.server

import app.printdesk.model.AdjustmentValue
import app.printdesk.model.Adjustments
import app.printdesk.model.PackageAdjustment
import app.printdesk.model.CopiesOn
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.JobPrint
import app.printdesk.model.LanSendProgress
import app.printdesk.model.MachinePrint
import app.printdesk.model.PlateParts
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintJobSlot
import app.printdesk.model.PrintSlice
import app.printdesk.model.PrintStatus
import app.printdesk.model.ReportSlice
import app.printdesk.model.ReportSliceFailure
import app.printdesk.model.ResolveRequest
import app.printdesk.model.SavePrintJob
import app.printdesk.model.SavePrintMachine
import app.printdesk.model.SavePrintStatus
import app.printdesk.model.SliceOn
import app.printdesk.model.SlicedFile
import app.printdesk.model.SlicerId
import app.printdesk.model.StatusSource
import app.printdesk.model.only
import app.printdesk.server.db.PrintJobById
import app.printdesk.server.db.PrintdeskDb
import app.printdesk.server.db.PrintsOf
import java.security.SecureRandom
import java.util.UUID
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** A print the server is to slice, and for which printer. No slice made before [since] will do, and with [anyWeight] it may be far lighter than earlier ones. */
data class ServerSlice(val jobId: String, val printId: String, val plateId: String, val printerId: String, val since: Long, val anyWeight: Boolean) {
  /** Whether one slice serves both. */
  fun isCopyOf(other: ServerSlice) = jobId == other.jobId && plateId == other.plateId && printerId == other.printerId
}

/** Jobs: requests to print a project with chosen options, and the prints they are made of (D105). */
class PrintJobs(
  private val db: PrintdeskDb,
  private val clock: () -> Long,
  private val projects: Projects,
  private val options: Options,
  private val settings: Settings,
  private val newId: () -> String = { UUID.randomUUID().toString() },
  private val newCode: () -> String = ::randomCode,
  /** Told of every job made, changed or deleted, as it was and as it is now, once that is saved. */
  private val changed: (before: PrintJob?, after: PrintJob?) -> Unit = { _, _ -> },
) {
  /** How far the server is with sending a print to its machine, by the print's id (D116). */
  internal var sending: (String) -> LanSendProgress? = { null }

  private val q get() = db.printJobQueries
  private val stringMap = MapSerializer(String.serializer(), String.serializer())
  private val outcomeList = ListSerializer(PackageAdjustment.serializer())
  private val adjustmentMap = MapSerializer(String.serializer(), AdjustmentValue.serializer())
  private val engineMap = MapSerializer(String.serializer(), SlicerId.serializer())
  private val partsMap = MapSerializer(String.serializer(), PlateParts.serializer())
  private val slotList = ListSerializer(PrintJobSlot.serializer())
  private val gramsList = ListSerializer(Double.serializer())

  /** The sliced files that prints of a project's jobs have, by their fingerprints. */
  fun filesOfProject(projectId: String): List<String> = q.fingerprintsOfProject(projectId).executeAsList()

  fun get(id: String): PrintJob? = q.printJobById(id).executeAsOneOrNull()?.let(::job)

  /** Newest first. [active] keeps only those with something left to do, or only those without. [before] is the last job of the page before. */
  fun list(projectId: String? = null, active: Boolean? = null, limit: Int = DEFAULT_LIMIT, before: String? = null): List<PrintJob> {
    if (limit !in 1..MAX_LIMIT) throw InvalidException("limit must be from 1 to $MAX_LIMIT")
    return db.transactionWithResult {
      val last = before?.let { q.printJobById(it).executeAsOneOrNull() ?: throw InvalidException("the job to list from is no longer there") }
      q.printJobIds(projectId, active, last?.id, last?.created_at ?: 0, limit.toLong()).executeAsList().mapNotNull(::get)
    }
  }

  fun create(request: CreatePrintJob): PrintJob {
    val name = cleanName(request.name)
    if (request.quantity !in 1..MAX_QUANTITY) throw InvalidException("the quantity must be from 1 to $MAX_QUANTITY")
    Adjustments.problem(request.adjustments)?.let { throw InvalidException(it) }
    return saving {
      val project = projects.get(request.projectId) ?: throw InvalidException("the job is for a project that does not exist")
      val version = project.versions.last()
      val asked = ResolveRequest(request.colorway, request.choices, engines = request.engines)
      val resolution = options.resolve(project, asked)
      val included = resolution.jobs.map { it.name }.toSet()
      checkPlates(request, version.jobs.map { it.name }.toSet(), included)

      val plates = version.jobs.mapNotNull { plate -> request.plates.firstOrNull { it.plate == plate.name }?.let { plate to it } }
      val parts = plates.mapNotNull { (plate, wanted) -> plate.choose(wanted.parts)?.let { plate.id to it } }.toMap()
      // A slot that only parts left out print with needs no color.
      val usedSlots = plates.flatMap { (plate, _) -> plate.only(parts[plate.id]).parts.map { it.slotId } }.toSet()
      val slots = resolution.slots.filter { it.slotId in usedSlots }.map { slot ->
        val color = slot.color ?: throw InvalidException("slot '${slot.name}' has no color: choose the material it is printed in")
        PrintJobSlot(slot.name, color.id, color.name, color.materialId?.let(settings::material)?.name, color.hex)
      }

      val id = newId()
      val code = generateSequence(newCode).first { !q.codeIsUsed(it).executeAsOne() }
      val now = clock()
      q.insertCode(code)
      q.insertPrintJob(
        id = id,
        code = code,
        project_id = project.id,
        version_id = version.id,
        name = name,
        note = request.note.orNull(),
        order_ref = request.orderRef.orNull(),
        quantity = request.quantity.toLong(),
        colorway_id = request.colorway,
        colorway_name = project.colorways.firstOrNull { it.id == request.colorway }?.name,
        choices_json = Json.encodeToString(stringMap, options.everyChoice(project, asked)),
        slots_json = Json.encodeToString(slotList, slots),
        created_at = now,
        updated_at = now,
        adjustments_json = Json.encodeToString(adjustmentMap, request.adjustments),
        // Kept for every plate, chosen or the recipe's, so that the job goes on meaning the same.
        engines_json = Json.encodeToString(engineMap, plates.associate { (plate, _) -> plate.id to resolution.jobs.first { it.jobId == plate.id }.engine }),
        parts_json = Json.encodeToString(partsMap, parts),
      )
      var number = 1L
      for ((plate, wanted) in plates) {
        val targets = wanted.copies.flatMap { on -> target(on.machineId, on.printerId, "plate '${plate.name}'").let { target -> List(on.count) { target } } }
        targets.forEachIndexed { at, target ->
          q.insertPrint(
            id = newId(),
            print_job_id = id,
            number = number,
            code = "$code-$number",
            plate_id = plate.id,
            copy = at + 1L,
            printer_id = target.printerId,
            printer_name = target.printerName,
            machine_id = target.machineId,
            machine_name = target.machineName,
            status = PrintStatus.SLICING.name,
            status_source = StatusSource.DESKTOP.name,
            slice_on = (request.sliceOn ?: SliceOn.DESKTOP).name,
          )
          number++
        }
      }
      get(id)!!
    }.also { changed(null, it) }
  }

  /**
   * One at a time. SQLite sees to that as well (D119), but what happens in here is also done to files
   * (see [SlicedFiles]), and waiting here is fairer than SQLite's way of asking again now and then.
   */
  internal fun <T> saving(block: () -> T): T = synchronized(this) { db.transactionWithResult { block() } }

  private fun checkPlates(request: CreatePrintJob, all: Set<String>, included: Set<String>) {
    if (request.plates.isEmpty()) throw InvalidException("choose at least one plate to print")
    val seen = mutableSetOf<String>()
    for ((plate, copies) in request.plates.map { it.plate to it.copies }) {
      if (plate !in all) throw InvalidException("this project has no plate named '$plate'")
      if (plate !in included) throw InvalidException("these choices leave plate '$plate' out")
      if (!seen.add(plate)) throw InvalidException("plate '$plate' is listed more than once")
      // Before adding up, so that no count can hide in a sum.
      if (copies.any { it.count !in 1..request.quantity }) throw InvalidException("plate '$plate' has a machine with no copies, or with more than the job's ${request.quantity}")
      val count = copies.sumOf(CopiesOn::count)
      if (count != request.quantity) throw InvalidException("plate '$plate' has $count ${if (count == 1) "copy" else "copies"} given to machines, and the job is for ${request.quantity}")
    }
  }

  /** Null when there is no such job. */
  fun saveDetails(id: String, request: SavePrintJob): PrintJob? {
    val name = cleanName(request.name)
    val (before, after) = saving {
      val before = get(id) ?: return@saving null
      q.updatePrintJob(name, request.note.orNull(), request.orderRef.orNull(), clock(), id)
      before to get(id)
    } ?: return null
    changed(before, after)
    return after
  }

  /** Deletes a job with its prints, whatever their status. Its code is never given out again. */
  fun delete(id: String): Boolean {
    val before = saving {
      get(id)?.also {
        q.deletePrintsOf(id)
        q.deletePrintJob(id)
      }
    } ?: return false
    changed(before, null)
    return true
  }

  // Each of these changes one print, and answers its whole job, or null when there is no such print.

  fun saveMachine(id: String, printId: String, request: SavePrintMachine): PrintJob? =
    change(id, printId) { it.unlessSending().movedTo(target(request.machineId, request.printerId, "print ${it.code}")) }

  fun reportSlice(id: String, printId: String, request: ReportSlice): PrintJob? {
    val result = clean(request.slice)
    return change(id, printId) { it.sliced(request.printerId, result) }
  }

  fun reportSliceFailure(id: String, printId: String, request: ReportSliceFailure): PrintJob? {
    val reason = request.message.orNull() ?: throw InvalidException("say why it could not be sliced")
    return change(id, printId) { it.sliceFailed(request.printerId, reason) }
  }

  /**
   * Has a print sliced anew, [on] the server or a desktop. One that only changes hands is not: a slice
   * there is of the same will do. [anyWeight] is a person's word that it may be far lighter than before.
   */
  fun sliceAgain(id: String, printId: String, on: SliceOn, anyWeight: Boolean = false): PrintJob? = change(id, printId) { print ->
    print.unlessSending().sliceAgain(on).also { if (print.status != PrintStatus.SLICING) q.sliceAfresh(clock(), if (anyWeight) 1 else 0, printId) }
  }

  fun markSent(id: String, printId: String): PrintJob? = change(id, printId) { it.unlessSending().sent(clock()) }

  fun saveStatus(id: String, printId: String, request: SavePrintStatus): PrintJob? =
    change(id, printId) { it.setByHand(request.status, request.message.orNull(), clock()) }

  private fun JobPrint.unlessSending() = also { if (lanSend != null) throw PrintNotReadyException("print $code is being sent to ${machineName ?: "its machine"} right now") }

  // These are for the server's own slicing (D115). Each answers null too when the print is no longer the server's to slice.

  /** What there is to slice here, the longest waiting first. */
  fun forServer(): List<ServerSlice> = q.printsForServer { id, job, plate, printer, afresh, any -> ServerSlice(job, id, plate, printer, afresh ?: 0, any != 0L) }.executeAsList()

  /** [slice] answers what was made, or null to leave the print waiting. It is asked while nothing else can change. */
  fun slicedHere(what: ServerSlice, slice: () -> PrintSlice?): PrintJob? = unlessTaken {
    change(what.jobId, what.printId) { print -> slice()?.let { print.sliced(what.printerId, it, SliceOn.SERVER) } }
  }

  /** Every copy that waits for the same slice fails with it, as one change, so that it is told of once. */
  fun failedHere(what: ServerSlice, reason: String, tooLight: Boolean = false): PrintJob? {
    val (before, after) = saving {
      val before = get(what.jobId) ?: return@saving null
      val failing = before.prints.filter { it.status == PrintStatus.SLICING && it.sliceOn == SliceOn.SERVER && it.plateId == what.plateId && it.printerId == what.printerId }
      if (failing.isEmpty()) return@saving null
      for (each in failing) changeUntold(before.id, each.id) { it.sliceFailed(what.printerId, reason, SliceOn.SERVER, tooLight) }
      before to get(before.id)!!
    } ?: return null
    changed(before, after)
    return after
  }

  private fun unlessTaken(change: () -> PrintJob?): PrintJob? = try {
    change()
  } catch (_: PrintNotReadyException) {
    null
  }

  // And these are for following the machines (D108).

  /** The print with this code, and the id of its job. */
  fun findPrint(code: String): Pair<String, JobPrint>? = q.printByCode(code).executeAsOneOrNull()?.let { print(it.print_job_id, it.id) }

  /** Prints a machine was seen printing and has not been seen to end, each with the id of its job. */
  fun printsSeenPrintingOn(machineId: String): List<Pair<String, JobPrint>> =
    q.printsSeenPrintingOn(machineId).executeAsList().mapNotNull { print(it.print_job_id, it.id) }

  /** The last [limit] prints that ended on each machine there is, the newest first. */
  fun lastEnded(limit: Int): List<MachinePrint> {
    if (limit !in 1..MAX_ENDED) throw InvalidException("limit must be from 1 to $MAX_ENDED")
    return db.transactionWithResult {
      db.machineQueries.machines().executeAsList().flatMap { q.lastEndedOn(it.id, limit.toLong()).executeAsList() }.mapNotNull { row ->
        get(row.print_job_id)?.let { job -> MachinePrint(job.id, job.name, job.projectName, job.quantity, job.prints.first { it.id == row.id }) }
      }
    }
  }

  private fun print(jobId: String, printId: String) = get(jobId)?.prints?.firstOrNull { it.id == printId }?.let { jobId to it }

  /** As the others, but [step] can answer null to leave the print as it is. */
  fun changeFromMachine(id: String, printId: String, step: (JobPrint) -> JobPrint?): PrintJob? = change(id, printId, step)

  private fun change(id: String, printId: String, step: (JobPrint) -> JobPrint?): PrintJob? {
    val (before, after) = saving { changeUntold(id, printId, step) } ?: return null
    if (after !== before) changed(before, after)
    return after
  }

  /** The job before and after, which are the same one when nothing was to change. */
  private fun changeUntold(id: String, printId: String, step: (JobPrint) -> JobPrint?): Pair<PrintJob, PrintJob>? {
    val job = get(id) ?: return null
    val before = job.prints.firstOrNull { it.id == printId } ?: return null
    val after = step(before) ?: return job to job
    q.updatePrint(
      printer_id = after.printerId,
      printer_name = after.printerName,
      machine_id = after.machineId,
      machine_name = after.machineName,
      status = after.status.name,
      status_source = after.statusSource.name,
      progress = after.progress?.toLong(),
      message = after.message,
      seconds = after.slice?.seconds,
      grams = after.slice?.grams,
      filament_grams_json = after.slice?.let { Json.encodeToString(gramsList, it.filamentGrams) },
      fingerprint = after.slice?.fingerprint,
      sliced_on = after.slice?.slicedOn,
      adjustments_json = after.slice?.adjustments?.let { Json.encodeToString(outcomeList, it) },
      sent_at = after.sentAtEpochMillis,
      started_at = after.startedAtEpochMillis,
      finished_at = after.finishedAtEpochMillis,
      slice_on = after.sliceOn.name,
      too_light = if (after.tooLight) 1 else 0,
      sent_over_lan = if (after.sentOverLan) 1 else 0,
      id = printId,
    )
    q.touchPrintJob(clock(), id)
    return job to get(id)!!
  }

  /** [what] is being given the machine, for a refusal to name. */
  private fun target(machineId: String?, printerId: String?, what: String): PrintTarget {
    val machine = machineId?.let {
      db.machineQueries.machineById(it).executeAsOneOrNull() ?: throw InvalidException("$what is given a machine that does not exist")
    }
    if (machine != null && printerId != null && printerId != machine.printer_id) {
      throw InvalidException("$what is given machine '${machine.name}' and a printer it is not one of")
    }
    val printer = settings.printer(machine?.printer_id ?: printerId ?: throw InvalidException("$what needs a machine or a printer"))
      ?: throw InvalidException("$what is given a printer that does not exist")
    return PrintTarget(printer.id, printer.name, machine?.id, machine?.name)
  }

  private fun cleanName(text: String): String {
    val name = text.trim()
    if (name.isEmpty()) throw InvalidException("a job needs a name")
    if (name.length > MAX_NAME) throw InvalidException("a job's name can be at most $MAX_NAME characters")
    return name
  }

  private fun clean(slice: PrintSlice): PrintSlice {
    val fingerprint = slice.fingerprint.trim().lowercase()
    if (!SHA_256.matches(fingerprint)) throw InvalidException("the sliced file's fingerprint is not a SHA-256")
    if (slice.seconds < 0 || (slice.filamentGrams + slice.grams).any { !it.isFinite() || it < 0 }) {
      throw InvalidException("a slice cannot take less than no time or filament")
    }
    val slicedOn = slice.slicedOn.orNull() ?: throw InvalidException("say which computer has the sliced file")
    // One this server does not have is an older or a newer app's, and would mean nothing to anyone.
    val adjustments = slice.adjustments?.filter { each -> Adjustments.all.any { it.id == each.id } }?.distinctBy { it.id }
    return slice.copy(adjustments = adjustments, fingerprint = fingerprint, slicedOn = slicedOn)
  }

  private fun String?.orNull(): String? = this?.trim()?.ifEmpty { null }

  private fun job(row: PrintJobById) = PrintJob(
    id = row.id,
    code = row.code,
    projectId = row.project_id,
    projectName = row.project_name,
    versionId = row.version_id,
    versionNumber = row.version_number.toInt(),
    name = row.name,
    note = row.note,
    orderRef = row.order_ref,
    quantity = row.quantity.toInt(),
    colorwayId = row.colorway_id,
    colorwayName = row.colorway_name,
    choices = Json.decodeFromString(stringMap, row.choices_json),
    slots = Json.decodeFromString(slotList, row.slots_json),
    prints = Json.decodeFromString(engineMap, row.engines_json).let { engines ->
      val parts = Json.decodeFromString(partsMap, row.parts_json)
      q.printsOf(row.id).executeAsList().map { print(it, engines[it.plate_id] ?: SlicerId.BAMBU, parts[it.plate_id]) }
    },
    createdAtEpochMillis = row.created_at,
    updatedAtEpochMillis = row.updated_at,
    adjustments = Json.decodeFromString(adjustmentMap, row.adjustments_json),
  )

  private fun print(row: PrintsOf, engine: SlicerId, parts: PlateParts?) = JobPrint(
    id = row.id,
    code = row.code,
    plateId = row.plate_id,
    plateName = row.plate_name,
    copy = row.copy.toInt(),
    printerId = row.printer_id,
    printerName = row.printer_name_now ?: row.printer_name,
    machineId = row.machine_id,
    machineName = row.machine_name_now ?: row.machine_name,
    status = PrintStatus.valueOf(row.status),
    statusSource = StatusSource.valueOf(row.status_source),
    progress = row.progress?.toInt(),
    message = row.message,
    slice = row.fingerprint?.let {
      PrintSlice(row.seconds!!, row.grams!!, Json.decodeFromString(gramsList, row.filament_grams_json!!), it, row.sliced_on!!, row.file_md5?.let { md5 -> SlicedFile(row.file_size!!, md5) }, row.adjustments_json?.let { of -> Json.decodeFromString(outcomeList, of) })
    },
    sentAtEpochMillis = row.sent_at,
    startedAtEpochMillis = row.started_at,
    finishedAtEpochMillis = row.finished_at,
    engine = engine,
    sliceOn = SliceOn.valueOf(row.slice_on),
    tooLight = row.too_light != 0L,
    sentOverLan = row.sent_over_lan != 0L,
    lanSend = sending(row.id),
    parts = parts,
  )

  companion object {
    const val DEFAULT_LIMIT = 50
    private const val MAX_LIMIT = 200
    const val DEFAULT_ENDED = 3
    private const val MAX_ENDED = 20
    private const val MAX_NAME = 100
    private const val MAX_QUANTITY = 50
    private val SHA_256 = Regex("[0-9a-f]{64}")

    /** Capitals and digits without 0, O, 1, I and L, which are easily taken for one another. */
    private const val CODE_ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
    private const val CODE_LENGTH = 6
    private val random = SecureRandom()

    fun randomCode(): String = "PD-" + String(CharArray(CODE_LENGTH) { CODE_ALPHABET[random.nextInt(CODE_ALPHABET.length)] })
  }
}
