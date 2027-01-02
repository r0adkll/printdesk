package app.printdesk.desktop.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.printdesk.desktop.InputFilament
import app.printdesk.desktop.ServerRefusal
import app.printdesk.desktop.SliceNumbers
import app.printdesk.desktop.earlierSlices
import app.printdesk.desktop.fitOf
import app.printdesk.desktop.isBusy
import app.printdesk.desktop.sliceInputs
import app.printdesk.model.Adjustment
import app.printdesk.model.AdjustmentValue
import app.printdesk.model.Adjustments
import app.printdesk.model.Color
import app.printdesk.model.CopiesOn
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.EstimateRequest
import app.printdesk.model.Job
import app.printdesk.model.Material
import app.printdesk.model.ObjectShape
import app.printdesk.model.OptionKind
import app.printdesk.model.PlateCopies
import app.printdesk.model.PlateEstimate
import app.printdesk.model.PlateOnPrinter
import app.printdesk.model.PlatePart
import app.printdesk.model.PlateParts
import app.printdesk.model.PresetRef
import app.printdesk.model.PrintJob
import app.printdesk.model.Project
import app.printdesk.model.Recipe
import app.printdesk.model.ProjectOption
import app.printdesk.model.Resolution
import app.printdesk.model.ResolveRequest
import app.printdesk.model.ResolvedJob
import app.printdesk.model.SlicerId
import app.printdesk.model.asPart
import app.printdesk.model.idle
import app.printdesk.model.machineSettings
import app.printdesk.model.offered
import app.printdesk.model.only
import app.printdesk.model.title
import app.printdesk.status.FilamentFit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What a new job starts from: what its project's page shows, or another job. Without a project, that is asked first. */
class NewJobSeed(val projectId: String?, val view: ViewChoices = ViewChoices(), val from: PrintJob? = null)

/** So many copies of a plate on one machine. */
data class CopyRow(val count: Int, val target: Target?)

/** What can be said of a filament that a machine has to have for a job. */
class Needed(val color: Color, val materialName: String?, val fit: FilamentFit?)

/** An adjustment as a job being put together has it. */
class Adjusting(
  val about: Adjustment,
  val on: Boolean,
  /** The plates it does something for, or null while that is not known of every one. */
  val plates: List<String>?,
  /** Why it does nothing for the others, each reason once. */
  val idle: List<String> = emptyList(),
) {
  val isApplicable get() = plates == null || plates.isNotEmpty()
}

/**
 * A job being put together (D107). Everything is worked out again from what was chosen, by the same
 * server rules that the job will be made by. Nothing is kept until it is created.
 */
class NewJobForm(private val services: Services, private val session: Session, project: Project, private val seed: NewJobSeed) {
  var project: Project by mutableStateOf(project)
    private set
  var colors: List<Color> by mutableStateOf(emptyList())
    private set
  private val materials: List<Material> get() = services.materials

  // What the person chooses

  /** The name as typed, or null while it follows the colors. */
  var ownName: String? by mutableStateOf(seed.from?.name)
  var orderRef by mutableStateOf(seed.from?.orderRef.orEmpty())
  var note by mutableStateOf(seed.from?.note.orEmpty())
  var quantity by mutableIntStateOf(seed.from?.quantity ?: 1)
    private set
  var colorway: String? by mutableStateOf((seed.from?.colorwayId ?: seed.view.colorway.takeIf { seed.from == null })?.takeIf { id -> project.colorways.any { it.id == id } })
    private set
  /** Answers to single options, over the colorway's. */
  var picks: Map<String, String> by mutableStateOf(seed.from?.choices ?: seed.view.picks)
    private set
  /** The plates that are not to be printed, by name. */
  private var leftOut by mutableStateOf(emptySet<String>())
  /** The parts of a plate that are not to be printed, by the plate's name (D125). */
  private val partsOff = mutableStateMapOf<String, Set<PlatePart>>()
  /** What could not be carried over from the parts chosen in the job this one is a duplicate of. */
  var notCarried: List<String> by mutableStateOf(emptyList())
    private set
  /** What adjustments were set to, by id. One the person left alone is not here, and goes by its default. */
  var adjusted: Map<String, AdjustmentValue> by mutableStateOf(seed.from?.adjustments.orEmpty())
    private set
  /** The slicer of a plate, by its name, where it is not to be its recipe's (D114). */
  var engines: Map<String, SlicerId> by mutableStateOf(emptyMap())
    private set
  private var recipes: List<Recipe> by mutableStateOf(emptyList())
  /** Where a plate's copies go, by its name, once that was chosen. Until then it is the best there is. */
  private val placed = mutableStateMapOf<String, List<CopyRow>>()

  /** The machine first offered for a plate, kept so that a later reading does not swap it under the person's hand. */
  private val settled = mutableStateMapOf<String, Target>()

  // What follows from it

  /** What the choices print, with the server's own pick of printer. Null until that is known. */
  var resolution: Resolution? by mutableStateOf(null)
    private set
  /** The same with every plate on one printer, by printer id: whether and with what that can slice each. */
  private val onPrinter = mutableStateMapOf<String, Resolution>()
  private val facts = mutableStateMapOf<PresetRef, JsonObject>()
  private var earlier by mutableStateOf(emptyMap<String, SliceNumbers>())
  /** What the server's own earlier slices came to, and the choices that holds for. */
  private var estimated: Pair<Any?, List<PlateEstimate>> by mutableStateOf(null to emptyList())
  var error: String? by mutableStateOf(null)
    private set
  var creating by mutableStateOf(false)
    private set

  init {
    seed.from?.let { from ->
      for ((plate, prints) in from.prints.groupBy { it.plateName }) {
        placed[plate] = prints.groupingBy { Target(it.printerId, it.machineId) }.eachCount().map { (target, count) -> CopyRow(count, target) }
      }
    }
  }

  private suspend fun <T> ask(action: () -> T): T = withContext(services.io) { action() }

  /** Reads what there is to choose among. */
  suspend fun load() {
    services.learnMachines()
    services.jobs.learnAdjustments()
    // Every machine is offered, each with what it is doing.
    services.watch.read(services.watch.printers.map { it.id })
    trying("The colors could not be loaded") {
      colors = ask { session.editor.colors() }
      val now = ask { session.editor.project(project.id) }
      project = now
      services.learned(now)
      recipes = ask { session.editor.recipes() }
    }
    // A job that is made again keeps its slicers, also where the recipe has another one by now.
    if (seed.from != null && !loaded) carryParts(seed.from)
    if (seed.from != null && !loaded) engines = seed.from.prints.associate { it.plateName to it.engine }.filter { (plate, engine) -> engine != recipeEngine(plate) }
    if (colorway != null && project.colorways.none { it.id == colorway }) colorway = null
    // An answer the project no longer takes is dropped: an option that went, or a color no longer offered.
    picks = picks.filter { (name, value) ->
      val option = project.options.firstOrNull { it.name == name } ?: return@filter false
      if (option.kind == OptionKind.COLOR) option.offered(colors).any { it.id == value } else option.choices.any { it.name == value }
    }
    loaded = true
  }
  private var loaded by mutableStateOf(false)

  private suspend fun trying(what: String, action: suspend () -> Unit) {
    try {
      action()
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      error = "$what: ${e.message ?: "the server did not answer"}"
    }
  }

  /**
   * Chooses the parts that [from] was made for. In another version they are known by name, and what
   * is not there any more, or is new, is said: nobody looked at it when the parts were chosen.
   */
  private fun carryParts(from: PrintJob) {
    val said = mutableListOf<String>()
    for ((plate, before) in from.prints.mapNotNull { print -> print.parts?.let { print.plateName to it } }.distinct()) {
      val now = partsOn(plate).ifEmpty { continue }
      fun List<PlatePart>.has(part: PlatePart) = any { it.name == part.name && it.occurrence == part.occurrence }
      val (kept, off) = now.partition { before.printed.has(it) }
      if (from.versionId != project.versions.last().id) {
        if (kept.isEmpty()) {
          said += "None of the parts this job printed of $plate are in the project's newest version, so all of it is ticked."
          continue
        }
        before.printed.filterNot(now::has).let { gone -> if (gone.isNotEmpty()) said += "$plate no longer has ${gone.joinToString(", ") { before.title(it) }}, which this job printed." }
        off.filterNot(before.leftOut::has).let { new -> if (new.isNotEmpty()) said += "$plate has ${new.joinToString(", ") { title(it, now) }} now, which this job did not know. It is left out." }
        val numbers = { parts: List<PlatePart> -> parts.groupingBy { it.name }.eachCount() }
        val had = numbers(before.printed + before.leftOut)
        numbers(now).filter { (name, count) -> had[name] != null && had[name] != count }.keys.let { names -> if (names.isNotEmpty()) said += "$plate has another number of parts named ${names.joinToString(", ")} now. Check which are ticked." }
      }
      if (off.isNotEmpty()) partsOff[plate] = off.toSet()
    }
    notCarried = said
  }

  /** What has to be asked of the server again when it changes. */
  val asked: Any? get() = if (loaded) listOf(project.copy(name = ""), colorway, picks, engines) else null

  /** Works out what would print. */
  suspend fun resolve() {
    if (!loaded) return
    error = null
    resolution = null
    settled.clear()
    onPrinter.clear()
    trying("The server could not work out what would print") {
      val found = ask { session.api.resolve(project.id, ResolveRequest(colorway, picks, engines = engines)) }
      if (resolution == null && seed.from != null && !leftOutFound) {
        leftOut = found.jobs.map { it.name }.toSet() - seed.from.prints.map { it.plateName }.toSet()
        leftOutFound = true
      }
      services.watch.met(found.jobs.mapNotNull { it.printer })
      resolution = found
    }
  }
  private var leftOutFound = false

  /** The printers the job would use. */
  val using: Set<String> get() = slicedFor.map { it.printerId }.toSet()

  /** What is sliced: each plate for each printer it goes to, once. */
  val slicedFor: List<PlateOnPrinter> get() = ticked.flatMap { plate -> rowsOf(plate).mapNotNull { it.target?.printerId }.distinct().map { PlateOnPrinter(plate, it, asked(plate)) } }

  /** Asks what each printer in use would slice with, for those not asked about yet. */
  suspend fun checkPrinters(using: Set<String>) {
    val jobs = resolution?.jobs ?: return
    for (id in using - onPrinter.keys) trying("The settings could not be checked") {
      val found = ask { session.api.resolve(project.id, ResolveRequest(colorway, picks, jobs.associate { it.name to id }, engines)) }
      if (resolution?.jobs == jobs) onPrinter[id] = found
    }
    val presets = using.mapNotNull { onPrinter[it] }.flatMap { found -> found.jobs.flatMap { listOfNotNull(it.machine, it.process) } }.toSet() - facts.keys
    // Only for a line of detail, so one that cannot be had is left out.
    for (ref in presets) facts[ref] = try { ask { session.api.flattenedPreset(ref) } } catch (e: CancellationException) { throw e } catch (_: Exception) { JsonObject(emptyMap()) }
    val inputs = ticked.flatMap { plate -> rowsOf(plate).mapNotNull { row -> row.target?.let { inputsOf(plate, it.printerId) } } }.toSet()
    earlier = ask { earlierSlices(services.workRoot, inputs) }
    learnEstimates()
  }

  private val estimatedFor: Any get() = Triple(asked, adjusted, partsOff.toMap())

  /** Asks the server about the plates this Mac has not sliced like this itself. Only for a line of detail, so nothing is said when it cannot tell. */
  private suspend fun learnEstimates() {
    val about = estimatedFor
    val open = slicedFor.filter { (plate, printer) -> on(plate, printer)?.isComplete == true && here(plate, printer) == null }
    val request = EstimateRequest(open, colorway, picks, adjusted, engines)
    val found = if (open.isEmpty()) emptyList() else try { ask { session.jobs.estimates(project.id, request) } } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
    estimated = about to found
  }

  // Plates

  /** Every plate the choices print, in the project's order. */
  val plates: List<String> get() = resolution?.jobs.orEmpty().map { it.name }
  val ticked: List<String> get() = plates.filter { it !in leftOut }
  fun isTicked(plate: String) = plate !in leftOut
  fun tick(plate: String, on: Boolean) {
    leftOut = if (on) leftOut - plate else leftOut + plate
    // A plate to be printed has something to print.
    if (on && partsOn(plate).all { it in partsOff[plate].orEmpty() }) partsOff -= plate
  }

  // Parts of a plate (D125)

  private fun plateNow(plate: String): Job? = project.versions.last().jobs.firstOrNull { it.name == plate }
  /** What can be ticked on a plate. None when the server does not say what is on it. */
  fun partsOn(plate: String): List<PlatePart> = plateNow(plate)?.objects.orEmpty().map { it.asPart }
  fun shapeOf(plate: String, part: PlatePart): ObjectShape? = plateNow(plate)?.objects?.firstOrNull { it.objectId == part.objectId }?.shape
  fun isPrinted(plate: String, part: PlatePart) = part !in partsOff[plate].orEmpty()
  /** With the last of its parts the plate itself is left out. */
  fun tickPart(plate: String, part: PlatePart, on: Boolean) {
    val off = partsOff[plate].orEmpty().let { if (on) it - part else it + part }
    if (off.isEmpty()) partsOff -= plate else partsOff[plate] = off
    if (partsOn(plate).all { it in off }) tick(plate, false)
  }
  fun tickAllParts(plate: String) { partsOff -= plate }
  /** What is printed of a plate, or null when that is all of it. */
  fun partsOf(plate: String): PlateParts? {
    val (off, on) = partsOn(plate).partition { it in partsOff[plate].orEmpty() }
    return if (off.isEmpty() || on.isEmpty()) null else PlateParts(on, off)
  }
  private fun asked(plate: String): List<PlatePart>? = partsOf(plate)?.printed?.map { it.copy(objectId = null) }
  /** Whether a slot is printed with at all, as far as that is known. */
  fun isNeeded(slot: String): Boolean = resolution?.slots?.firstOrNull { it.name == slot }?.let { found -> ticked.any { found.slotId in slotsOf(it) } } != false

  /** Where a plate's copies go. One machine takes all there are. */
  fun rowsOf(plate: String): List<CopyRow> {
    val rows = placed[plate] ?: listOf(CopyRow(quantity, null))
    val there = rows.map { row -> row.copy(target = row.target?.let(::stillThere) ?: settled[plate]?.let(::stillThere) ?: best(plate)) }
    return if (there.size == 1) listOf(there[0].copy(count = quantity)) else there
  }

  /** A machine or printer that was deleted is no choice any more. Until it is known which there are, it is taken as it is. */
  private fun stillThere(target: Target): Target? {
    val watch = services.watch
    if (watch.printers.isEmpty()) return target
    val printer = watch.printer(target.printerId) ?: return null
    val machines = watch.of(printer.id) ?: return target
    return if (target.machineId == null) target.takeIf { machines.isEmpty() } else target.takeIf { machines.any { it.id == target.machineId } }
  }

  /** The server's pick of printer, and of its machines the one that could be read, has the most of the colors loaded, and is free. */
  private fun best(plate: String): Target? {
    val printer = resolution?.jobs?.firstOrNull { it.name == plate }?.printer ?: return null
    val machines = services.watch.of(printer.id).orEmpty()
    val machine = machines.maxWithOrNull(
      compareBy(
        { services.watch.state(it.id) != null },
        { machine -> needed(plate, machine.id).count { it.fit is FilamentFit.Match } },
        { services.watch.state(it.id)?.isBusy == false },
        { -machines.indexOf(it) },
      ),
    )
    return Target(printer.id, machine?.id)
  }

  /** Keeps to what is offered now, once the machines have said all they will. */
  fun settle() {
    if (services.watch.machines == null) return
    for (plate in plates) if (plate !in settled) best(plate)?.let { settled[plate] = it }
  }

  fun count(plate: String, row: Int, count: Int) { placed[plate] = rowsOf(plate).mapIndexed { at, it -> if (at == row) it.copy(count = count) else it } }
  fun place(plate: String, row: Int, target: Target) { placed[plate] = rowsOf(plate).mapIndexed { at, it -> if (at == row) it.copy(target = target) else it } }

  /** Takes one copy from the machine with the most, for another one. */
  fun addRow(plate: String, targets: List<Target>) {
    val rows = rowsOf(plate)
    val most = rows.indices.maxBy { rows[it].count }
    val full = rows.sumOf { it.count } >= quantity
    val next = targets.firstOrNull { target -> rows.none { it.target == target } } ?: rows[most].target
    placed[plate] = rows.mapIndexed { at, it -> if (at == most && full) it.copy(count = it.count - 1) else it } + CopyRow(1, next)
  }
  fun canAddRow(plate: String): Boolean = rowsOf(plate).let { rows -> rows.size < quantity && (rows.any { it.count > 1 } || rows.sumOf { it.count } < quantity) }

  /** Its copies go to the first of those left. */
  fun removeRow(plate: String, row: Int) {
    val rows = rowsOf(plate)
    placed[plate] = rows.filterIndexed { at, _ -> at != row }.mapIndexed { at, it -> if (at == 0) it.copy(count = it.count + rows[row].count) else it }
  }

  fun useForAll(target: Target) { for (plate in ticked) placed[plate] = listOf(CopyRow(quantity, target)) }

  fun changeQuantity(to: Int) {
    // For one copy there is nothing to split.
    if (to == 1) for ((plate, rows) in placed.toMap()) placed[plate] = rows.take(1)
    quantity = to
  }

  // Options

  fun chooseColorway(id: String?) { colorway = id; picks = emptyMap() }
  fun pick(option: String, value: String) { picks = picks + (option to value) }

  /** The answer an option has now: the person's, the colorway's or the default. */
  fun answer(option: ProjectOption): String? =
    picks[option.name] ?: project.colorways.firstOrNull { it.id == colorway }?.choices?.get(option.name) ?: option.defaultColor ?: option.defaultChoice

  private fun slotsOf(plate: String): Set<String> = resolution?.jobs?.firstOrNull { it.name == plate }?.withChosen()?.filaments.orEmpty().map { it.slotId }.toSet()
  /** Without the filaments that only parts left out would print with. */
  private fun ResolvedJob.withChosen(): ResolvedJob {
    val used = partsOf(name)?.let { plateNow(name)?.only(it)?.parts?.map { part -> part.slotId }?.toSet() } ?: return this
    return copy(filaments = filaments.filter { it.slotId in used })
  }

  /** The name the job has until the person gives it one: the project and the colors it is printed in. */
  val autoName: String get() {
    val used = ticked.flatMap(::slotsOf).toSet()
    val names = resolution?.slots.orEmpty().filter { it.slotId in used || used.isEmpty() }.mapNotNull { it.color?.name }.distinct()
    // As many of the colors as the server takes in a name.
    return (names.size downTo 1).map { "${project.name} · ${names.take(it).joinToString(", ")}" }.firstOrNull { it.length <= MAX_NAME } ?: project.name.take(MAX_NAME)
  }
  val name: String get() = ownName ?: autoName

  // Slicers (D114)

  /** The slicer a plate's recipe is for. */
  fun recipeEngine(plate: String): SlicerId = recipes.firstOrNull { it.id == project.jobRecipes[plate] }?.engine ?: SlicerId.BAMBU
  /** The slicer a plate will be sliced with. */
  fun engineOf(plate: String): SlicerId = engines[plate] ?: recipeEngine(plate)
  /** Null goes by the recipe. */
  fun sliceWith(plate: String, engine: SlicerId?) { engines = if (engine == null) engines - plate else engines + (plate to engine) }

  // Slicing adjustments (D112)

  /** Every one there is, or null when the server could not say. */
  val adjustments: List<Adjusting>? get() = services.jobs.adjustments?.map { each ->
    val settings = ticked.associateWith { plate -> rowsOf(plate).map { row -> row.target?.let { settingsOn(plate, it.printerId) } } }
    val reasons = settings.mapValues { (_, found) -> found.map { it?.let { on -> each.idle(on.engine, on.process, on.machine) } } }
    Adjusting(
      each, (adjusted[each.id] ?: each.default) == AdjustmentValue.ON,
      settings.filter { (plate, found) -> found.indices.any { found[it] != null && reasons.getValue(plate)[it] == null } }.keys.toList().takeIf { settings.values.none { null in it } },
      reasons.values.flatten().filterNotNull().distinct(),
    )
  }
  fun adjust(id: String, on: Boolean) { adjusted = adjusted + (id to if (on) AdjustmentValue.ON else AdjustmentValue.OFF) }

  private class SettingsOn(val engine: SlicerId, val process: JsonObject, val machine: JsonObject)

  /** The settings a plate is sliced with for a printer, or null when they are not known. */
  private fun settingsOn(plate: String, printerId: String): SettingsOn? {
    val job = on(plate, printerId) ?: return null
    fun known(ref: PresetRef?) = facts[ref]?.takeIf { it.isNotEmpty() }
    return SettingsOn(job.engine, known(job.process) ?: return null, known(job.machine) ?: return null)
  }

  // What it comes to

  /** What a plate prints with on a machine, each color once, with how the machine has it. */
  fun needed(plate: String, machineId: String?): List<Needed> {
    val slots = resolution?.slots.orEmpty().filter { it.slotId in slotsOf(plate) }
    val state = machineId?.let(services.watch::state)
    return slots.mapNotNull { it.color }.distinctBy { it.id }.map { color ->
      val material = materials.firstOrNull { it.id == color.materialId }
      Needed(color, material?.name, state?.let { fitOf(color.hex, material, it) })
    }
  }

  private fun on(plate: String, printerId: String): ResolvedJob? = onPrinter[printerId]?.jobs?.firstOrNull { it.name == plate }?.withChosen()
  private val ResolvedJob.isComplete get() = machine != null && process != null && filaments.all { it.preset != null }

  /** Such as "0.4 mm nozzle · 0.20 mm layers", or the recipe's name when the presets do not say. */
  fun recipe(plate: String, printerId: String): String? {
    val job = on(plate, printerId) ?: return null
    fun number(ref: PresetRef?, key: String) = facts[ref]?.get(key).let { if (it is JsonArray) it.firstOrNull() else it }.let { it as? JsonPrimitive }?.contentOrNull?.toDoubleOrNull()
    val nozzle = number(job.machine, "nozzle_diameter")?.let { "$it mm nozzle" }
    val layers = number(job.process, "layer_height")?.let { "%.2f mm layers".format(java.util.Locale.ROOT, it) }
    // The usual slicer goes without saying.
    return listOfNotNull(nozzle, layers).ifEmpty { listOfNotNull(job.recipe) }.plus(listOfNotNull(job.engine.takeIf { it != SlicerId.BAMBU }?.label)).joinToString(" · ").ifEmpty { null }
  }

  private fun inputsOf(plate: String, printerId: String): String? {
    val job = on(plate, printerId)?.takeIf { it.isComplete } ?: return null
    val slots = resolution?.slots.orEmpty().associateBy { it.slotId }
    val filaments = job.filaments.map { InputFilament(slots[it.slotId]?.name ?: return null, slots[it.slotId]?.color?.hex ?: return null, it.preset!!) }
    // One a newer server has and this app does not has sliced nothing here before.
    val engine = if (job.engine in services.slicers.ids) services.slicers[job.engine] else return null
    val settings = settingsOn(plate, printerId) ?: return null
    val settled = Adjustments.settle(settings.process, settings.machine, settings.engine, adjusted, services.jobs.adjustments.orEmpty())
    return sliceInputs(job.jobId, printerId, job.machine!!, job.process!!, filaments, project.seams.filter { it.job == plate }, engine, settled.machineSettings, partsOf(plate))
  }

  /** What a plate came to when this Mac sliced it just like this. */
  private fun here(plate: String, printerId: String): SliceNumbers? = inputsOf(plate, printerId)?.let(earlier::get)

  /** What the whole job would take, as far as that is known from earlier slices. */
  class Forecast(val numbers: SliceNumbers, /** When the server made the oldest of its slices that this goes by. Null when they are all from here. */ val serverSlicedAt: Long?, /** Whether some are from here. */ val isPartlyHere: Boolean)

  /** The time and weight of the whole job, when every plate of it was sliced before just like this, here or on the server. */
  val forecast: Forecast? get() {
    val there = estimated.takeIf { it.first == estimatedFor }?.second.orEmpty()
    val each = ticked.flatMap { plate ->
      rowsOf(plate).map { row ->
        val printer = row.target?.printerId ?: return null
        val own = here(plate, printer)
        val other = if (own == null) there.firstOrNull { it.plate == plate && it.printerId == printer } ?: return null else null
        Triple(own ?: SliceNumbers(other!!.seconds, other.grams), row.count, other?.slicedAtEpochMillis)
      }
    }
    if (each.isEmpty()) return null
    val numbers = SliceNumbers(each.sumOf { (made, count) -> made.seconds * count }, each.sumOf { (made, count) -> made.grams * count })
    return Forecast(numbers, each.mapNotNull { it.third }.minOrNull(), each.any { it.third == null })
  }

  /** How many files are sliced: copies for one printer share theirs. */
  val files: Int get() = slicedFor.size
  val prints: Int get() = ticked.size * quantity

  /** What is missing for a plate to be sliced for the printers it is given, in the server's words. */
  val gaps: List<String> get() {
    val lacking = ticked.flatMap { plate -> rowsOf(plate).mapNotNull { it.target?.printerId }.distinct().filter { on(plate, it)?.isComplete == false }.map { plate to it } }
    return lacking.groupBy({ it.second }, { it.first }).flatMap { (printer, plates) ->
      val found = onPrinter.getValue(printer)
      val said = found.problems + found.settingsProblems
      // Those about other plates are left out where a problem names its plate.
      said.filter { problem -> plates.any { "'$it'" in problem } || found.jobs.none { "'${it.name}'" in problem } }
        .ifEmpty { listOf("${plates.joinToString(", ")} cannot be sliced for ${services.watch.printer(printer)?.name ?: "this printer"}") }
    }.distinct()
  }

  /** Why the job cannot be created yet, or null when it can. */
  val missing: String? get() {
    if (resolution == null) return if (error != null) "See above." else "Working out what would print…"
    if (plates.isEmpty()) return "These choices print no plates."
    if (ticked.isEmpty()) return "Tick at least one plate."
    for (plate in ticked) {
      val rows = rowsOf(plate)
      val sum = rows.sumOf { it.count }
      if (sum != quantity) return "$plate has $sum of $quantity copies placed."
      if (rows.any { it.target == null }) return "Choose a machine for $plate."
    }
    if (name.isBlank()) return "Give the job a name."
    if (name.trim().length > MAX_NAME) return "The name can be at most $MAX_NAME characters."
    if (ticked.any { plate -> rowsOf(plate).any { row -> row.target?.let { on(plate, it.printerId) } == null } }) return if (error != null) "See above." else "Checking the settings…"
    if (gaps.isNotEmpty()) return "Some plates cannot be sliced yet."
    return null
  }

  /** Makes the job. Answers null, with [error] saying why, when the server will not. */
  suspend fun create(): PrintJob? {
    if (creating || missing != null) return null
    creating = true
    error = null
    try {
      val plates = ticked.map { plate -> PlateCopies(plate, rowsOf(plate).map { CopiesOn(it.count, it.target!!.machineId, it.target.printerId.takeIf { _ -> it.target.machineId == null }) }, asked(plate)) }
      // One the server no longer has would be refused, as from a job that is duplicated.
      val known = services.jobs.adjustments?.map { it.id }
      val adjustments = adjusted.filterKeys { known == null || it in known }
      return services.jobs.create(CreatePrintJob(project.id, name.trim(), quantity, plates, colorway, picks, note.trim().ifEmpty { null }, orderRef.trim().ifEmpty { null }, adjustments, engines.filterKeys { it in ticked }))
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      // That is how a server from before parts could be chosen takes a request that names some.
      val old = e is ServerRefusal && e.status == 400 && ticked.any { partsOf(it) != null }
      error = "The job was not created: " + if (old) "this server cannot print only some parts of a plate yet. Update it, or tick them all." else e.message ?: "the server did not answer"
      return null
    } finally {
      creating = false
    }
  }

  companion object {
    const val MAX_NAME = 100
    const val MAX_QUANTITY = 50
  }
}
