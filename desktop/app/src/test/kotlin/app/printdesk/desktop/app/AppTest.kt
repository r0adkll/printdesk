package app.printdesk.desktop.app

import kotlinx.coroutines.flow.onCompletion
import app.printdesk.desktop.CameraPicture
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.printdesk.live.CameraEvent
import app.printdesk.status.CameraState
import app.printdesk.status.CameraKind
import app.printdesk.status.Camera
import androidx.compose.ui.test.hasClickAction
import app.printdesk.model.LanSendProgress
import app.printdesk.model.LanSendStage
import app.printdesk.status.FilamentTray
import app.printdesk.status.LanReadiness
import app.printdesk.status.LanSendPlan
import app.printdesk.status.LanSending
import app.printdesk.status.NeededFilament
import app.printdesk.status.PrintFilament
import app.printdesk.status.SendOverLan
import app.printdesk.status.TrayChoice
import app.printdesk.status.TrayPlace
import app.printdesk.status.chooseTrays
import app.printdesk.status.loadedUnits
import app.printdesk.status.planFilaments
import app.printdesk.status.place
import kotlin.test.assertTrue
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import app.printdesk.desktop.DispatchDriver
import app.printdesk.desktop.PresetLibrary
import app.printdesk.desktop.PresetServer
import app.printdesk.desktop.PresetSync
import app.printdesk.desktop.SlicerNotFound
import app.printdesk.model.EstimateRequest
import app.printdesk.model.PlateEstimate
import app.printdesk.model.Preset
import app.printdesk.model.PresetVersion
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrinter
import app.printdesk.model.SavedPreset
import app.printdesk.desktop.MachineServer
import app.printdesk.desktop.MachineUnread
import app.printdesk.desktop.PrintdeskApi
import app.printdesk.desktop.ServerRefusal
import app.printdesk.engine.SliceFailed
import app.printdesk.engine.SlicedJob
import app.printdesk.engine.SlicerEngine
import app.printdesk.engine.SlicerEngines
import app.printdesk.model.AdjustmentOutcome
import app.printdesk.model.AdjustmentValue
import app.printdesk.model.Adjustments
import app.printdesk.model.Color
import app.printdesk.model.Colorway
import app.printdesk.model.Job
import app.printdesk.model.JobPackage
import app.printdesk.model.PackageFilament
import app.printdesk.model.PresetRef
import app.printdesk.model.Printer
import app.printdesk.model.Project
import app.printdesk.model.ProjectVersion
import app.printdesk.model.Resolution
import app.printdesk.model.ResolveRequest
import app.printdesk.model.ResolvedJob
import app.printdesk.model.ResolvedSlot
import app.printdesk.model.Slot
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import app.printdesk.desktop.JobServer
import app.printdesk.desktop.app.screens.JobScreen
import app.printdesk.desktop.app.screens.JobsScreen
import app.printdesk.model.CopiesOn
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.PlatePart
import app.printdesk.model.PlateParts
import app.printdesk.model.asPart
import app.printdesk.model.only
import app.printdesk.model.JobPart
import app.printdesk.model.JobPrint
import app.printdesk.model.MachinePrint
import app.printdesk.model.PlateCopies
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintJobSlot
import app.printdesk.model.PrintStatus
import app.printdesk.model.ReportSlice
import app.printdesk.model.ReportSliceFailure
import app.printdesk.model.ResolvedFilament
import app.printdesk.model.SavePrintJob
import app.printdesk.model.SavePrintMachine
import app.printdesk.model.PrintSlice
import app.printdesk.model.ServerSlicer
import app.printdesk.model.SliceOn
import app.printdesk.model.SliceRecord
import app.printdesk.model.SlicedFile
import app.printdesk.model.Slicing
import app.printdesk.model.StatusSource
import app.printdesk.model.isActive
import app.printdesk.model.overallStatus
import app.printdesk.desktop.app.screens.ConnectScreen
import app.printdesk.desktop.app.screens.ProjectScreen
import app.printdesk.desktop.app.screens.ProjectsScreen
import app.printdesk.desktop.app.screens.timeOf
import app.printdesk.status.AmsUnit
import app.printdesk.status.Machine
import app.printdesk.status.MachineStatus
import app.printdesk.status.MachineTest
import app.printdesk.status.Machines
import app.printdesk.status.Nozzle
import app.printdesk.status.SaveMachine
import app.printdesk.status.TestMachine
import app.printdesk.status.PrinterActivity
import app.printdesk.status.PrinterError
import app.printdesk.status.Temperature
import app.printdesk.status.PrinterState
import app.printdesk.status.StatusProblem
import app.printdesk.status.Tray
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import app.printdesk.live.LiveEvent
import app.printdesk.live.LiveMessage
import app.printdesk.live.NotificationKind
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import app.printdesk.desktop.ProjectEditor
import app.printdesk.model.Material
import app.printdesk.model.Recipe
import app.printdesk.model.SlicerId
import app.printdesk.model.ProjectOption
import app.printdesk.model.OptionKind
import app.printdesk.model.SaveColorway
import app.printdesk.model.SaveJobSeam
import app.printdesk.model.SeamCorner
import app.printdesk.model.JobSeam
import app.printdesk.model.JobObject
import app.printdesk.model.ObjectShape
import app.printdesk.model.FlatPoint
import app.printdesk.model.CornerSpot
import app.printdesk.model.ShapeChoice
import app.printdesk.model.offered
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.hasContentDescription
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

@OptIn(ExperimentalTestApi::class)
class AppTest {
  private val root: File = Files.createTempDirectory("printdesk-app").toFile()
  @AfterTest fun cleanUp() { root.deleteRecursively() }

  private val p2s = Printer("printer", "P2S", "Bambu Lab P2S", "m")
  private val black = Color("c1", "Black", "#161616", "mat")
  private val gold = Color("c2", "Gold", "#C9A24A", "mat")
  private val purple = Color("c3", "Royal Purple", "#5B2A86", "mat")

  /** A flat picture in one colour, standing in for the server's drawing. */
  private fun png(rgb: Int): ByteArray {
    val image = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
    for (x in 12 until 52) for (y in 8 until 56) image.setRGB(x, y, 0xFF000000.toInt() or rgb)
    return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
  }

  private inner class FakeServer(var ready: Boolean = true, val projects: Boolean = true, val logoFirst: Boolean = false) : PrintdeskApi, ProjectEditor, MachineServer, JobServer {
    val goodToken = "pd_good"
    var token = ""
    private val parts = listOf("s1", "s2").map { JobPart(it, it, it, it, it, it, emptyMap()) }
    private val version = ProjectVersion("v1", 2, "t", 0, listOf(Slot("s1", 1, "Body"), Slot("s2", 2, "Logo")), listOf(Job("j1", 1, "Case and lid", emptyMap(), parts), Job("j2", 2, "Inserts", emptyMap(), parts)))
    var project = Project("p1", "Pocket Case", 0, listOf(version), colorways = listOf(Colorway("cw1", "Royal", emptyMap())))
    /** The choices the last picture was asked for with. */
    var pictured: ResolveRequest? = null

    // The editor's side: enough of the server's rules to show a refusal.
    override fun project(id: String) = (listOf(project) + others).firstOrNull { it.id == id } ?: project
    /** More projects than the one, listed after it until they are put in another order. */
    var others = emptyList<Project>()
    fun withOthers(vararg names: String) = apply { others = names.mapIndexed { i, name -> Project("o${i + 1}", name, 0, listOf(version)) } }
    /** Every order the server was asked to put the projects in, and why it will not, if it will not. */
    val orders = mutableListOf<List<String>>()
    var refuseOrder: ServerRefusal? = null
    override fun orderProjects(ids: List<String>): List<Project> {
      orders += ids
      refuseOrder?.let { throw it }
      order = ids
      return projects()
    }
    private var order = emptyList<String>()
    override fun colors() = listOf(black, gold, purple)
    override fun materials() = listOf(Material("mat", "PLA Basic", "PLA", emptyMap()), Material("tpu", "TPU 95A", "TPU", emptyMap()))
    var recipes = listOf(Recipe("r1", "Case"), Recipe("r2", "TPU insert"))
    override fun recipes() = recipes
    override fun saveRecipe(id: String, recipe: app.printdesk.model.SaveRecipe): Recipe {
      val old = recipes.first { it.id == id }
      val saved = Recipe(id, recipe.name, recipe.presets, recipe.engine ?: old.engine, recipe.enginePresets ?: old.enginePresets)
      recipes = recipes.map { if (it.id == id) saved else it }
      return saved
    }
    private fun engineOf(plate: String, asked: Map<String, SlicerId>) = asked[plate] ?: recipes.firstOrNull { it.id == project.jobRecipes[plate] }?.engine ?: SlicerId.BAMBU
    /** What is missing before anything can be sliced with OrcaSlicer, if something is. */
    var orcaLacks: String? = null
    /** The names the server was asked to give the project. */
    val renames = mutableListOf<String>()
    override fun renameProject(projectId: String, name: String): Project {
      renames += name
      if (name.isEmpty()) throw ServerRefusal(422, "the project needs a name")
      if (name.equals("Pro Case", ignoreCase = true)) throw ServerRefusal(422, "there is already a project named 'Pro Case'")
      return project.copy(name = name).also { project = it }
    }
    override fun saveOptions(projectId: String, options: List<ProjectOption>): Project {
      for (colorway in project.colorways) for ((name, choice) in colorway.choices) {
        val option = options.firstOrNull { it.name == name } ?: throw ServerRefusal(422, "colorway '${colorway.name}' would no longer work: there is no option '$name'")
        if (option.kind == OptionKind.COLOR && option.offered(colors()).none { it.id == choice }) throw ServerRefusal(422, "colorway '${colorway.name}' would no longer work: '$name' does not offer that color")
      }
      return project.copy(options = options).also { project = it }
    }
    override fun saveJobRecipes(projectId: String, jobs: Map<String, String>) = project.copy(jobRecipes = jobs).also { project = it }
    /** Every seam choice sent, in order. */
    val seamsSent = mutableListOf<SaveJobSeam>()
    override fun saveSeam(projectId: String, seam: SaveJobSeam): Project {
      seamsSent += seam
      val kept = project.seams.filterNot { it.job == seam.job && it.objectName == seam.objectName && it.occurrence == seam.occurrence }
      if (seam.corner == SeamCorner.HIGH_X_HIGH_Y && refuseSeam != null) throw ServerRefusal(422, refuseSeam!!)
      return project.copy(seams = kept + listOfNotNull(seam.corner?.let { JobSeam(seam.job, seam.objectName, seam.occurrence, it) })).also { project = it }
    }
    var refuseSeam: String? = null
    override fun saveColorway(projectId: String, id: String?, colorway: SaveColorway): Colorway {
      if (project.colorways.any { it.name == colorway.name && it.id != id }) throw ServerRefusal(409, "a colorway named '${colorway.name}' already exists")
      val saved = Colorway(id ?: "cw${project.colorways.size + 1}", colorway.name, colorway.choices)
      project = project.copy(colorways = project.colorways.filter { it.id != saved.id } + saved)
      return saved
    }
    override fun deleteColorway(projectId: String, id: String) { project = project.copy(colorways = project.colorways.filter { it.id != id }) }

    override fun projects(): List<Project> {
      if (token != goodToken) throw ServerRefusal(401, "the server did not accept the token")
      return if (projects) (listOf(project) + others).sortedBy { each -> order.indexOf(each.id).let { if (it < 0) order.size else it } } else emptyList()
    }
    /** What was last asked of the server, to see that a run's own answers reach it. */
    var resolved: ResolveRequest? = null
    val packaged = CopyOnWriteArrayList<ResolveRequest>()
    val estimated = CopyOnWriteArrayList<EstimateRequest>()
    var estimate: (EstimateRequest) -> List<PlateEstimate> = { emptyList() }
    override fun estimates(projectId: String, request: EstimateRequest) = estimate(request).also { estimated += request }
    override fun resolve(projectId: String, request: ResolveRequest): Resolution {
      resolved = request
      val all = listOf("j1" to "Case and lid", "j2" to "Inserts").filter { (_, plate) ->
        // A plate that a choice between plates names is printed when that choice was made.
        project.options.filter { it.kind == OptionKind.SHAPE && it.choices.any { choice -> plate in choice.jobs } }.all { option -> option.choices.firstOrNull { it.name == answer(request, option) }?.jobs.orEmpty().contains(plate) }
      }
      return Resolution(
        "v1",
        all.map { (id, plate) ->
          val printer = printerOf(request.printers[plate])
          ResolvedJob(id, plate, printer, "Case", PresetRef("m-${printer.id}", printer.name, 1), PresetRef("p", "Case", 1).takeIf { ready || id == "j1" }, listOf("s1", "s2").map { ResolvedFilament(it, "PLA Basic", PresetRef("f", "PLA", 1)) }, engineOf(plate, request.engines))
            .let { if (it.engine == SlicerId.ORCA && orcaLacks != null) it.copy(process = null) else it }
        },
        listOf(ResolvedSlot("s1", "Body", colorOf(request, "Body")), ResolvedSlot("s2", "Logo", colorOf(request, "Logo"))),
        emptyList(), if (ready) listOfNotNull(orcaLacks?.takeIf { all.any { (_, plate) -> engineOf(plate, request.engines) == SlicerId.ORCA } }) else listOf("plate 'Inserts' has no recipe"),
        ready && (orcaLacks == null || all.none { (_, plate) -> engineOf(plate, request.engines) == SlicerId.ORCA }),
      )
    }
    private fun printerOf(id: String?) = if (id == p1s.id) p1s else p2s
    private fun answer(request: ResolveRequest, option: ProjectOption) =
      request.choices[option.name] ?: project.colorways.firstOrNull { it.id == request.colorway }?.choices?.get(option.name) ?: option.defaultColor ?: option.defaultChoice
    private fun colorOf(request: ResolveRequest, slot: String): Color =
      project.options.firstOrNull { it.kind == OptionKind.COLOR && it.slot == slot }?.let { option -> colors().firstOrNull { it.id == answer(request, option) } }
        ?: if (slot == "Logo") gold else if (request.colorway == "cw1") purple else black
    override fun jobPackage(projectId: String, jobId: String, request: ResolveRequest): JobPackage {
      packaged += request
      val printer = printerOf(request.printers.values.firstOrNull())
      val body = colorOf(request, "Body")
      return JobPackage(
        jobId, if (jobId == "j1") "Case and lid" else "Inserts", jobId.replace('j', 'a').repeat(32), 1, printer, PresetRef("m-${printer.id}", printer.name, 1), PresetRef("p", "Case", 1),
        // Positions say where each is loaded; the order they are listed in need not follow them.
        filaments ?: listOf(PackageFilament(1, "Body", body, "PLA Basic", PresetRef("f", "PLA", 1)), PackageFilament(2, "Logo", colorOf(request, "Logo"), "PLA Basic", PresetRef("f", "PLA", 1))).let { if (logoFirst) it.reversed() else it },
      )
    }

    /** The jobs made, newest last, and every one that was asked for. */
    val made = CopyOnWriteArrayList<PrintJob>()
    val asked = CopyOnWriteArrayList<CreatePrintJob>()
    private var clock = System.currentTimeMillis()
    /** Why it will not answer anything about jobs, if it will not. */
    var jobsFail: (() -> Exception)? = null
    private fun find(id: String) = made.firstOrNull { it.id == id } ?: throw ServerRefusal(404, "there is no such job")
    /** How often lists of jobs were asked for, and which jobs by themselves. */
    val listReads = AtomicInteger()
    val jobReads = CopyOnWriteArrayList<String>()
    override fun printJobs(projectId: String?, active: Boolean?, limit: Int, before: String?): List<PrintJob> {
      listReads.incrementAndGet()
      jobsFail?.let { throw it() }
      val all = made.reversed().filter { (projectId == null || it.projectId == projectId) && (active == null || it.status.isActive == active) }
      return (if (before == null) all else all.dropWhile { it.id != before }.drop(1)).take(limit)
    }
    override fun printJob(id: String) = jobReads.add(id).let { jobsFail }?.let { throw it() } ?: made.firstOrNull { it.id == id }
    /** A server from before parts could be chosen takes no request that names some (D125). */
    var knowsParts = true
    override fun createPrintJob(job: CreatePrintJob): PrintJob {
      if (!knowsParts && job.plates.any { it.parts != null }) throw ServerRefusal(400, "the request body could not be read")
      asked += job
      val n = made.size + 1
      val request = ResolveRequest(job.colorway, job.choices)
      val prints = job.plates.flatMap { plate -> plate.copies.flatMap { on -> List(on.count) { on } }.mapIndexed { at, on -> Triple(plate.plate, at + 1, on) } }.mapIndexed { at, (plate, copy, on) ->
        val machine = kept?.firstOrNull { it.id == on.machineId }
        val printer = printerOf(machine?.printerId ?: on.printerId)
        JobPrint("job$n-${at + 1}", "PD-TEST$n-${at + 1}", if (plate == "Inserts") "j2" else "j1", plate, copy, printer.id, printer.name, machine?.id, machine?.name, PrintStatus.SLICING, StatusSource.DESKTOP, null, null, null, null, null, null, engineOf(plate, job.engines), job.sliceOn ?: SliceOn.DESKTOP, parts = job.plates.first { it.plate == plate }.parts?.let { asked -> partsOf(plate, asked) })
      }
      val newest = project(job.projectId).versions.last()
      val printed = prints.distinctBy { it.plateId }.flatMap { print -> newest.jobs.first { it.id == print.plateId }.only(print.parts).parts.map { it.slotId } }.toSet()
      val slots = newest.slots.filter { it.id in printed }.map { it.name }.map { slot -> colorOf(request, slot).let { PrintJobSlot(slot, it.id, it.name, "PLA Basic", it.hex) } }
      val now = ++clock
      return PrintJob(
        "job$n", "PD-TEST$n", job.projectId, project(job.projectId).name, newest.id, newest.number, job.name, job.note, job.orderRef, job.quantity, job.colorway, project.colorways.firstOrNull { it.id == job.colorway }?.name,
        project.options.mapNotNull { option -> answer(request, option)?.let { option.name to it } }.toMap(), slots, prints, now, now, adjustments = job.adjustments,
      ).also { made += it }
    }
    private fun partsOf(plate: String, asked: List<PlatePart>): PlateParts {
      val (printed, leftOut) = project.versions.last().jobs.first { it.name == plate }.objects.map { it.asPart }.partition { part -> asked.any { it.name == part.name && it.occurrence == part.occurrence } }
      return PlateParts(printed, leftOut)
    }
    /** Has the newest version's Inserts hold these things, each in the Body slot but for the lid's, which is in the Logo's. */
    fun withInserts(vararg names: String, versionId: String = "v1") = apply {
      val seen = HashMap<String, Int>()
      val objects = names.mapIndexed { at, name ->
        val w = if ("insert" in name) 30.0 - at * 6 else 9.0
        fun at(x: Double, y: Double) = FlatPoint(x * w, y * w * 0.7)
        val outline = listOf(at(-1.0, -0.8), at(-0.8, -1.0), at(0.8, -1.0), at(1.0, -0.8), at(1.0, 0.8), at(0.8, 1.0), at(-0.8, 1.0), at(-1.0, 0.8))
        JobObject("$versionId-o$at", name, seen.merge(name, 1, Int::plus)!!, ObjectShape(outline, emptyList(), listOf(-w, -w * 0.7, 0.0), listOf(w, w * 0.7, 5.0), listOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 50.0 * at, 60.0, 0.0), true))
      }
      val last = project.versions.last()
      val version = last.copy(id = versionId, jobs = last.jobs.map { job -> if (job.name != "Inserts") job else job.copy(objects = objects, parts = objects.map { JobPart(it.objectId + "p", it.objectId, "p", it.name, it.name, if (it.name == "Lid insert") "s2" else "s1", emptyMap()) }) })
      project = project.copy(versions = project.versions.filter { it.id != versionId } + version)
    }
    private fun put(job: PrintJob): PrintJob {
      val now = job.copy(updatedAtEpochMillis = ++clock, status = overallStatus(job.prints.map { it.status }), counts = PrintStatus.entries.associateWith { status -> job.prints.count { it.status == status } })
      made[made.indexOfFirst { it.id == job.id }] = now
      return now
    }
    /** Changes a print as the server would, whoever asked: also for what a machine reports. */
    fun change(jobId: String, printId: String, change: (JobPrint) -> JobPrint) = find(jobId).let { job -> put(job.copy(prints = job.prints.map { if (it.id == printId) change(it) else it })) }
    override fun savePrintJob(id: String, details: SavePrintJob) = put(find(id).copy(name = details.name, note = details.note, orderRef = details.orderRef))
    override fun deletePrintJob(id: String) { made.remove(find(id)) }
    override fun printPackage(jobId: String, printId: String): JobPackage {
      val print = find(jobId).prints.first { it.id == printId }
      refusePackage?.let { throw ServerRefusal(422, it) }
      return jobPackage(find(jobId).projectId, print.plateId, ResolveRequest(find(jobId).colorwayId, find(jobId).choices, mapOf(print.plateName to print.printerId)))
        .let { pkg -> print.parts?.let { parts -> pkg.copy(parts = parts, filaments = pkg.filaments.filter { each -> find(jobId).slots.any { it.slot == each.slot } }.mapIndexed { at, it -> it.copy(position = at + 1) }) } ?: pkg }
        .let { it.copy(engine = print.engine, adjustments = Adjustments.settle(flattenedPreset(it.process), flattenedPreset(it.machine), print.engine, find(jobId).adjustments)) }.also { given += it }
    }
    /** Every package a print was sliced from. */
    val given = CopyOnWriteArrayList<JobPackage>()
    override fun adjustments() = Adjustments.all
    /** Whether the recipe has Avoid crossing walls on. */
    var avoidsWalls = false
    var refusePackage: String? = null
    override fun savePrintMachine(jobId: String, printId: String, machine: SavePrintMachine) = change(jobId, printId) { print ->
      if (print.status !in listOf(PrintStatus.SLICING, PrintStatus.READY, PrintStatus.FAILED)) throw ServerRefusal(409, "${print.code} was already sent")
      val on = kept?.firstOrNull { it.id == machine.machineId }
      val printer = printerOf(on?.printerId ?: machine.printerId)
      val moved = print.copy(printerId = printer.id, printerName = printer.name, machineId = on?.id, machineName = on?.name)
      if (printer.id == print.printerId) moved else moved.copy(status = PrintStatus.SLICING, slice = null, message = null)
    }
    override fun reportSlice(jobId: String, printId: String, report: ReportSlice) = change(jobId, printId) { print ->
      if (print.status != PrintStatus.SLICING || print.printerId != report.printerId) throw ServerRefusal(409, "${print.code} is not waiting for this slice")
      print.copy(status = PrintStatus.READY, slice = report.slice, sliceOn = SliceOn.DESKTOP)
    }
    override fun reportSliceFailure(jobId: String, printId: String, report: ReportSliceFailure) = change(jobId, printId) { print ->
      if (print.status != PrintStatus.SLICING || print.printerId != report.printerId) throw ServerRefusal(409, "${print.code} is not waiting for a slice")
      print.copy(status = PrintStatus.FAILED, message = report.message)
    }
    /** How the server slices; null is one too old to. Each file it has, by print, and what was fetched and sent. */
    var slicing: Slicing? = null
    val sliced = HashMap<String, String>()
    val fetched = CopyOnWriteArrayList<String>()
    val uploaded = CopyOnWriteArrayList<String>()
    var cutShort = false
    val resliced = CopyOnWriteArrayList<String>()
    override fun slicing() = slicing
    /** The server finishes slicing the prints of a plate. */
    fun finish(jobId: String, plate: String, text: String = "gcode of $plate") {
      val hash = java.security.MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
      for (print in find(jobId).prints.filter { it.plateName == plate && it.status == PrintStatus.SLICING }) {
        sliced[print.id] = text
        change(jobId, print.id) { it.copy(status = PrintStatus.READY, slice = PrintSlice(1500, 143.25, listOf(140.19, 3.06), hash, "the server", SlicedFile(text.length.toLong(), "0".repeat(32)))) }
      }
    }
    override fun sliceRecord(jobId: String, printId: String) = SliceRecord(printPackage(jobId, printId), rearranged = true)
    override fun downloadSliced(jobId: String, printId: String, into: File) {
      fetched += printId
      into.writeText(sliced.getValue(printId).let { if (cutShort) it.dropLast(3) else it })
    }
    override fun uploadSliced(jobId: String, printId: String, file: File) {
      uploaded += printId
      val hash = find(jobId).prints.first { it.id == printId }.slice?.fingerprint
      for (print in find(jobId).prints.filter { it.slice?.fingerprint == hash }) change(jobId, print.id) { it.copy(slice = it.slice?.copy(file = SlicedFile(file.length(), "0".repeat(32)))) }
    }
    override fun reslicePrint(jobId: String, printId: String, on: SliceOn, anyWeight: Boolean) = change(jobId, printId) { print ->
      resliced += "$printId on $on" + if (anyWeight) " at any weight" else ""
      if (print.status != PrintStatus.READY && print.status != PrintStatus.FAILED) throw ServerRefusal(409, "${print.code} cannot be sliced again")
      print.copy(status = PrintStatus.SLICING, slice = null, message = null, sliceOn = on, tooLight = false)
    }
    override fun markPrintSent(jobId: String, printId: String) = change(jobId, printId) { print ->
      if (print.status != PrintStatus.READY && print.status != PrintStatus.SENT) throw ServerRefusal(409, "${print.code} is not ready to be sent")
      print.copy(status = PrintStatus.SENT, sentAtEpochMillis = clock)
    }
    override fun savePrintStatus(jobId: String, printId: String, status: PrintStatus) =
      change(jobId, printId) { it.copy(status = status, statusSource = StatusSource.MANUAL, message = null, finishedAtEpochMillis = clock.takeIf { _ -> status == PrintStatus.DONE || status == PrintStatus.CANCELLED }) }

    /** What each job prints with, in place of a body and a logo. */
    var filaments: List<PackageFilament>? = null
    /** Answers what the machines of a printer say, and which printers were asked about. */
    var machines: () -> List<MachineStatus>? = { emptyList() }
    val lookedAt = CopyOnWriteArrayList<String>()
    override fun machineStatuses(printerId: String): List<MachineStatus>? {
      lookedAt += printerId
      return machines.invoke()
    }
    /** The machines kept; null stands for a server from before machines. */
    var kept: MutableList<Machine>? = null
    var statusUnavailable: String? = null
    /** What each machine says when it is read, by id, and which were read, in order. */
    val states = mutableMapOf<String, () -> MachineStatus>()
    val statusReads = mutableListOf<String>()
    /** Answers a test, and the reading a save begins with. */
    var tried: () -> MachineTest = { passed(state()) }
    /** The fingerprint of a certificate nobody vouches for, which has to be accepted; null when its issuer is known. */
    var unknownIssuer: String? = null
    /** The fingerprint each test and save with an access code came with. */
    val accepted = mutableListOf<String?>()
    private fun met(accept: String?): MachineTest {
      accepted += accept
      val fingerprint = unknownIssuer ?: return tried()
      if (accept == fingerprint) return tried().copy(issuer = "CN=Somebody", issuerVerified = false, certificateCount = 1)
      return MachineTest(true, false, true, fingerprint, false, false, null, StatusProblem(StatusProblem.Kind.UNKNOWN_ISSUER, "No authority Printdesk knows issued it."), "CN=Somebody", false, 1)
    }
    /** Whether the stored access codes can still be used. */
    var codesUsable = true
    /** What was saved: the machine's id if it had one, and whether an access code came with it. */
    val saves = mutableListOf<Pair<String?, Boolean>>()
    var listFails = false
    override fun machines() = if (listFails) throw ServerRefusal(500, "something broke") else kept?.let { Machines(it.toList(), statusUnavailable) }
    override fun endedPrints(): List<MachinePrint>? = made.flatMap { job ->
    job.prints.filter { it.machineId != null && it.finishedAtEpochMillis != null && (it.status == PrintStatus.DONE || it.status == PrintStatus.ATTENTION) }.map { MachinePrint(job.id, job.name, job.projectName, job.quantity, it) }
  }.sortedByDescending { it.print.finishedAtEpochMillis }

    override fun machineStatus(id: String): MachineStatus {
      statusReads += id
      return states[id]?.invoke() ?: MachineStatus(id, id, readAt, state(), null)
    }
    override fun testMachine(machine: TestMachine) = met(machine.acceptFingerprint)
    override fun saveMachine(id: String?, machine: SaveMachine): Machine {
      val all = kept ?: throw ServerRefusal(404, "no such thing")
      val old = all.firstOrNull { it.id == id }
      if (machine.code == null && old?.host != machine.host && !codesUsable) throw ServerRefusal(409, "The access code must be entered again.")
      if (machine.code == null && old != null && old.serial != machine.serial) throw ServerRefusal(422, "another serial is another machine, so its access code is needed too")
      all.firstOrNull { it.id != id && it.serial == machine.serial && machine.serial != old?.serial }?.let { throw ServerRefusal(422, "the machine with that serial is already here, as '${it.name}'") }
      if (machine.code != null) met(machine.acceptFingerprint).let { test -> test.problem?.let { throw MachineUnread(it.message, test) } }
      saves += id to (machine.code != null)
      val saved = Machine(id ?: "m${all.size + 1}", machine.name, machine.printerId, machine.host, machine.serial, "ab", true, issuerVerified = unknownIssuer == null)
      if (old == null) all += saved else all[all.indexOf(old)] = saved
      return saved
    }
    override fun deleteMachine(id: String) { kept?.removeAll { it.id == id } }

    // Sending from the server (D118). The trays are chosen as the real one does.
    /** Whether this server can send prints at all. */
    var sendsPrints = true
    var readiness = LanReadiness.ACCEPTS
    /** Machines it was switched off for by the server itself. */
    val endedFor = mutableSetOf<String>()
    val switched = CopyOnWriteArrayList<Pair<String, Boolean>>()
    override fun lanSending(id: String): LanSending? {
      if (!sendsPrints) return null
      val why = when (readiness) {
        LanReadiness.ACCEPTS -> "The machine says that it takes prints from other software: Developer Mode is on."
        LanReadiness.REFUSES -> "The machine only takes prints from Bambu Lab's own software. Printdesk can send to it when it is in LAN-only mode with Developer Mode switched on."
        LanReadiness.UNKNOWN -> "This machine does not say whether Developer Mode is on. Sending a print will tell."
      }
      return LanSending(id, kept.orEmpty().first { it.id == id }.lanSend, readiness, why, id in endedFor)
    }
    override fun switchLanSending(id: String, on: Boolean): LanSending {
      switched += id to on
      endedFor -= id
      kept = kept.orEmpty().map { if (it.id == id) it.copy(lanSend = on) else it }.toMutableList()
      return lanSending(id)!!
    }
    // Cameras (D121)
    /** How each machine's camera stands. A machine without one is as with a server too old to show any. */
    val cameras = java.util.concurrent.ConcurrentHashMap<String, Camera>()
    val cameraSwitched = CopyOnWriteArrayList<Pair<String, Boolean>>()
    val cameraTried = CopyOnWriteArrayList<String>()
    val stillsAsked = CopyOnWriteArrayList<String>()
    var still: (String) -> CameraPicture = { CameraPicture(null, null, "The camera's connection broke.") }
    /** What trying a camera finds. */
    var cameraFinds: (Camera) -> Camera = { it.copy(state = CameraState.READY, lastTriedAtEpochMillis = System.currentTimeMillis(), pictureAtEpochMillis = System.currentTimeMillis()) }
    override fun camera(id: String) = cameras[id]
    override fun switchCamera(id: String, on: Boolean): Camera {
      cameraSwitched += id to on
      kept = kept.orEmpty().map { if (it.id == id) it.copy(camera = on) else it }.toMutableList()
      return cameras.getValue(id).copy(enabled = on, state = if (on) CameraState.READY else CameraState.OFF, offSinceMachineChanged = false).also { cameras[id] = it }
    }
    override fun testCamera(id: String): Camera {
      cameraTried += id
      return cameraFinds(cameras.getValue(id)).also { cameras[id] = it }
    }
    override fun cameraStill(id: String) = still(id).also { stillsAsked += id }

    /** What the sliced file of a print says it needs, and what the machine it is for has loaded. */
    var needed = listOf(PrintFilament(1, NeededFilament("PLA", "#161616")), PrintFilament(2, NeededFilament("PLA", "#C9A24A")))
    var loaded: () -> PrinterState = { resting }
    var speaksAgainst = emptyList<String>()
    var warns = emptyList<String>()
    val checks = CopyOnWriteArrayList<SendOverLan>()
    val sends = CopyOnWriteArrayList<Pair<String, SendOverLan>>()
    var refuseSend: String? = null
    private fun named(hex: String) = mapOf("#161616" to "Black", "#C9A24A" to "Gold", "#FFFFFF" to "White", "#B3261E" to "Red", "#1B6CA8" to "Blue")[hex]
    override fun checkSendOverLan(jobId: String, printId: String, how: SendOverLan): LanSendPlan {
      checks += how
      val state = loaded()
      val choices = chooseTrays(needed, state, how.trays.associate { it.filament to TrayPlace(it.unit, it.position) })
      val problems = speaksAgainst + choices.filterIsInstance<TrayChoice.Refused>().map { it.reason }
      return LanSendPlan(problems.isEmpty(), problems, warns + choices.mapNotNull { (it as? TrayChoice.Chosen)?.warning }, "x.gcode.3mf", 5, planFilaments(needed, choices, state, ::named), loadedUnits(state, ::named))
    }
    override fun sendOverLan(jobId: String, printId: String, how: SendOverLan): PrintJob {
      sends += printId to how
      refuseSend?.let { throw ServerRefusal(409, it) }
      return change(jobId, printId) { it.copy(message = null, lanSend = LanSendProgress(LanSendStage.UPLOADING, 0)) }
    }

    override fun file(hash: String) = ByteArray(0)
    /** A slab in the Body slot with a small block of the Logo slot on it; asked for per job. */
    val meshed = CopyOnWriteArrayList<String>()
    var models = true
    var meshFails: String? = null
    override fun mesh(projectId: String, jobId: String, only: Set<String>?): ByteArray? {
      meshed += jobId + only?.joinToString(",", " ").orEmpty()
      meshFails?.let { throw ServerRefusal(500, it) }
      if (!models) return null
      fun box(slot: String, x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float) = app.printdesk.model.MeshPart(
        slot, floatArrayOf(x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1),
        intArrayOf(0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7, 0, 1, 5, 0, 5, 4, 1, 2, 6, 1, 6, 5, 2, 3, 7, 2, 7, 6, 3, 0, 4, 3, 4, 7),
      )
      return app.printdesk.model.MeshPack.encode(listOf(box("s1", 0f, 0f, 0f, 60f, 40f, 8f), box("s2", 20f, 12f, 8f, 40f, 28f, 10f)))
    }
    override fun flattenedPreset(ref: PresetRef) = JsonObject(mapOf(*(if (ref.presetId == "p") arrayOf("layer_height" to JsonPrimitive("0.2"), "reduce_crossing_wall" to JsonPrimitive(if (avoidsWalls) "1" else "0")) else arrayOf("nozzle_diameter" to JsonArray(listOf(JsonPrimitive("0.4")))))))
    override fun preview(projectId: String, jobId: String?, request: ResolveRequest): ByteArray {
      pictured = request
      val body = project.options.firstOrNull { it.slot == "Body" }
      val chosen = colors().firstOrNull { it.id == (request.choices[body?.name] ?: project.colorways.firstOrNull { it.id == request.colorway }?.choices?.get(body?.name)) }
      return png(chosen?.hex?.removePrefix("#")?.toInt(16) ?: if (request.colorway == "cw1") 0x5B2A86 else 0x161616)
    }
  }

  private class Sent : DispatchDriver {
    val jobs = CopyOnWriteArrayList<String>()
    override val name = "Bambu Connect"
    val files = CopyOnWriteArrayList<File>()
    var fails: String? = null
    override fun send(job: SlicedJob) {
      fails?.let { throw IllegalStateException(it) }
      jobs += job.job.jobName
      files += job.file
    }
  }

  /** Stands in for the server's presets and printers. */
  private class FakePresets : PresetServer {
    val saved = LinkedHashMap<String, MutableList<SavePreset>>()
    val printers = mutableListOf<Printer>()
    var refuse: String? = null
    override fun presets() = saved.map { (id, versions) -> Preset(id, versions.last().kind, versions.last().name, versions.last().flavor, versions.size, "ACME 01.00", 0) }
    override fun version(presetId: String, number: Int) = saved.getValue(presetId)[number - 1].let { PresetVersion(number, it.systemBase, 0, it.document, it.flattened) }
    override fun save(preset: SavePreset): SavedPreset {
      if (preset.name == refuse) throw ServerRefusal(422, "the server would not take it")
      val id = listOfNotNull(preset.flavor.takeIf { it != "bambu" }, preset.kind, preset.name).joinToString("/")
      val versions = saved.getOrPut(id) { mutableListOf() }
      val changed = versions.lastOrNull()?.let { it.flattened != preset.flattened || it.document != preset.document } ?: true
      if (changed) versions += preset
      return SavedPreset(presets().first { it.id == id }, changed)
    }
    override fun printers() = printers.toList()
    override fun addPrinter(printer: SavePrinter) = Printer("printer-${printers.size + 1}", printer.name, printer.model, printer.machinePreset, printer.enginePresets.orEmpty()).also { printers += it }
    override fun savePrinter(id: String, printer: SavePrinter): Printer {
      val at = printers.indexOfFirst { it.id == id }
      return Printer(id, printer.name, printer.model, printer.machinePreset, printer.enginePresets ?: printers[at].enginePresets).also { printers[at] = it }
    }
  }

  /** A made-up slicer install: one machine, its print settings, built-in filaments and some of the user's own. */
  private fun slicer(): () -> PresetLibrary {
    val user = File(root, "slicer/user")
    val system = File(root, "slicer/system/ACME")
    fun write(base: File, path: String, json: String) = File(base, "$path.json").apply { parentFile.mkdirs(); writeText(json) }
    write(system, "machine/Box 0.4 nozzle", """{"name":"Box 0.4 nozzle","instantiation":"true","printer_model":"Box","nozzle_volume":["107"]}""")
    write(system, "machine/Tower 0.4 nozzle", """{"name":"Tower 0.4 nozzle","instantiation":"true","printer_model":"Tower"}""")
    write(system, "process/0.20mm Standard @Box", """{"name":"0.20mm Standard @Box","instantiation":"true","layer_height":"0.2","compatible_printers":["Box 0.4 nozzle"]}""")
    write(system, "filament/PLA Basic @Box", """{"name":"PLA Basic @Box","instantiation":"true","nozzle_temperature":["220"],"compatible_printers":["Box 0.4 nozzle"]}""")
    write(system, "filament/PETG HF @Box", """{"name":"PETG HF @Box","instantiation":"true","nozzle_temperature":["245"],"compatible_printers":["Box 0.4 nozzle"]}""")
    write(system, "filament/Brand/Brand TPU @Box", """{"name":"Brand TPU @Box","instantiation":"true","compatible_printers":["Box 0.4 nozzle"]}""")
    write(user, "filament/PLA tuned", """{"name":"PLA tuned","inherits":"PLA Basic @Box","nozzle_temperature":["215"]}""")
    write(user, "filament/Tower PLA", """{"name":"Tower PLA","nozzle_temperature":["210"],"compatible_printers":["Tower 0.4 nozzle"]}""")
    write(user, "process/Orphan", """{"name":"Orphan","inherits":"A preset that is gone"}""")
    return { PresetLibrary(PresetSync(user, system, "ACME 01.00")) }
  }

  /** OrcaSlicer on the same Mac: the same printer under the same name, with a print setting and filaments of its own. */
  private fun orca(): () -> PresetLibrary {
    val user = File(root, "orca/user")
    val system = File(root, "orca/system")
    fun write(base: File, path: String, json: String) = File(base, "$path.json").apply { parentFile.mkdirs(); writeText(json) }
    write(system, "ACME", """{"version":"02.03"}""")
    write(system, "ACME/machine/Box 0.4 nozzle", """{"name":"Box 0.4 nozzle","instantiation":"true","printer_model":"Box"}""")
    write(system, "ACME/machine/Tower 0.4 nozzle", """{"name":"Tower 0.4 nozzle","instantiation":"true","printer_model":"Tower"}""")
    write(system, "ACME/process/0.20mm Quality @Box", """{"name":"0.20mm Quality @Box","instantiation":"true","layer_height":"0.2","compatible_printers":["Box 0.4 nozzle"]}""")
    write(system, "ACME/filament/PLA Basic @Box", """{"name":"PLA Basic @Box","instantiation":"true","nozzle_temperature":["220"],"compatible_printers":["Box 0.4 nozzle"]}""")
    write(user, "filament/TPU soft", """{"name":"TPU soft","inherits":"PLA Basic @Box","nozzle_temperature":["230"]}""")
    return { app.printdesk.presets.OrcaPresets(user, system).let { PresetLibrary(PresetSync(it, it.systemBase, SlicerId.ORCA)) } }
  }

  /** Stands in for the server's materials and colors, with its rules about names and shades. */
  private class FakeMaterials(private val presets: FakePresets) : app.printdesk.desktop.MaterialServer {
    val colors = mutableListOf<app.printdesk.model.Color>()
    val materials = mutableListOf<app.printdesk.model.Material>()
    private var made = 0
    override fun colors() = colors.toList()
    override fun saveColor(id: String?, color: app.printdesk.model.SaveColor): app.printdesk.model.Color {
      if (!Regex("#[0-9A-Fa-f]{6}").matches(color.hex)) throw app.printdesk.desktop.ServerRefusal(422, "'${color.hex}' is not a color like #1B1B1D")
      if (colors.any { it.id != id && it.materialId == color.materialId && it.name.equals(color.name, ignoreCase = true) }) throw app.printdesk.desktop.ServerRefusal(422, "there is already a color named '${color.name}'")
      val saved = app.printdesk.model.Color(id ?: "color-${++made}", color.name, color.hex.uppercase(), color.materialId)
      val at = colors.indexOfFirst { it.id == saved.id }
      if (at >= 0) colors[at] = saved else colors += saved
      return saved
    }
    override fun deleteColor(id: String) { colors.removeAll { it.id == id } }
    override fun materials() = materials.toList()
    override fun saveMaterial(id: String?, material: app.printdesk.model.SaveMaterial): app.printdesk.model.Material {
      val saved = app.printdesk.model.Material(id ?: "material-${++made}", material.name, material.type, material.presets, material.enginePresets ?: materials.firstOrNull { it.id == id }?.enginePresets.orEmpty())
      val at = materials.indexOfFirst { it.id == saved.id }
      if (at >= 0) materials[at] = saved else materials += saved
      return saved
    }
    override fun deleteMaterial(id: String) {
      colors.firstOrNull { it.materialId == id }?.let { throw app.printdesk.desktop.ServerRefusal(409, "color '${it.name}' is made of it; give it another material first") }
      materials.removeAll { it.id == id }
    }
    override fun printers() = presets.printers.toList()
    override fun presets() = presets.presets()

    /** The catalog: two makers, as the server would give them. */
    private class Line(val line: app.printdesk.model.CatalogLine, val brandId: String, val shades: List<Pair<String, String>>, val leftOut: Int = 0)
    private val catalog = listOf(
      Line(app.printdesk.model.CatalogLine("l-basic", "Bambu Lab", "PLA Basic", "PLA", 3), "b-bambu", listOf("Black" to "#000000", "Jade White" to "#FFFFFF", "Orange" to "#FF6A13"), leftOut = 1),
      Line(app.printdesk.model.CatalogLine("l-matte", "Bambu Lab", "PLA Matte", "PLA", 1), "b-bambu", listOf("Charcoal" to "#000000")),
      Line(app.printdesk.model.CatalogLine("l-over", "Overture", "Overture PETG", "PETG", 1), "b-over", listOf("Space Gray" to "#5A5A5A")),
    )
    /** False stands for a server from before the catalog; [fetched] false for one that has not downloaded it. */
    var hasCatalog = true
    var fetched = true
    private fun matching(type: String?, brand: String?) = catalog.filter { (type == null || it.line.type == type) && (brand == null || it.brandId == brand) }
    override fun catalogStatus(): app.printdesk.model.CatalogStatus {
      if (!hasCatalog) throw app.printdesk.desktop.ServerRefusal(404, "the server answered 404")
      val has = if (fetched) catalog else emptyList()
      return app.printdesk.model.CatalogStatus(if (fetched) "2026.12.29" else null, null, has.map { it.brandId }.distinct().size, has.size, has.sumOf { it.shades.size }, "Filament data from the Open Filament Database.")
    }
    override fun refreshCatalog(): app.printdesk.model.CatalogStatus { fetched = true; return catalogStatus() }
    override fun catalogBrands(type: String?) = matching(type, null).groupBy { it.brandId }.map { (id, lines) -> app.printdesk.model.CatalogBrand(id, lines.first().line.brand, lines.size, lines.sumOf { it.shades.size }) }
    override fun catalogTypes(brand: String?) = matching(null, brand).groupBy { it.line.type }.map { (type, lines) -> app.printdesk.model.CatalogType(type, lines.size) }.sortedByDescending { it.lines }
    override fun catalogLines(brand: String?, type: String?, search: String?) = matching(type, brand).map { it.line }
    private fun materialOf(line: Line) = if (line.line.brand == "Bambu Lab") "Bambu ${line.line.name}" else line.line.name
    override fun catalogLine(id: String): app.printdesk.model.CatalogLinePlan {
      val line = catalog.first { it.line.id == id }
      val material = materials.firstOrNull { it.name == materialOf(line) }
      return app.printdesk.model.CatalogLinePlan(
        line.line, materialOf(line), material?.id,
        line.shades.map { (name, hex) -> app.printdesk.model.CatalogLineColor(name, hex, name, colors.firstOrNull { it.name == name && material != null && it.materialId == material.id }?.id) },
        printers().filter { material == null || it.id !in material.presets }.map { it.name }, line.leftOut,
      )
    }
    override fun addCatalogColors(lineId: String, colors: List<String>): app.printdesk.model.AddedCatalogColors {
      val line = catalog.first { it.line.id == lineId }
      val plan = catalogLine(lineId)
      val material = materials.firstOrNull { it.id == plan.materialId } ?: saveMaterial(null, app.printdesk.model.SaveMaterial(plan.materialName, line.line.type))
      val added = plan.colors.filter { it.colorId == null && it.name in colors }.map { saveColor(null, app.printdesk.model.SaveColor(it.nameHere, it.hex, material.id)) }
      return app.printdesk.model.AddedCatalogColors(material, added)
    }
  }

  private fun services(
    server: FakeServer, sent: Sent = Sent(), fails: (JobPackage) -> Boolean = { false }, presets: FakePresets = FakePresets(), library: (() -> PresetLibrary)? = null, orca: (() -> PresetLibrary)? = null,
    materials: FakeMaterials = FakeMaterials(presets), warnings: List<String> = emptyList(), vault: TokenVault = FakeVault(),
    // Inline, so a screen has settled by the time the test looks at it.
    io: CoroutineContext = Dispatchers.Unconfined, computer: String = "Bench Mac",
    live: FakeLive? = null, notifier: Notifier? = null, feed: FakeFeed? = null,
  ) = Services(
    apiFor = { server.also { s -> s.token = it.token } },
    presetsFor = { presets },
    materialsFor = { materials },
    editorFor = { server },
    machinesFor = { server },
    jobsFor = { server },
    library = { of -> if (of == SlicerId.ORCA) orca?.invoke() ?: throw SlicerNotFound("OrcaSlicer has no printer presets on this Mac yet.") else (library ?: slicer())() },
    slicers = SlicerEngine { job, _, workDir ->
      slices += "${job.jobName} for ${job.printer.name}"
      if (fails(job)) throw SliceFailed("${job.jobName} could not be sliced for ${job.printer.name}: it does not fit")
      SlicedJob(job.copy(warnings = warnings), File(workDir, "${job.jobName}.gcode.3mf").apply { parentFile.mkdirs(); delete(); writeText("gcode of $job, slice ${slices.size}") }, if (job.jobId == "j1") 13985 else 1500, listOf(140.19, 3.06), rearranged = job.jobId == "j2")
    }.let { bambu -> SlicerEngines(bambu, object : SlicerEngine by bambu { override val id = SlicerId.ORCA }) },
    driver = sent,
    store = ConnectionStore(File(root, "connection.json"), vault),
    workRoot = File(root, "work"),
    io = io,
    computerName = { computer },
    liveFor = { live?.also { l -> l.listeners++ }?.events?.receiveAsFlow() ?: emptyFlow() },
    notifier = { notifier },
    cameraFor = { _, machine -> feed?.also { it.watched += machine }?.events?.receiveAsFlow()?.onCompletion { feed.left++ } ?: emptyFlow() },
    videoDecoder = { start -> if (playsVideo) counted(MacVideoDecoder.create(start) ?: DrawnDecoder()) else null },
  )

  @Volatile private var playsVideo = true
  @Volatile private var videoDecoded = 0

  private fun counted(decoder: VideoDecoder) = object : VideoDecoder by decoder {
    override fun decode(sample: ByteArray) = decoder.decode(sample).also { videoDecoded++ }
  }

  /** Stands in for the Mac's decoder where there is none. */
  private class DrawnDecoder : VideoDecoder {
    private var count = 0
    override fun decode(sample: ByteArray) = org.jetbrains.skia.Image.makeFromEncoded(DrawnScene.jpeg(count++)).toComposeImageBitmap()
    override fun close() = Unit
  }

  /** Stands in for the connection to a camera. */
  private class FakeFeed {
    val events = Channel<CameraEvent>(Channel.UNLIMITED)
    val watched = CopyOnWriteArrayList<String>()
    var left = 0
  }

  /** Stands in for the server's live connection: what a test says is what the app hears. */
  private class FakeLive {
    val events = Channel<LiveEvent>(Channel.UNLIMITED)
    var listeners = 0
    private var before = false
    fun connect() { events.trySend(LiveEvent.Connected(before, LiveMessage.Hello(0))); before = true }
    fun drop() { events.trySend(LiveEvent.Disconnected) }
    fun refuse() { events.trySend(LiveEvent.Refused) }
    fun say(message: LiveMessage) { events.trySend(LiveEvent.Received(message)) }
  }

  private class FakeNotifier(var allows: Boolean = true) : Notifier {
    val shown = CopyOnWriteArrayList<Note>()
    var asked = 0
    lateinit var press: (String) -> Unit
    override fun allowed() = allows.also { asked++ }
    override fun show(note: Note) { shown += note }
    override fun onOpen(open: (jobId: String) -> Unit) { press = open }
  }

  /** What the stand-in slicer was run for, in order. */
  private val slices = CopyOnWriteArrayList<String>()

  private fun ComposeUiTest.shot(name: String) {
    val dir = File(System.getProperty("printdesk.shots") ?: return).apply { mkdirs() }
    // An open menu is a second layer with its own root; the newest one is what is on top.
    val data = Image.makeFromBitmap(onAllNodes(androidx.compose.ui.test.isRoot()).onLast().captureToImage().asSkiaBitmap()).encodeToData(EncodedImageFormat.PNG) ?: return
    File(dir, "$name.png").writeBytes(data.bytes)
  }

  private fun ComposeUiTest.start(services: Services) {
    setContent { App(circuitFor(services), services) }
    waitForIdle()
  }

  private fun ComposeUiTest.connect(token: String = "pd_good") {
    onNodeWithContentDescription("Server address").performTextInput("https://printdesk.test")
    onNodeWithContentDescription("API token").performTextInput(token)
    onNodeWithText("Connect").performClick()
    waitForIdle()
  }

  @Test
  fun `connecting checks the address and token, and only a working connection is remembered`() = runComposeUiTest {
    val services = services(FakeServer())
    start(services)
    shot("1-connect")

    onNodeWithText("Connect").performClick()
    onNodeWithText("The server's address starts with https:// (or http:// on your own network).").assertExists()

    connect(token = "pd_wrong")
    onNodeWithText("the server did not accept the token").assertExists()
    assertNull(services.store.load())
    shot("2-connect-refused")
  }

  @Test
  fun `a token the vault will not take is said on the connect screen, and is not put in the file`() = runComposeUiTest {
    val services = services(FakeServer(), vault = FakeVault().apply { refuse = "the macOS Keychain did not keep the API token" })
    start(services)
    connect()

    onNodeWithText("The connection could not be saved: the macOS Keychain did not keep the API token").assertExists()
    onNodeWithText("Connect").assertIsEnabled()
    assertNull(services.session)
    assertEquals(false, File(root, "connection.json").exists())
    shot("2-connect-not-saved")
  }

  @Test
  fun `a token that cannot be read leaves the server's address to connect to again`() = runComposeUiTest {
    val vault = FakeVault()
    val services = services(FakeServer(), vault = vault)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    vault.refuse = "the Keychain is locked"
    start(services)

    onNodeWithText("Connect to Printdesk").assertExists()
    onNodeWithText("https://printdesk.test").assertExists()
  }

  @Test
  fun `a working connection shows the projects and is there at the next launch`() = runComposeUiTest {
    val services = services(FakeServer())
    start(services)
    connect()

    onNodeWithContentDescription("Open Pocket Case").assertExists()
    onNodeWithText("v2").assertExists()
    assertEquals(Connection("https://printdesk.test", "pd_good"), services.store.load())
    shot("3-projects")
  }

  @Test
  fun `a saved connection opens straight to the projects, and disconnecting forgets it`() = runComposeUiTest {
    val services = services(FakeServer())
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)

    onNodeWithContentDescription("Open Pocket Case").assertExists()
    onNodeWithText("Disconnect").performClick()
    waitForIdle()

    onNodeWithText("Connect to Printdesk").assertExists()
    onNodeWithText("could not be removed", substring = true).assertDoesNotExist()
    assertNull(services.store.load())
  }

  @Test
  fun `a token the vault will not delete is warned of after disconnecting, until there is a connection again`() = runComposeUiTest {
    val vault = FakeVault()
    val services = services(FakeServer(), vault = vault)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    vault.refuseDelete = "the macOS Keychain did not delete the API token: User interaction is not allowed."
    start(services)

    onNodeWithText("Disconnect").performClick()
    waitForIdle()

    val warning = "Disconnected, but the API token could not be removed from the macOS Keychain. Remove it in Keychain Access: search for Printdesk."
    onNodeWithText("Connect to Printdesk").assertExists()
    onNodeWithText("$warning The reason given: ${vault.refuseDelete}").assertExists()
    assertNull(services.session)
    assertEquals(false, File(root, "connection.json").exists())
    shot("2-connect-token-left")

    connect()
    onNodeWithContentDescription("Open Pocket Case").assertExists()
    assertNull(services.disconnectWarning)
  }

  @Test
  fun `a token left behind by changing servers is warned of once connected, until dismissed`() = runComposeUiTest {
    val vault = FakeVault()
    val services = services(FakeServer(), vault = vault)
    services.store.save(Connection("https://old.test", "pd_old"))
    // The saved token cannot be read, so the app asks to connect, and another server is given.
    vault.refuseRead = "User interaction is not allowed."
    vault.refuseDelete = "the macOS Keychain did not delete the API token: User interaction is not allowed."
    start(services)
    onNodeWithContentDescription("Server address").performTextClearance()
    connect()

    val warning = "Connected, but the API token for https://old.test could not be removed from the macOS Keychain. Remove it in Keychain Access: search for Printdesk." +
      " The reason given: ${vault.refuseDelete}"
    onNodeWithContentDescription("Open Pocket Case").assertExists()
    onNodeWithText(warning).assertExists()
    shot("2-switch-token-left")

    // It stays over other screens until it is dismissed.
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    onNodeWithText(warning).assertExists()
    onNodeWithText("Dismiss").performClick()
    waitForIdle()
    onNodeWithText(warning).assertDoesNotExist()
  }

  @Test
  fun `changing servers with a token that deletes says nothing`() = runComposeUiTest {
    val vault = FakeVault()
    val services = services(FakeServer(), vault = vault)
    services.store.save(Connection("https://old.test", "pd_old"))
    vault.refuseRead = "User interaction is not allowed."
    start(services)
    onNodeWithContentDescription("Server address").performTextClearance()
    connect()

    onNodeWithContentDescription("Open Pocket Case").assertExists()
    onNodeWithText("could not be removed", substring = true).assertDoesNotExist()
    onNodeWithText("Dismiss").assertDoesNotExist()
    assertEquals(listOf("https://old.test"), vault.deletes.toList())
  }

  private val PrintJob.states get() = prints.map { it.status }

  @Test
  fun `a job made from what the page shows is sliced in the background, and each print has its own file`() = runComposeUiTest {
    val server = FakeServer()
    val sent = Sent()
    val services = services(server, sent)
    val shown = mutableListOf<String>()
    services.reveal = { shown += it.name }
    openProject(services)
    onNodeWithText("Black").assertExists()
    onNodeWithText("No jobs yet. New job makes one from what is shown.").assertExists()
    shot("4-project")

    onNodeWithContentDescription("Colorway: Royal").performClick()
    waitForIdle()
    onNodeWithText("Royal Purple").assertExists()
    onNodeWithText("New job").performClick()
    waitForIdle()
    onNodeWithContentDescription("Job name").assertTextEquals("Pocket Case · Royal Purple, Gold")
    onNodeWithText("Time and weight are known once it is sliced.").assertExists()
    onNodeWithText("Slices in the background. Nothing is sent yet.").assertExists()
    onNodeWithText("2 files, 2 prints").assertExists()
    assertEquals(2, onAllNodesWithTextCompat("for P2S · 0.4 mm nozzle · 0.20 mm layers").fetchSemanticsNodes().size)
    onNodeWithContentDescription("Order reference").performTextInput("1184")
    onNodeWithContentDescription("Note").performTextInput("gift wrap")
    Thread.sleep(300)
    waitForIdle()
    shot("5-new-job")
    onNodeWithText("Create job").performClick()
    waitForIdle()

    assertEquals(
      listOf(CreatePrintJob("p1", "Pocket Case · Royal Purple, Gold", 1, listOf(PlateCopies("Case and lid", listOf(CopiesOn(1, null, p2s.id))), PlateCopies("Inserts", listOf(CopiesOn(1, null, p2s.id)))), "cw1", emptyMap(), "gift wrap", "1184")),
      server.asked,
    )
    assertEquals(listOf(PrintStatus.READY, PrintStatus.READY), server.made.single().states)
    assertEquals("Bench Mac", server.made.single().prints[0].slice?.slicedOn)
    assertEquals(13985L, server.made.single().prints[0].slice?.seconds)
    assertEquals(emptyList(), sent.jobs)
    // It is in the page's list, and counted beside the place where all are.
    onNodeWithText("JOBS · 1").assertExists()
    onNodeWithText("Order 1184 · gift wrap").assertExists()
    onNodeWithText("2 prints to send").assertExists()
    onNodeWithText("1 waiting").assertExists()
    shot("6-project-jobs")

    press("Open job Pocket Case · Royal Purple, Gold")
    press("Show the file of Inserts")
    assertEquals(listOf("Pocket Case - Inserts PD-TEST1-2.gcode.3mf"), shown)

    // Made once more, the numbers are known beforehand, and nothing is sliced again.
    press("Open Pocket Case")
    onNodeWithText("New job").performClick()
    waitForIdle()
    onNodeWithText("4h 18m · 286.5 g in all, as sliced before.").assertExists()
    onNodeWithText("Create job").performClick()
    waitForIdle()
    assertEquals(listOf("Case and lid for P2S", "Inserts for P2S"), slices)
    assertEquals(listOf(PrintStatus.READY, PrintStatus.READY), server.made[1].states)
  }

  @Test
  fun `a new job starts from the variant and colors looked at, and keeps a name that was typed`() = runComposeUiTest {
    val server = FakeServer()
    server.project = server.project.copy(
      options = listOf(
        ProjectOption("Body color", OptionKind.COLOR, slot = "Body", materials = listOf("mat"), defaultColor = "c1"),
        ProjectOption("Variant", OptionKind.SHAPE, choices = listOf(ShapeChoice("Carts", listOf("Case and lid")), ShapeChoice("Slim", listOf("Inserts"))), defaultChoice = "Carts"),
      ),
      colorways = listOf(Colorway("cw1", "Royal", mapOf("Body color" to "c3", "Variant" to "Carts"))),
    )
    openProject(services(server))
    onNodeWithContentDescription("Variant: Carts").assertIsSelected()
    press("Colorway: Royal")
    press("Variant: Slim")
    onNodeWithContentDescription("Variant: Slim").assertIsSelected()
    assertEquals(ResolveRequest(colorway = "cw1", choices = mapOf("Variant" to "Slim")), server.resolved)
    press("Body color")
    press("Pick Gold")
    val looked = mapOf("Variant" to "Slim", "Body color" to "c2")
    assertEquals(ResolveRequest(colorway = "cw1", choices = looked), server.resolved)
    shot("18-print-choices")

    onNodeWithText("New job").performClick()
    waitForIdle()
    // Both slots are gold, which is named once; the slim variant prints only the inserts.
    onNodeWithContentDescription("Job name").assertTextEquals("Pocket Case · Gold")
    onNodeWithContentDescription("Print Inserts").assertExists()
    onNodeWithContentDescription("Print Case and lid").assertDoesNotExist()
    // The name follows the colors until one is typed.
    onAllNodes(hasContentDescription("Body color")).onLast().performClick()
    waitForIdle()
    press("Pick Black")
    onNodeWithContentDescription("Job name").assertTextEquals("Pocket Case · Black, Gold")
    onNodeWithContentDescription("Job name").performTextClearance()
    waitForIdle()
    onNodeWithText("Give the job a name.").assertExists()
    onNodeWithText("Create job").assertIsNotEnabled()
    onNodeWithContentDescription("Job name").performTextInput("For the fair")
    waitForIdle()
    onAllNodes(hasContentDescription("Body color")).onLast().performClick()
    waitForIdle()
    press("Pick Royal Purple")
    onNodeWithContentDescription("Job name").assertTextEquals("For the fair")
    onNodeWithText("Create job").performClick()
    waitForIdle()
    assertEquals("For the fair", server.asked.single().name)
    assertEquals(mapOf("Variant" to "Slim", "Body color" to "c3"), server.asked.single().choices)

    // What was chosen in the dialog is the job's own: the page still shows what it did.
    onNodeWithContentDescription("Variant: Slim").assertIsSelected()
    press("Colorway: The defaults")
    assertEquals(ResolveRequest(), server.resolved)
  }

  /** The machines of two printers: a busy and an idle P1S, and an idle P2S with what the job needs. */
  private fun workshop() = twoMachines().apply {
    kept!!.add(machine("m3", "Bench P2S", p2s))
    machines = {
      if (lookedAt.last() == p2s.id) listOf(MachineStatus("m3", "Bench P2S", readAt, state(tray(0, "PLA", "#161616"), tray(1, "PLA", "#C9A24A")), null))
      else listOf(MachineStatus("m1", "Left P1S", readAt, state(tray(0, "PLA", "#161616"), activity = PrinterActivity.PRINTING, progress = 43, minutes = 75), null), MachineStatus("m2", "Right P1S", readAt, state(tray(2, "PLA", "#C9A24A")), null))
    }
  }

  @Test
  fun `three copies are split over two machines, which have to add up, and each printer's file is sliced once`() = runDesktopComposeUiTest(1280, 820) {
    val server = workshop()
    openProject(services(server, presets = printers()))
    onNodeWithText("New job").performClick()
    waitForIdle()
    // Each printer that has machines was read once, for the page and the dialog alike.
    assertEquals(listOf(p2s.id, "p1s"), server.lookedAt)
    repeat(2) { press("Quantity: one more") }
    onNodeWithText("2 files, 6 prints").assertExists()
    onNodeWithText("Slices 2 files for 6 prints. Nothing is sent yet.").assertExists()

    press("Add a machine for Case and lid")
    onNodeWithContentDescription("Copies of Case and lid 1: 2").assertExists()
    onNodeWithContentDescription("Copies of Case and lid 2: 1").assertExists()
    press("Machine for Case and lid 2")
    shot("7-new-job-machines")
    onAllNodesWithTextCompat("Right P1S").onLast().performClick()
    waitForIdle()
    onNodeWithText("3 files, 6 prints").assertExists()
    // The counts must come to the quantity before it can be created, and it says where they do not.
    press("Copies of Case and lid 1: one less")
    onNodeWithText("Case and lid has 2 of 3 copies placed.").assertExists()
    onNodeWithText("Create job").assertIsNotEnabled()
    press("Copies of Case and lid 2: one more")
    onNodeWithText("Create job").assertIsEnabled()
    Thread.sleep(300)
    waitForIdle()
    shot("8-new-job-three")
    onNodeWithText("Create job").performClick()
    waitForIdle()

    assertEquals(listOf(PlateCopies("Case and lid", listOf(CopiesOn(1, "m3"), CopiesOn(2, "m2"))), PlateCopies("Inserts", listOf(CopiesOn(3, "m3")))), server.asked.single().plates)
    assertEquals(List(6) { PrintStatus.READY }, server.made.single().states)
    assertEquals(listOf("Case and lid for P2S", "Case and lid for P1S", "Inserts for P2S"), slices)
    onNodeWithText("6 prints to send").assertExists()
  }

  @Test
  fun `a plate left out is not printed, and a job needs at least one`() = runComposeUiTest {
    val server = FakeServer()
    openProject(services(server, presets = printers()))
    onNodeWithText("New job").performClick()
    waitForIdle()
    press("Print Inserts")
    press("Print Case and lid")
    onNodeWithText("Tick at least one plate.").assertExists()
    onNodeWithText("Create job").assertIsNotEnabled()
    press("Print Case and lid")
    // With no machines set up a printer is chosen instead.
    press("Machine for Case and lid")
    onAllNodesWithTextCompat("P1S").onLast().performClick()
    waitForIdle()
    onNodeWithText("Create job").performClick()
    waitForIdle()
    assertEquals(listOf(PlateCopies("Case and lid", listOf(CopiesOn(1, null, "p1s")))), server.asked.single().plates)
    assertEquals(listOf("Case and lid for P1S"), slices)
  }

  @Test
  fun `a project that is not set up says what is missing, and the plates that are can still be printed`() = runComposeUiTest {
    val server = FakeServer(ready = false)
    openProject(services(server))
    onNodeWithText("• plate 'Inserts' has no recipe").assertExists()
    shot("9-not-ready")
    onNodeWithText("New job").performClick()
    waitForIdle()
    onNodeWithText("Some plates cannot be sliced yet.").assertExists()
    onNodeWithText("Create job").assertIsNotEnabled()
    press("Print Inserts")
    onNodeWithText("Create job").performClick()
    waitForIdle()
    assertEquals(listOf(PrintStatus.READY), server.made.single().states)
  }

  @Test
  fun `one plate that cannot be sliced does not stop the other, says why, and can be tried again`() = runComposeUiTest {
    val server = FakeServer()
    var broken = true
    openProject(services(server, fails = { broken && it.jobId == "j1" }))
    onNodeWithText("New job").performClick()
    waitForIdle()
    press("Quantity: one more")
    onNodeWithText("Create job").performClick()
    waitForIdle()
    assertEquals(listOf(PrintStatus.FAILED, PrintStatus.FAILED, PrintStatus.READY, PrintStatus.READY), server.made.single().states)
    // The copies share the failure as they would the slice.
    assertEquals(listOf("Case and lid for P2S", "Inserts for P2S"), slices)
    press("Open job Pocket Case · Black, Gold")
    assertEquals(2, onAllNodesWithTextCompat("Case and lid could not be sliced for P2S: it does not fit").fetchSemanticsNodes().size)
    onNodeWithContentDescription("Send Inserts 1 of 2").assertExists()

    broken = false
    press("Slice Case and lid 1 of 2 again")
    assertEquals(listOf(PrintStatus.READY, PrintStatus.FAILED, PrintStatus.READY, PrintStatus.READY), server.made.single().states)
  }

  @Test
  fun `what the server will not have sliced is the print's failure, and a server out of reach is not`() = runComposeUiTest {
    val server = FakeServer().apply { refusePackage = "color 'Black', which slot 'Body' of this job is printed in, no longer exists" }
    val services = services(server)
    openProject(services)
    makeJob()
    assertEquals("color 'Black', which slot 'Body' of this job is printed in, no longer exists", server.made.single().prints[0].message)
    press("Open job Pocket Case · Black, Gold")

    server.refusePackage = null
    onNodeWithText("Re-slice").performClick()
    waitForIdle()
    assertEquals(listOf(PrintStatus.READY, PrintStatus.READY), server.made.single().states)
    // Everything is sliced anew when asked, whatever is on disk.
    assertEquals(2, slices.size)
    onNodeWithText("Re-slice").performClick()
    waitForIdle()
    assertEquals(4, slices.size)

    server.jobsFail = { java.net.ConnectException("the server is off") }
    onNodeWithText("Reload").performClick()
    waitForIdle()
    onNodeWithText("The jobs could not be read: the server is off").assertExists()
    server.jobsFail = null
    mainClock.advanceTimeBy(16_000)
    waitForIdle()
    onNodeWithText("The jobs could not be read: the server is off").assertDoesNotExist()
  }

  @Test
  fun `the jobs screen has what waits first, finds jobs, and sends from there`() = runDesktopComposeUiTest(1280, 820) {
    val server = workshop()
    val sent = Sent()
    val services = services(server, sent, presets = printers())
    startConnected(services)
    press("Jobs")
    onNodeWithText("No jobs. Make one with New job, here or on a project's page.").assertExists()
    fun make(name: String, order: String?, quantity: Int = 1) {
      onNodeWithText("New job").performClick()
      waitForIdle()
      press("New job of Pocket Case")
      onNodeWithContentDescription("Job name").performTextClearance()
      onNodeWithContentDescription("Job name").performTextInput(name)
      order?.let { onNodeWithContentDescription("Order reference").performTextInput(it) }
      repeat(quantity - 1) { press("Quantity: one more") }
      waitForIdle()
      onNodeWithText("Create job").performClick()
      waitForIdle()
    }
    make("Ready one", "1184")
    make("Printing one", "1182", quantity = 3)
    make("Over", null)
    make("Elsewhere", "1190")
    make("Stopped", "1179")
    val (ready, printing, over, elsewhere, stopped) = server.made.toList()
    printing.prints.forEachIndexed { at, print -> server.change(printing.id, print.id) { if (at < 2) it.copy(status = PrintStatus.DONE, finishedAtEpochMillis = services.now()) else if (at == 2) it.copy(status = PrintStatus.PRINTING, progress = 42, startedAtEpochMillis = services.now()) else it.copy(status = PrintStatus.SENT) } }
    over.prints.forEach { server.savePrintStatus(over.id, it.id, PrintStatus.DONE) }
    elsewhere.prints.forEach { print -> server.change(elsewhere.id, print.id) { it.copy(id = "other-${it.id}", code = "${it.code}9", status = PrintStatus.SLICING, slice = null) } }
    server.change(stopped.id, stopped.prints[1].id) { it.copy(status = PrintStatus.ATTENTION, message = "stopped on the printer at 61%") }
    // Nothing tells the app yet, so it asks by itself every fifteen seconds.
    mainClock.advanceTimeBy(16_000)
    waitForIdle()

    onNodeWithText("WAITING FOR YOU · 2").assertExists()
    onNodeWithText("ON THE MACHINES · 1").assertExists()
    onNodeWithText("SLICING · 1").assertExists()
    onNodeWithText("2 waiting").assertExists()
    onNodeWithText("Active 4").assertExists()
    onNodeWithText("4 active jobs · 12 prints").assertExists()
    onNodeWithText("Inserts: stopped on the printer at 61% · 1 ready").assertExists()
    onNodeWithText("Printing 42%").assertExists()
    press("Show the prints of Ready one")
    press("Show the prints of Elsewhere")
    onNodeWithContentDescription("Slice Inserts here").assertExists()
    shot("10-jobs")

    press("Send Case and lid")
    onNodeWithText("Before you send Case and lid").assertExists()
    onNodeWithText("This print is for Bench P2S. Choose it in Bambu Connect.").assertExists()
    onNodeWithText("Tick all").performClick()
    waitForIdle()
    handOffs().onLast().performClick()
    waitForIdle()
    assertEquals(listOf(PrintStatus.SENT, PrintStatus.READY), server.made[0].states)
    assertEquals(listOf("Pocket Case - Case and lid PD-TEST1-1.gcode.3mf"), sent.files.map { it.name })

    // Found by order or by a print's code; and those that are over are behind the other tab.
    fun find(words: String) {
      onNodeWithContentDescription("Find a job").performTextClearance()
      onNodeWithContentDescription("Find a job").performTextInput(words)
      waitForIdle()
    }
    find("1182")
    onNodeWithContentDescription("Open job Printing one").assertExists()
    onNodeWithContentDescription("Open job Ready one").assertDoesNotExist()
    find("pd-test5-2")
    onNodeWithContentDescription("Open job Stopped").assertExists()
    onNodeWithContentDescription("Open job Printing one").assertDoesNotExist()
    find("nothing like it")
    onNodeWithText("No job matches.").assertExists()
    onNodeWithContentDescription("Find a job").performTextClearance()
    onNodeWithText("Done 1").performClick()
    waitForIdle()
    press("Open job Over")
    // Back from the job, the screen is as it was left.
    services.commands.tryEmit(Command.Back)
    waitForIdle()
    onNodeWithContentDescription("Open job Over").assertExists()
  }

  @Test
  fun `a job's page sets a status by hand, moves a print to another printer, and edits its details`() = runDesktopComposeUiTest(1440, 900) {
    val server = workshop()
    openProject(services(server, presets = printers()))
    onNodeWithText("New job").performClick()
    waitForIdle()
    press("Quantity: one more")
    onNodeWithText("Create job").performClick()
    waitForIdle()
    press("Open job Pocket Case · Black, Gold")
    onNodeWithText("0 of 4 prints done · 4 ready to send").assertExists()
    val first = slices.size

    // The same printer's other machine would need no slice; another printer does.
    press("Machine for Case and lid 2 of 2")
    onAllNodesWithTextCompat("Left P1S").onLast().performClick()
    waitForIdle()
    assertEquals("m1", server.made.single().prints[1].machineId)
    assertEquals(first + 1, slices.size)
    assertEquals("Case and lid for P1S", slices.last())
    press("Machine for Case and lid 2 of 2")
    onAllNodesWithTextCompat("Right P1S").onLast().performClick()
    waitForIdle()
    assertEquals("m2", server.made.single().prints[1].machineId)
    assertEquals(PrintStatus.READY, server.made.single().prints[1].status)
    assertEquals(first + 1, slices.size)

    press("Status of Case and lid 1 of 2")
    onAllNodesWithTextCompat("Done").onLast().performClick()
    waitForIdle()
    assertEquals(PrintStatus.DONE, server.made.single().prints[0].status)
    server.change("job1", "job1-3") { it.copy(status = PrintStatus.PRINTING, progress = 42) }
    onNodeWithText("Reload").performClick()
    waitForIdle()
    onNodeWithText("1 of 4 prints done · 1 printing · 2 ready to send").assertExists()
    Thread.sleep(300)
    waitForIdle()
    shot("11-job")

    onNodeWithText("Edit").performClick()
    waitForIdle()
    onNodeWithContentDescription("Order reference").performTextInput("1182")
    onNodeWithText("Save").performClick()
    waitForIdle()
    assertEquals("1182", server.made.single().orderRef)
    press("Rename Pocket Case · Black, Gold")
    onNodeWithContentDescription("Job name").performTextClearance()
    onNodeWithContentDescription("Job name").performTextInput("For the fair")
    onNodeWithText("Save").performClick()
    waitForIdle()
    assertEquals("For the fair" to "1182", server.made.single().let { it.name to it.orderRef })

    onNodeWithText("Mark done").performClick()
    waitForIdle()
    assertEquals(List(4) { PrintStatus.DONE }, server.made.single().states)
    onNodeWithText("Mark done").assertIsNotEnabled()
  }

  @Test
  fun `a job is duplicated into a new one, and deleted with its files after a second press`() = runComposeUiTest {
    val server = FakeServer()
    val services = services(server)
    openProject(services)
    onNodeWithText("New job").performClick()
    waitForIdle()
    press("Print Inserts")
    press("Quantity: one more")
    onNodeWithContentDescription("Order reference").performTextInput("1184")
    onNodeWithText("Create job").performClick()
    waitForIdle()
    press("Open job Pocket Case · Black, Gold")
    onNodeWithText("Duplicate").performClick()
    waitForIdle()
    onNodeWithContentDescription("Order reference").assertTextEquals("1184")
    onNodeWithContentDescription("Quantity: 2").assertExists()
    onNodeWithText("Create job").performClick()
    waitForIdle()
    // The same in everything but who it is, and it is the one now open.
    assertEquals(server.asked[0].plates, server.asked[1].plates)
    assertEquals(server.asked[0].name, server.asked[1].name)
    onNodeWithText("PD-TEST2").assertExists()

    val files = server.made[1].prints.map { assertNotNull(services.jobs.local(it)).file }
    assertTrue(files.all { it.isFile })
    onNodeWithText("Delete").performClick()
    waitForIdle()
    assertEquals(2, server.made.size)
    onNodeWithText("Really delete?").performClick()
    waitForIdle()
    assertEquals(listOf("job1"), server.made.map { it.id })
    assertTrue(files.none { it.exists() })
    // Back where the first was opened from, with that one still there.
    onNodeWithText("JOBS · 1").assertExists()
    assertTrue(server.made[0].prints.all { services.jobs.local(it) != null })
  }

  @Test
  fun `a plate only the server sliced before is estimated from that, and said to be`() = runDesktopComposeUiTest(1280, 820) {
    val server = workshop()
    val at = java.time.ZonedDateTime.of(2020, 3, 4, 15, 40, 0, 0, java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    fun knows(vararg plates: String) { server.estimate = { request -> if (request.choices.isNotEmpty() || request.adjustments.isNotEmpty()) emptyList() else request.plates.filter { it.plate in plates }.map { PlateEstimate(it.plate, it.printerId, 3600, 20.0, at) } } }
    openProject(services(server, presets = printers()))
    // One plate alone is no answer for the job.
    knows("Case and lid")
    onNodeWithText("New job").performClick()
    waitForIdle()
    onNodeWithText("Time and weight are known once it is sliced.").assertExists()
    onNodeWithText("Close").performClick()
    waitForIdle()

    knows("Case and lid", "Inserts")
    onNodeWithText("New job").performClick()
    waitForIdle()
    onNode(androidx.compose.ui.test.hasText("2h 00m · 40.0 g in all, as the server sliced it before, ", substring = true)).performScrollTo()
    Thread.sleep(300)
    waitForIdle()
    shot("49-new-job-estimate")
    assertEquals(setOf("Case and lid", "Inserts"), server.estimated.last().plates.map { it.plate }.toSet())
    onNodeWithText("Create job").performClick()
    waitForIdle()

    // What was sliced here goes before it, and then the server is not asked.
    server.estimated.clear()
    onNodeWithText("New job").performClick()
    waitForIdle()
    onNodeWithText("4h 18m · 286.5 g in all, as sliced before.").assertExists()
    assertEquals(emptyList(), server.estimated)
  }

  private val routing = "Route layer starts around walls"

  @Test
  fun `layer starts are routed around walls unless the job has that off, which a duplicate keeps`() = runDesktopComposeUiTest(1280, 820) {
    val server = workshop().apply { avoidsWalls = true }
    openProject(services(server, presets = printers()))
    makeJob()
    assertEquals(emptyMap(), server.asked.single().adjustments)
    assertTrue(server.given.isNotEmpty() && server.given.all { it.adjustments.single().outcome == AdjustmentOutcome.APPLIED })

    onNodeWithText("New job").performClick()
    waitForIdle()
    onNodeWithText("1 adjustment on").assertExists()
    onNodeWithText("Adjusted: route layer starts around walls").assertExists()
    // As it was made before, so its numbers are known. Set otherwise, they are not.
    onNodeWithText("4h 18m · 286.5 g in all, as sliced before.").assertExists()
    onNodeWithContentDescription(routing).assertDoesNotExist()
    press("Show slicing adjustments")
    onNodeWithContentDescription(routing).performScrollTo().assertIsOn()
    Thread.sleep(300)
    waitForIdle()
    shot("45-new-job-slicing")
    press(routing)
    onNodeWithContentDescription(routing).assertIsOff()
    onNodeWithText("No adjustments").assertExists()
    onNodeWithText("Adjusted: route layer starts around walls").assertDoesNotExist()
    onNodeWithText("Time and weight are known once it is sliced.").assertExists()
    server.given.clear()
    onNodeWithContentDescription("Job name").performTextClearance()
    onNodeWithContentDescription("Job name").performTextInput("As the presets have it")
    onNodeWithText("Create job").performClick()
    waitForIdle()
    val off = mapOf("route-layer-starts" to AdjustmentValue.OFF)
    assertEquals(off, server.asked.last().adjustments)
    assertTrue(server.given.isNotEmpty() && server.given.all { it.adjustments.single().let { each -> each.outcome == AdjustmentOutcome.OFF && each.machineSettings.isEmpty() } })

    press("Open job As the presets have it")
    onNode(androidx.compose.ui.test.hasText(routing) and androidx.compose.ui.test.hasText("Off")).performScrollTo()
    Thread.sleep(300)
    waitForIdle()
    shot("46-job-slicing-off")
    onNodeWithText("Duplicate").performClick()
    waitForIdle()
    onNodeWithText("No adjustments").assertExists()
    onNodeWithText("Create job").performClick()
    waitForIdle()
    assertEquals(off, server.asked.last().adjustments)
  }

  @Test
  fun `an adjustment that does nothing for the recipe is shown as such, and cannot be ticked`() = runDesktopComposeUiTest(1280, 820) {
    val server = workshop()
    openProject(services(server, presets = printers()))
    onNodeWithText("New job").performClick()
    waitForIdle()
    onNodeWithText("No adjustments").assertExists()
    press("Show slicing adjustments")
    onNodeWithContentDescription(routing).performScrollTo().assertIsOff().assertIsNotEnabled()
    onNode(hasContentDescription(routing) and androidx.compose.ui.test.hasText("Avoid crossing walls is off in this recipe.")).assertExists()
    Thread.sleep(300)
    waitForIdle()
    shot("45-new-job-slicing-not-applicable")
    onNodeWithText("Create job").performClick()
    waitForIdle()
    assertEquals(emptyMap(), server.asked.single().adjustments)
    press("Open job Pocket Case · Black, Gold")
    onNode(androidx.compose.ui.test.hasText(routing) and androidx.compose.ui.test.hasText("Avoid crossing walls is off in this recipe")).performScrollTo()
    Thread.sleep(300)
    waitForIdle()
    shot("46-job-slicing-not-applicable")
  }

  @Test
  fun `a plate goes by its recipe's slicer unless the job says another, which a duplicate keeps`() = runDesktopComposeUiTest(1280, 820) {
    val server = workshop().apply { avoidsWalls = true; project = project.copy(jobRecipes = mapOf("Case and lid" to "r1", "Inserts" to "r2")) }
    server.recipes = listOf(Recipe("r1", "Case"), Recipe("r2", "TPU insert", engine = SlicerId.ORCA))
    openProject(services(server, presets = printers()))
    onNodeWithText("New job").performClick()
    waitForIdle()
    onNodeWithText("Bambu Studio and OrcaSlicer ·").assertExists()
    press("Show slicing adjustments")
    onNode(hasContentDescription("Slicer for Inserts") and androidx.compose.ui.test.hasText("As the recipe says (OrcaSlicer)", substring = true)).performScrollTo()
    // The fake's Orca printer preset does not have what the adjustment sets, so there it changes both plates.
    onNodeWithContentDescription(routing).performScrollTo().assertIsOn()
    Thread.sleep(300)
    waitForIdle()
    shot("47-new-job-slicer-per-plate")
    press("Slicer for Case and lid")
    onAllNodes(androidx.compose.ui.test.hasText("OrcaSlicer")).onLast().performClick()
    waitForIdle()
    onNodeWithText("OrcaSlicer ·").assertExists()
    assertEquals(mapOf("Case and lid" to SlicerId.ORCA), server.resolved!!.engines)
    onNodeWithText("Create job").performClick()
    waitForIdle()
    assertEquals(mapOf("Case and lid" to SlicerId.ORCA), server.asked.single().engines)
    assertTrue(server.given.isNotEmpty() && server.given.all { it.engine == SlicerId.ORCA })

    press("Open job ${server.made.single().name}")
    assertEquals(2, onAllNodes(androidx.compose.ui.test.hasText("1 copy · sliced for P2S · OrcaSlicer")).fetchSemanticsNodes().size)
    // What was done, and not what is so with Orca as a rule.
    onNode(androidx.compose.ui.test.hasText(routing) and androidx.compose.ui.test.hasText("Applied")).performScrollTo()
    onNodeWithText("Not needed", substring = true).assertDoesNotExist()
    onNodeWithText("On by default", substring = true).assertDoesNotExist()
    Thread.sleep(300)
    waitForIdle()
    shot("48-job-slicers")
    onNodeWithText("Duplicate").performClick()
    waitForIdle()
    onNodeWithText("Create job").performClick()
    waitForIdle()
    // The insert's is the recipe's own, so only the other is kept apart from it.
    assertEquals(mapOf("Case and lid" to SlicerId.ORCA), server.asked.last().engines)
  }

  @Test
  fun `a job that the chosen slicer lacks presets for is not created, and says what is missing`() = runDesktopComposeUiTest(1280, 820) {
    val server = workshop().apply { orcaLacks = "P2S has no OrcaSlicer machine preset" }
    openProject(services(server, presets = printers()))
    onNodeWithText("New job").performClick()
    waitForIdle()
    press("Show slicing adjustments")
    onNodeWithContentDescription("Slicer for Inserts").performScrollTo().performClick()
    waitForIdle()
    onAllNodes(androidx.compose.ui.test.hasText("OrcaSlicer")).onLast().performClick()
    waitForIdle()
    onNodeWithText("Some plates cannot be sliced yet.").assertExists()
    onNode(androidx.compose.ui.test.hasText("P2S has no OrcaSlicer machine preset", substring = true)).assertExists()
    onNode(androidx.compose.ui.test.hasText("Printer presets are chosen under Presets", substring = true)).assertExists()
    onNodeWithText("Create job").assertIsNotEnabled()
    Thread.sleep(300)
    waitForIdle()
    shot("47-new-job-slicer-lacks")
  }

  private val bothSlicers = Slicing(enabled = true, concurrency = 1, engines = listOf(ServerSlicer(SlicerId.BAMBU, "2.9.2"), ServerSlicer(SlicerId.ORCA, "2.5.5")))

  /** Has the app read a job again, as the live connection would have it. */
  private fun ComposeUiTest.hear(services: Services, job: String) {
    kotlinx.coroutines.runBlocking { services.jobs.changed(job) }
    waitForIdle()
  }

  @Test
  fun `the server slices a job, and its file is fetched once when it is sent`() = runDesktopComposeUiTest(1440, 900) {
    val server = FakeServer().apply { slicing = bothSlicers }
    val sent = Sent()
    val services = services(server, sent)
    openProject(services)
    onNodeWithText("New job").performClick()
    waitForIdle()
    press("Quantity: one more")
    onNodeWithText("Create job").performClick()
    waitForIdle()
    assertEquals(listOf(SliceOn.SERVER), server.asked.map { it.sliceOn })
    assertEquals(List(4) { PrintStatus.SLICING }, server.made.single().states)
    assertEquals(emptyList(), slices)
    press("Open job Pocket Case · Black, Gold")
    assertEquals(4, onAllNodesWithTextCompat("Slicing on the server").fetchSemanticsNodes().size)
    onNodeWithContentDescription("Slice Inserts 1 of 2 here").assertDoesNotExist()
    shot("48-slicing-on-the-server")

    server.finish("job1", "Inserts")
    hear(services, "job1")
    assertEquals(emptyList(), server.fetched)
    // One that did not come whole is not kept, and can be asked for again.
    server.cutShort = true
    press("Send Inserts 1 of 2")
    onNodeWithText("The sliced file of Inserts did not arrive whole. Try again.").assertExists()
    server.cutShort = false
    press("Send Inserts 1 of 2")
    shot("49-send-from-the-server")
    onNodeWithText("Tick all").performClick()
    waitForIdle()
    onNodeWithText("Open in Bambu Connect").performClick()
    waitForIdle()
    assertEquals(listOf("gcode of Inserts"), sent.files.map { it.readText() })
    assertEquals("Pocket Case - Inserts PD-TEST1-3.gcode.3mf", sent.files.single().name)
    assertEquals(PrintStatus.SENT, server.made.single().prints[2].status)
    // The other copy takes it from the first.
    press("Send Inserts 2 of 2")
    onNodeWithText("Tick all").performClick()
    waitForIdle()
    onNodeWithText("Open in Bambu Connect").performClick()
    waitForIdle()
    assertEquals(listOf("job1-3", "job1-3"), server.fetched)
    assertEquals("Pocket Case - Inserts PD-TEST1-4.gcode.3mf", sent.files.last().name)
    assertEquals(emptyList(), slices)
  }

  @Test
  fun `a print the server could not slice can be tried there again, sliced here, or taken at its lower weight`() = runDesktopComposeUiTest(1440, 900) {
    val server = FakeServer().apply { slicing = bothSlicers }
    val services = services(server)
    openProject(services)
    makeJob()
    press("Open job Pocket Case · Black, Gold")
    server.change("job1", "job1-1") { it.copy(status = PrintStatus.FAILED, message = "The system stopped the slicer, most likely because the server has too little memory for this plate") }
    server.change("job1", "job1-2") { it.copy(status = PrintStatus.FAILED, tooLight = true, message = "Inserts was sliced for P2S at 12 g, where an earlier slice with the same presets took 140 g. Something is probably missing from it. If it is right, accept the lower weight.") }
    hear(services, "job1")
    shot("50-the-server-could-not")
    onNodeWithContentDescription("Slice Inserts on the server again").assertDoesNotExist()
    press("Accept the lower weight of Inserts")
    press("Slice Case and lid on the server again")
    assertEquals(listOf("job1-2 on SERVER at any weight", "job1-1 on SERVER"), server.resliced)
    assertEquals(emptyList(), slices)

    server.change("job1", "job1-1") { it.copy(status = PrintStatus.FAILED, message = "It is out of sorts") }
    hear(services, "job1")
    press("Slice Case and lid here")
    assertEquals(listOf("Case and lid for P2S"), slices)
    val print = server.made.single().prints[0]
    assertEquals(listOf(PrintStatus.READY, SliceOn.DESKTOP, "Bench Mac"), listOf(print.status, print.sliceOn, print.slice?.slicedOn))
    // Its file goes to the server, for other computers.
    assertEquals(listOf("job1-1"), server.uploaded)
    assertNotNull(print.slice?.file)
    onNodeWithContentDescription("Send Case and lid").assertExists()
  }

  @Test
  fun `while the server cannot slice, a whole job is sliced here with one press, and a re-slice stays here`() = runDesktopComposeUiTest(1440, 900) {
    val server = FakeServer().apply { slicing = bothSlicers.copy(enabled = false) }
    val services = services(server)
    openProject(services)
    makeJob()
    for (print in server.made.single().prints) server.change("job1", print.id) { it.copy(status = PrintStatus.FAILED, message = "Slicing on the server is switched off.") }
    press("Open job Pocket Case · Black, Gold")
    hear(services, "job1")
    onNodeWithContentDescription("Slice Inserts on the server again").assertDoesNotExist()
    shot("51-slice-all-here")
    onNodeWithText("Slice all here").performClick()
    waitForIdle()
    assertEquals(listOf("Case and lid for P2S", "Inserts for P2S"), slices)
    assertEquals(listOf(PrintStatus.READY, PrintStatus.READY), server.made.single().states)
    onNodeWithText("Re-slice").performClick()
    waitForIdle()
    assertEquals(4, slices.size)

    // Once it can, that is where a re-slice goes.
    server.slicing = bothSlicers
    kotlinx.coroutines.runBlocking { services.jobs.learnSlicing() }
    waitForIdle()
    onNodeWithText("Re-slice").performClick()
    waitForIdle()
    assertEquals(4, slices.size)
    assertTrue(server.made.single().prints.all { it.sliceOn == SliceOn.SERVER && it.status == PrintStatus.SLICING })
  }

  @Test
  fun `prints left over at the last quit are sliced at launch, and another computer's are only when asked`() = runComposeUiTest {
    val server = FakeServer()
    val before = services(server)
    before.session = before.open(Connection("https://printdesk.test", "pd_good"))
    // Created, and the app quit before its worker got to it.
    kotlinx.coroutines.runBlocking { before.jobs.create(CreatePrintJob("p1", "Left over", 1, listOf(PlateCopies("Inserts", listOf(CopiesOn(1, null, p2s.id)))))) }
    server.createPrintJob(CreatePrintJob("p1", "Of another", 1, listOf(PlateCopies("Inserts", listOf(CopiesOn(1, null, p2s.id))))))
    val done = server.createPrintJob(CreatePrintJob("p1", "Sliced there", 1, listOf(PlateCopies("Inserts", listOf(CopiesOn(1, null, p2s.id))))))
    server.change(done.id, done.prints[0].id) { it.copy(status = PrintStatus.READY, slice = app.printdesk.model.PrintSlice(60, 1.0, listOf(1.0), "ab", "Other Mac")) }

    openProject(services(server))
    assertEquals(listOf(PrintStatus.READY, PrintStatus.SLICING, PrintStatus.READY), server.made.map { it.prints[0].status })
    press("Open job Of another")
    onNodeWithText("Waiting for another computer").assertExists()
    press("Slice Inserts here")
    assertEquals(PrintStatus.READY, server.made[1].prints[0].status)
    onNode(hasClickLabel("Back to Pocket Case")).performClick()
    waitForIdle()
    press("Open job Sliced there")
    onNodeWithText("Sliced on another computer").assertExists()
    onNodeWithContentDescription("Send Inserts").assertDoesNotExist()
    press("Slice Inserts here")
    onNodeWithContentDescription("Send Inserts").assertExists()
    assertEquals("Bench Mac", server.made[2].prints[0].slice?.slicedOn)
  }

  @Test
  fun `how a project was looked at is there at the next launch, taken over from the queue's file, which goes`() = runComposeUiTest {
    val old = File(root, "work/queue.json").apply { parentFile.mkdirs(); writeText("""{"server":"https://printdesk.test","queue":[{"anything":1}],"choices":{"p1":{"colorway":"cw1","printers":{"Inserts":"p1s"},"picture":true}}}""") }
    val server = FakeServer()
    val services = services(server)
    openProject(services)
    assertEquals(ViewChoices(colorway = "cw1", picture = true), services.views["p1"])
    onNodeWithContentDescription("Colorway: Royal").assertIsSelected()
    onNodeWithText("JOBS · 0").assertExists()
    assertTrue(!old.exists())

    val again = services(server)
    again.open(Connection("https://printdesk.test", "pd_good"))
    assertEquals(ViewChoices(colorway = "cw1", picture = true), again.views["p1"])
    again.open(Connection("https://other.test", "pd_good"))
    assertEquals(emptyMap(), again.views.toMap())
  }

  @Test
  fun `old slices are counted and cleared, but never one that a job still going uses`() = runComposeUiTest {
    val server = FakeServer()
    val services = services(server)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    // Two earlier slices on disk, and something that is not a slice at all.
    val stale = listOf("0123456789abcdef-printer", "fedcba9876543210-printer").map { File(services.workRoot, it).apply { mkdirs(); File(this, "old.gcode.3mf").writeBytes(ByteArray(1500)) } }
    val other = File(services.workRoot, "notes").apply { mkdirs() }
    start(services)
    press("Jobs")
    onNodeWithText("2 old slices on disk, 3 KB").assertExists()
    press("Open Pocket Case")
    makeJob()
    press("Jobs")
    onNodeWithText("2 old slices on disk, 3 KB").assertExists()
    onNodeWithText("Clear old slices").performClick()
    waitForIdle()

    onNodeWithText("Cleared 2 old slices, 3 KB.").assertExists()
    assertEquals(listOf(false, false), stale.map { it.exists() })
    assertTrue(other.exists() && server.made.single().prints.all { services.jobs.local(it) != null })
    onNodeWithText("Clear old slices").assertIsNotEnabled()
  }

  @Test
  fun `the job screens keep their names and buttons in the smallest windows`() {
    for ((width, height) in listOf(1120 to 640, 1280 to 820)) runDesktopComposeUiTest(width, height) {
      val server = workshop()
      openProject(services(server, presets = printers()))
      fun whole(description: String, right: Int) {
        val at = onAllNodes(hasContentDescription(description)).onLast().fetchSemanticsNode().boundsInRoot
        assertTrue(at.width >= 48 && at.right <= right, "$description is cut at $width")
      }
      onNodeWithText("New job").performClick()
      waitForIdle()
      shot("12-new-job-$width")
      press("Quantity: one more")
      onNodeWithText("Create job").performClick()
      waitForIdle()
      shot("12-project-jobs-$width")
      press("Open job Pocket Case · Black, Gold")
      whole("Send Case and lid 1 of 2", width - 281)
      whole("Show the file of Case and lid 1 of 2", width - 281)
      shot("12-job-$width")
      press("Jobs")
      press("Show the prints of Pocket Case · Black, Gold")
      whole("Send Case and lid 1 of 2", width)
      shot("12-jobs-$width")
    }
    for ((width, height) in listOf(1120 to 640, 1280 to 820)) runDesktopComposeUiTest(width, height) {
      openMarketStock(sendingShop(), FakeLive())
      fun whole(right: Int) = onNodeWithContentDescription("Send Inserts from the server").fetchSemanticsNode().boundsInRoot.let { assertTrue(it.width >= 120 && it.right <= right, "it is cut at $width") }
      whole(width - 281)
      shot("12-send-job-$width")
      press("Jobs")
      press("Show the prints of Market stock")
      whole(width)
      shot("12-send-jobs-$width")
    }
  }

  @Test
  fun `a computer's name does not give away whose it is`() {
    assertEquals("MacBook Pro", computerName("Sams-MacBook-Pro.local", "sam"))
    assertEquals("Mac mini", computerName("Sams-Mac-mini.local", "sam"))
    assertEquals("workbench", computerName("workbench.local", "sam"))
    assertEquals("a Mac", computerName("sam.local", "sam"))
    assertEquals("a Mac", computerName("", ""))
  }

  private fun ComposeUiTest.awaitText(text: String) = waitUntil(timeoutMillis = 5_000) { onAllNodesWithTextCompat(text).fetchSemanticsNodes().isNotEmpty() }

  private val noModel = "The server sent no model for this plate. If it has not been updated since models were added, update it."
  private val turning = "Drag to turn · scroll to zoom · 24 triangles"

  /** That the stage is on the flat picture, with nothing said about a model. */
  private fun ComposeUiTest.assertOnPicture() {
    onNodeWithText("Picture").assertIsSelected()
    onNodeWithContentDescription("Pocket Case in the chosen colors").assertExists()
    onNodeWithText("Reset view").assertDoesNotExist()
    onNodeWithText(noModel).assertDoesNotExist()
    onNodeWithText("Loading the model…").assertDoesNotExist()
  }

  @Test
  fun `the project page opens on a job's model, asked for once, and another job's is a press away`() = runComposeUiTest {
    val server = FakeServer()
    openProject(services(server))

    awaitText(turning)
    onNodeWithText("3D").assertIsSelected()
    onNodeWithContentDescription("Model of Case and lid, drag to turn").assertExists()
    assertEquals(listOf("j1"), server.meshed)
    // The drawing is made off this thread.
    Thread.sleep(300)
    waitForIdle()
    shot("31-project-3d-default")
    // Turning it by hand, then putting it back.
    onNodeWithContentDescription("Model of Case and lid, drag to turn").performMouseInput { moveTo(center); press(); moveBy(Offset(60f, -30f)); release() }
    waitForIdle()
    Thread.sleep(300)
    waitForIdle()
    shot("20-model")
    onNodeWithText("Reset view").performClick()

    // The other job's model is a press away.
    onAllNodesWithTextCompat("Inserts")[0].performClick()
    waitUntil(timeoutMillis = 5_000) { onAllNodes(hasContentDescription("Model of Inserts, drag to turn")).fetchSemanticsNodes().isNotEmpty() }
    assertEquals(listOf("j1", "j2"), server.meshed)
  }

  @Test
  fun `choosing the picture holds for the project, until the model is chosen again`() = runComposeUiTest {
    val server = FakeServer()
    val services = services(server)
    openProject(services)
    awaitText(turning)

    onNodeWithText("Picture").performClick()
    waitForIdle()
    assertOnPicture()
    onNodeWithContentDescription("Jobs").performClick()
    waitForIdle()
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    assertOnPicture()
    assertEquals(listOf("j1"), server.meshed)
    assertEquals(ViewChoices(picture = true), services.views["p1"])
    // And at the next launch.
    services.keep()
    assertEquals(ViewChoices(picture = true), services.viewStore.load("https://printdesk.test")["p1"])

    onNodeWithText("3D").performClick()
    awaitText(turning)
    assertEquals(ViewChoices(), services.views["p1"])

    // Chosen by hand, it stays and says why there is nothing on it.
    onNodeWithText("Picture").performClick()
    server.models = false
    onNodeWithText("3D").performClick()
    awaitText(noModel)
    onNodeWithText("3D").assertIsSelected()
  }

  @Test
  fun `with no model from the server the page shows the picture, and asks again on reload`() = runComposeUiTest {
    val server = FakeServer()
    server.models = false
    val services = services(server)
    openProject(services)

    assertOnPicture()
    assertEquals(listOf("j1"), server.meshed)
    assertEquals(ViewChoices(), services.views["p1"])

    server.models = true
    services.commands.tryEmit(Command.Reload)
    awaitText(turning)
    assertEquals(listOf("j1", "j1"), server.meshed)
  }

  @Test
  fun `a model that cannot be fetched leaves the picture, with no error`() = runComposeUiTest {
    val server = FakeServer()
    server.meshFails = "the mesh broke"
    openProject(services(server))

    assertOnPicture()
    onNodeWithText("the mesh broke").assertDoesNotExist()
    assertEquals(listOf("j1"), server.meshed)
    // Asked for by hand, it says what went wrong.
    onNodeWithText("3D").performClick()
    awaitText("the mesh broke")
  }

  @Test
  fun `a print is sent only after each filament is ticked as loaded, and a sent one opens again at once`() = runComposeUiTest {
    val sent = Sent()
    val server = FakeServer()
    val services = services(server, sent, warnings = listOf("Purge volumes are placeholders."))
    openProject(services)
    makeJob()
    press("Open job Pocket Case · Black, Gold")

    // The second plate's parts were placed again, so its check has every kind of line.
    press("Send Inserts")
    val confirm = { handOffs().onLast() }
    onNodeWithText("Before you send Inserts").assertExists()
    onNodeWithText("Sliced for P2S · 25m · 143.3 g").assertExists()
    onNodeWithText("Purge volumes are placeholders.").assertExists()
    onNodeWithText("Parts were placed again to fit this printer.").assertExists()
    onNodeWithText("Which printer it goes to is chosen in Bambu Connect.").assertExists()
    onNodeWithContentDescription("Not loaded: 1, Black").assertExists()
    onNodeWithContentDescription("Not loaded: 2, Gold").assertExists()
    confirm().assertIsNotEnabled()

    // One tick is not enough; both are, and taking one back is not again.
    press("Not loaded: 1, Black")
    onNodeWithContentDescription("Loaded: 1, Black").assertIsSelected()
    confirm().assertIsNotEnabled()
    shot("21-preflight")
    press("Not loaded: 2, Gold")
    confirm().assertIsEnabled()
    press("Loaded: 1, Black")
    confirm().assertIsNotEnabled()

    // Cancelling sends nothing, and the ticks are gone the next time.
    onNodeWithText("Cancel").performClick()
    waitForIdle()
    onNodeWithText("Before you send Inserts").assertDoesNotExist()
    assertEquals(emptyList(), sent.jobs)
    press("Send Inserts")
    onNodeWithContentDescription("Not loaded: 1, Black").assertExists()
    onNodeWithText("Tick all").performClick()
    waitForIdle()
    confirm().performClick()
    waitForIdle()
    onNodeWithText("Before you send Inserts").assertDoesNotExist()
    assertEquals(listOf("Inserts"), sent.jobs)
    assertEquals(PrintStatus.SENT, server.made.single().prints[1].status)

    // Sent once, it opens again without the check.
    press("Send Inserts again")
    assertEquals(listOf("Inserts", "Inserts"), sent.jobs)

    // A hand-off that fails leaves the print ready, and a file written over since is not sent.
    sent.fails = "it did not start"
    press("Send Case and lid")
    onNodeWithText("Tick all").performClick()
    waitForIdle()
    confirm().performClick()
    waitForIdle()
    onNodeWithText("Bambu Connect could not be opened: it did not start").assertExists()
    assertEquals(PrintStatus.READY, server.made.single().prints[0].status)
    sent.fails = null
    services.jobs.local(server.made.single().prints[0])!!.file.apply { setWritable(true); appendText("spoiled") }
    press("Send Case and lid")
    onNodeWithText("Tick all").performClick()
    waitForIdle()
    confirm().performClick()
    waitForIdle()
    assertEquals(listOf("Inserts", "Inserts"), sent.jobs)
    assertEquals(PrintStatus.READY, server.made.single().prints[0].status)
  }

  private val readAt = 1_700_000_000_000

  private fun tray(position: Int, type: String?, hex: String?, unit: Int? = 0) = Tray(unit, position, isEmpty = false, materialType = type, colorHex = hex)

  private fun state(vararg trays: Tray, activity: PrinterActivity = PrinterActivity.IDLE, progress: Int? = null, minutes: Int? = null) = PrinterState(
    activity, activity.name, progress, minutes, null, null, null, emptyList(),
    trays.filter { it.unit != null }.groupBy { it.unit!! }.map { (id, held) -> AmsUnit(id, null, null, held) }, trays.filter { it.unit == null }, readAt,
  )

  private fun read(name: String, state: PrinterState) = MachineStatus("id-$name", name, readAt, state, null)
  private fun unread(name: String, message: String) = MachineStatus("id-$name", name, readAt, null, StatusProblem(StatusProblem.Kind.UNREACHABLE, message))

  /** Makes a job of the project, which is sliced at once, and opens the check of its first print. */
  private fun ComposeUiTest.openCheck(server: FakeServer, sent: Sent = Sent(), warnings: List<String> = emptyList()) {
    val services = services(server, sent, warnings = warnings)
    openProject(services)
    makeJob()
    press("Open job Pocket Case · Black, Gold")
    press("Send Case and lid")
  }

  /** The check still asks for every tick, whatever the machine said, and then sends. */
  private fun ComposeUiTest.assertTicksDecide(sent: Sent) {
    onNodeWithContentDescription("Not loaded: 1, Black").assertExists()
    onNodeWithContentDescription("Not loaded: 2, Gold").assertExists()
    handOffs().onLast().assertIsNotEnabled()
    onNodeWithContentDescription("Not loaded: 1, Black").performClick()
    waitForIdle()
    handOffs().onLast().assertIsNotEnabled()
    onNodeWithText("Tick all").performClick()
    waitForIdle()
    handOffs().onLast().performClick()
    waitForIdle()
    assertEquals(listOf("Case and lid"), sent.jobs)
  }

  private fun ComposeUiTest.assertFit(filament: String, fit: String) =
    onNode(hasContentDescription("Not loaded: $filament") and androidx.compose.ui.test.hasText(fit)).assertExists()

  @Test
  fun `without a machine the check is as it was, with a line on adding one`() = runComposeUiTest {
    val sent = Sent()
    val server = FakeServer()
    openCheck(server, sent)
    assertEquals(listOf("printer"), server.lookedAt)
    onNodeWithText("No machine is set up for P2S; add one under Machines to see what is loaded.").assertExists()
    onNodeWithText("ON THE PRINTER").assertDoesNotExist()
    assertTicksDecide(sent)
  }

  @Test
  fun `a server from before machines adds nothing to the check`() = runComposeUiTest {
    val sent = Sent()
    openCheck(FakeServer().apply { machines = { null } }, sent)
    onNodeWithText("No machine is set up", substring = true).assertDoesNotExist()
    onNodeWithText("ON THE PRINTER").assertDoesNotExist()
    assertTicksDecide(sent)
  }

  @Test
  fun `filaments that are loaded are said to be, and where, and still have to be ticked`() = runComposeUiTest {
    val sent = Sent()
    openCheck(FakeServer().apply { machines = { listOf(read("Left", state(tray(2, "PLA", "#161616", unit = 1), tray(254, "PLA", "#C9A24A", unit = null)))) } }, sent)
    onNodeWithText("Left").assertExists()
    onNodeWithText("Idle · read at ${timeOf(readAt)}").assertExists()
    assertFit("1, Black", "Loaded · AMS 2, slot 3")
    assertFit("2, Gold", "Loaded · external spool")
    onNodeWithText("This machine is printing now.").assertDoesNotExist()
    assertTicksDecide(sent)
  }

  @Test
  fun `another color, a missing filament and an unknown one are each said, on a machine that is printing`() = runDesktopComposeUiTest(1120, 640) {
    fun filament(position: Int, slot: String, color: Color, material: String) = PackageFilament(position, slot, color, material, PresetRef("f", material, 1))
    val server = FakeServer().apply {
      filaments = listOf(
        filament(1, "Body", black, "PLA Basic"), filament(2, "Logo", gold, "PLA Basic"),
        filament(3, "Hinge", Color("c4", "Smoke", "#808080", "tpu"), "TPU 95A"),
        // A material the server no longer has: its plastic cannot be known.
        filament(4, "Trim", Color("c5", "Mystery", "#123456", "gone"), "Old stock"),
      )
      machines = { listOf(read("Left", state(tray(0, "PLA", "#161616"), tray(2, "PLA", "#E8DBB7"), activity = PrinterActivity.PRINTING, progress = 43, minutes = 75))) }
    }
    openCheck(server)
    onNodeWithText("Printing 43%, 1h 15m left · read at ${timeOf(readAt)}").assertExists()
    onNodeWithText("This machine is printing now.").assertExists()
    assertFit("1, Black", "Loaded · AMS 1, slot 1")
    assertFit("2, Gold", "Same material, different color")
    assertFit("2, Gold", "#E8DBB7 · AMS 1, slot 3")
    assertFit("3, Smoke", "Not loaded")
    assertFit("4, Mystery", "Can't tell")
    shot("23-preflight-status")

    // Nothing is held back: not by the printing, not by what is missing.
    handOffs().onLast().assertIsNotEnabled()
    onNodeWithContentDescription("Not loaded: 3, Smoke").performClick()
    waitForIdle()
    onNodeWithContentDescription("Loaded: 3, Smoke").assertIsSelected()
    onNodeWithText("Tick all").performClick()
    waitForIdle()
    handOffs().onLast().assertIsEnabled()
  }

  @Test
  fun `of two machines the one with more of the job loaded is shown first, and the other can be chosen`() = runDesktopComposeUiTest(1120, 640) {
    val server = FakeServer()
    val left = read("Workshop left", state(tray(0, "PLA", "#161616"), tray(1, "PETG", "#C9A24A")))
    val right = read("Workshop right", state(tray(0, "PLA", "#C9A24A"), tray(3, "PLA", "#161616"), activity = PrinterActivity.PRINTING, progress = 9, minutes = 240))
    server.machines = { listOf(left, right) }
    openCheck(server)
    onNodeWithText("Workshop right").assertIsSelected()
    assertFit("1, Black", "Loaded · AMS 1, slot 4")
    assertFit("2, Gold", "Loaded · AMS 1, slot 1")
    shot("24-preflight-two-machines")

    // A tick is the person's, and stays through a change of machine.
    onNodeWithContentDescription("Not loaded: 2, Gold").performClick()
    waitForIdle()
    onNodeWithText("Workshop left").performClick()
    waitForIdle()
    onNodeWithText("Workshop left").assertIsSelected()
    onNodeWithText("Idle · read at ${timeOf(readAt)}").assertExists()
    assertFit("1, Black", "Loaded · AMS 1, slot 1")
    onNode(hasContentDescription("Loaded: 2, Gold") and androidx.compose.ui.test.hasText("Same material, different color")).assertIsSelected()

    // Reading again keeps the machine being looked at, though the other still fits better.
    onNodeWithText("Refresh").performClick()
    waitForIdle()
    assertEquals(2, server.lookedAt.size)
    onNodeWithText("Workshop left").assertIsSelected()

    // Nothing is remembered: opened again, the better one is first and nothing is ticked.
    onNodeWithText("Cancel").performClick()
    waitForIdle()
    press("Send Case and lid")
    onNodeWithText("Workshop right").assertIsSelected()
    onNodeWithContentDescription("Not loaded: 2, Gold").assertExists()
  }

  @Test
  fun `a machine that cannot be read says why, and one that can is shown before it`() = runComposeUiTest {
    val sent = Sent()
    val server = FakeServer()
    val off = unread("Left", "Nothing answered at the machine's address. Is it on?")
    server.machines = { listOf(off) }
    openCheck(server, sent)
    onNodeWithText("Nothing answered at the machine's address. Is it on?").assertExists()
    onNodeWithText("Loaded · ", substring = true).assertDoesNotExist()
    onNodeWithText("Not loaded").assertDoesNotExist()
    onNodeWithText("Can't tell").assertDoesNotExist()

    server.machines = { listOf(off, read("Right", state())) }
    onNodeWithText("Refresh").performClick()
    waitForIdle()
    onNodeWithText("Right").assertIsSelected()
    // It reported no trays at all, which is not the same as having nothing loaded.
    assertFit("1, Black", "Can't tell")
    onNodeWithText("Left").performClick()
    waitForIdle()
    onNodeWithText("Nothing answered at the machine's address. Is it on?").assertExists()
    assertTicksDecide(sent)
  }

  @Test
  fun `a status call that fails is said quietly, keeps what was read before, and stops nothing`() = runComposeUiTest {
    val sent = Sent()
    val server = FakeServer().apply { machines = { throw ServerRefusal(503, "no key is set") } }
    openCheck(server, sent)
    onNodeWithText("What is loaded could not be read: no key is set").assertExists()

    server.machines = { listOf(read("Left", state(tray(0, "PLA", "#161616")))) }
    onNodeWithText("Refresh").performClick()
    waitForIdle()
    assertFit("1, Black", "Loaded · AMS 1, slot 1")

    server.machines = { throw java.net.ConnectException() }
    onNodeWithText("Refresh").performClick()
    waitForIdle()
    onNodeWithText("It could not be read again: the server did not answer").assertExists()
    assertFit("1, Black", "Loaded · AMS 1, slot 1")
    assertTicksDecide(sent)
  }

  @Test
  fun `machines that never answer hold up neither making a job, slicing it, ticking nor sending`() = runComposeUiTest {
    val sent = Sent()
    val never = CountDownLatch(1)
    val server = twoMachines().apply { kept!!.add(machine("m3", "Bench P2S", p2s)); machines = { never.await(); null } }
    // Off the test's thread, as in the real app, or the wait would hold the test up.
    val services = services(server, sent, presets = printers(), io = Dispatchers.IO)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    // Generous, as a busy build machine can be slow; it is only waited out when something is wrong.
    fun until(done: () -> Boolean) = waitUntil(timeoutMillis = 60_000) { done() }
    /** Presses what can be pressed, once it can: a press on something not enabled yet would be lost. */
    fun pressWhenReady(what: SemanticsMatcher) {
      until { onAllNodes(what and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
      onAllNodes(what and androidx.compose.ui.test.isEnabled()).onLast().performClick()
    }
    val text = { words: String -> androidx.compose.ui.test.hasText(words) }
    start(services)
    pressWhenReady(hasContentDescription("Open Pocket Case"))
    pressWhenReady(text("New job") and androidx.compose.ui.test.hasClickAction())
    pressWhenReady(text("Create job"))
    pressWhenReady(hasContentDescription("Open job Pocket Case · Black, Gold"))
    pressWhenReady(hasContentDescription("Send Case and lid"))
    until { onAllNodes(text("Reading what is loaded…")).fetchSemanticsNodes().isNotEmpty() }
    pressWhenReady(hasContentDescription("Not loaded: 1, Black"))
    pressWhenReady(hasContentDescription("Not loaded: 2, Gold"))
    pressWhenReady(text("Open in Bambu Connect"))
    until { sent.jobs.toList() == listOf("Case and lid") }
    never.countDown()
  }

  @Test
  fun `each color shows its own grams in the check, whatever order the package lists its filaments in`() = runComposeUiTest {
    // The stand-in slicer uses 140.19 g of the filament listed first, here the gold in position 2.
    openCheck(FakeServer(logoFirst = true))
    onNode(hasContentDescription("Not loaded: 2, Gold") and androidx.compose.ui.test.hasText("140.2 g")).assertExists()
    onNode(hasContentDescription("Not loaded: 1, Black") and androidx.compose.ui.test.hasText("3.1 g")).assertExists()
  }

  /** Puts the cursor at the end of the project's name and types over all of it. */
  private fun ComposeUiTest.typeName(name: String) {
    onNodeWithContentDescription("Project name").performTextClearance()
    onNodeWithContentDescription("Project name").performTextInput(name)
    waitForIdle()
  }

  @Test
  fun `renaming from the project page renames the title, the sidebar and the list`() = runComposeUiTest {
    val server = FakeServer()
    val services = services(server)
    openProject(services)
    shot("32-project-rename-pencil")
    press("Rename Pocket Case")
    typeName("  Travel Case ")
    shot("32-project-rename")
    onNodeWithContentDescription("Project name").performKeyInput { pressKey(Key.Enter) }
    waitForIdle()

    assertEquals(listOf("Travel Case"), server.renames)
    onNodeWithContentDescription("Project name").assertDoesNotExist()
    onNodeWithContentDescription("Rename Travel Case").assertExists()
    onNodeWithContentDescription("Open Travel Case").assertExists()

    // Configure has the same pencil, and Save does what Return does.
    onNodeWithText("Configure").performClick()
    press("Rename Travel Case")
    typeName("Trip Case")
    onNodeWithText("Save").performClick()
    waitForIdle()
    onNodeWithContentDescription("Open Trip Case").assertExists()

    onNode(hasClickLabel("Back to Projects")).performClick()
    waitForIdle()
    // The list's row, and the sidebar's.
    onAllNodesWithTextCompat("Trip Case").assertCountEquals(2)
    assertEquals(listOf("Trip Case"), services.recent.map { it.name })
  }

  @Test
  fun `a name the server refuses is said beside the field, and the project keeps its own`() = runComposeUiTest {
    val server = FakeServer()
    openProject(services(server))

    press("Rename Pocket Case")
    typeName("pro case")
    onNodeWithText("Save").performClick()
    waitForIdle()

    onNodeWithText("there is already a project named 'Pro Case'").assertExists()
    onNodeWithContentDescription("Project name").assertExists()
    onNodeWithContentDescription("Open Pocket Case").assertExists()
    assertEquals("Pocket Case", server.project.name)
    shot("32-project-rename-refused")

    onNodeWithText("Cancel").performClick()
    waitForIdle()
    onNodeWithContentDescription("Rename Pocket Case").assertExists()
    onNodeWithText("there is already a project named 'Pro Case'").assertDoesNotExist()
  }

  @Test
  fun `escape leaves the name as it was, and the server is not asked`() = runComposeUiTest {
    val server = FakeServer()
    openProject(services(server))

    press("Rename Pocket Case")
    typeName("Travel Case")
    onNodeWithContentDescription("Project name").performKeyInput { pressKey(Key.Escape) }
    waitForIdle()

    onNodeWithContentDescription("Project name").assertDoesNotExist()
    onNodeWithContentDescription("Rename Pocket Case").assertExists()
    assertEquals(emptyList(), server.renames)
    // Opened again, the field has the name as it is, not what was typed before.
    press("Rename Pocket Case")
    onNodeWithContentDescription("Project name").assertTextEquals("Pocket Case")
  }

  private fun ComposeUiTest.setUp(server: FakeServer) {
    val services = services(server)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    onNodeWithText("Configure").performClick()
    waitForIdle()
  }

  @Test
  fun `set up, a recipe's slicer and its print settings there are chosen on the plate`() = runDesktopComposeUiTest(1280, 820) {
    val server = FakeServer().apply { project = project.copy(jobRecipes = mapOf("Case and lid" to "r1")); orcaLacks = "recipe 'Case' has no OrcaSlicer process preset for Workshop Box" }
    val presets = FakePresets()
    orca()().let { library ->
      presets.save(library.prepare(library.machines().first { it.name == "Box 0.4 nozzle" }))
      presets.save(library.prepare(library.forMachine("Box 0.4 nozzle")!!.process.single()))
    }
    slicer()().let { library -> presets.save(library.prepare(library.forMachine("Box 0.4 nozzle")!!.process.single())) }
    presets.printers += Printer("box", "Workshop Box", "Box", "MACHINE/Box 0.4 nozzle", mapOf(SlicerId.ORCA to "orca/MACHINE/Box 0.4 nozzle"))
    presets.printers += Printer("tower", "Tower", "Tower", "MACHINE/Tower 0.4 nozzle")
    val services = services(server, presets = presets)
    openProject(services)
    onNodeWithText("Configure").performClick()
    waitForIdle()
    press("Plate Case and lid")
    press("SLICER")
    onNodeWithText("OrcaSlicer").performClick()
    waitForIdle()
    assertEquals(SlicerId.ORCA, server.recipes.first().engine)
    onNodeWithText("Tower has no OrcaSlicer preset yet. Choose one under Presets.").assertExists()
    onNode(androidx.compose.ui.test.hasText("recipe 'Case' has no OrcaSlicer process preset for Workshop Box", substring = true)).assertExists()
    shot("15-setup-recipe-slicer")
    server.orcaLacks = null
    press("Print setting for Workshop Box")
    // Only what OrcaSlicer has for it is offered, not Bambu Studio's.
    onNodeWithText("0.20mm Standard @Box").assertDoesNotExist()
    onNodeWithText("0.20mm Quality @Box").performClick()
    waitForIdle()
    assertEquals(mapOf(SlicerId.ORCA to mapOf("box" to "orca/PROCESS/0.20mm Quality @Box")), server.recipes.first().enginePresets)
    assertEquals(SlicerId.ORCA, server.recipes.first().engine)
    onNodeWithText("Nothing: it is ready to print").assertExists()
  }

  @Test
  fun `set up, a slot is printed in a material and offers its colors, less the ones left out`() = runComposeUiTest {
    val server = FakeServer()
    setUp(server)
    // The first slot is in hand, and says what it needs. Slicing belongs to the other mode.
    onNodeWithContentDescription("Slot Body").assertIsSelected()
    assertEquals(2, onAllNodesWithTextCompat("needs a material").fetchSemanticsNodes().size)
    onNodeWithText("New job").assertDoesNotExist()
    shot("14-setup-empty")

    // A material with no colors cannot be what a slot is printed in.
    onNodeWithText("TPU 95A · 0").performClick()
    waitForIdle()
    onNodeWithText("TPU 95A has no colors yet. Add some under Materials first.").assertExists()
    assertEquals(emptyList(), server.project.options)

    onNodeWithText("PLA Basic · 3").performClick()
    waitForIdle()
    val body = server.project.options.single()
    assertEquals(ProjectOption("Body color", OptionKind.COLOR, slot = "Body", materials = listOf("mat"), defaultColor = "c1"), body)
    onNodeWithText("Offers 3 colors. Colors you add to these materials later are offered here too.").assertExists()
    onNodeWithText("3 colors").assertExists()

    // Leaving one out, and choosing another default.
    onNodeWithContentDescription("Offered: Gold").performClick()
    waitForIdle()
    onNodeWithContentDescription("Left out: Gold").assertExists()
    onNodeWithText("Offers 2 colors, with 1 left out. Colors you add to these materials later are offered here too.").assertExists()
    // The default is picked in a dialog: search narrows it, and a press takes one.
    onNodeWithContentDescription("Default color").performClick()
    waitForIdle()
    onNodeWithContentDescription("Pick Gold").assertDoesNotExist() // left out, so not offered
    onNodeWithContentDescription("Pick Black").assertIsSelected()
    onNodeWithContentDescription("Search colors").performTextInput("pla roy")
    waitForIdle()
    onNodeWithContentDescription("Pick Black").assertDoesNotExist()
    onNodeWithText("1 of 2 colors · Enter picks the first").assertExists()
    shot("15-color-picker")
    onNodeWithContentDescription("Pick Royal Purple").performClick()
    waitForIdle()
    onNodeWithContentDescription("Search colors").assertDoesNotExist()
    assertEquals(body.copy(excludedColors = listOf("c2"), defaultColor = "c3"), server.project.options.single())
    shot("15-setup-slot")

    // The default cannot be left out by accident: leaving it out moves the default on.
    onNodeWithContentDescription("Offered: Royal Purple").performClick()
    waitForIdle()
    assertEquals("c1", server.project.options.single().defaultColor)
    // And the last color offered stays.
    onNodeWithContentDescription("Offered: Black").performClick()
    waitForIdle()
    onNodeWithText("A slot has to offer at least one color.").assertExists()
    assertEquals(listOf("c2", "c3"), server.project.options.single().excludedColors)

    // Materials can also be found by search, in a picker that stays open. Taking the material
    // off there leaves the slot with no option at all.
    onNodeWithText("Find a material…").performClick()
    waitForIdle()
    onNodeWithContentDescription("Chosen: PLA Basic").assertExists()
    onNodeWithContentDescription("Search materials").performTextInput("basic")
    waitForIdle()
    onNodeWithContentDescription("Not chosen: TPU 95A").assertDoesNotExist()
    shot("15-material-picker")
    onNodeWithContentDescription("Chosen: PLA Basic").performClick()
    waitForIdle()
    onNodeWithContentDescription("Not chosen: PLA Basic").assertExists()
    assertEquals(emptyList(), server.project.options)
    onNodeWithText("Done").performClick()
    waitForIdle()
    onNodeWithContentDescription("Search materials").assertDoesNotExist()
  }

  @Test
  fun `set up, a job is given its recipe, and a choice between plates is a grid of ticks`() = runComposeUiTest {
    val server = FakeServer()
    setUp(server)
    onNodeWithContentDescription("Plate Inserts").performClick()
    waitForIdle()
    assertEquals(2, onAllNodesWithTextCompat("needs a recipe").fetchSemanticsNodes().size)
    onNodeWithContentDescription("RECIPE").performClick()
    waitForIdle()
    onNodeWithText("TPU insert").performClick()
    waitForIdle()
    assertEquals(mapOf("Inserts" to "r2"), server.project.jobRecipes)
    onNodeWithText("In every run. To print it only for some variants, add a choice between plates.").assertExists()

    // A choice: two alternatives to name, and a tick where a job prints.
    onNodeWithText("New choice").performClick()
    waitForIdle()
    onNodeWithText("Add choice").assertIsNotEnabled()
    assertEquals(2, onAllNodesWithTextCompat("prints every time").fetchSemanticsNodes().size)
    onNodeWithContentDescription("Name of the choice").performTextInput("Variant")
    onNodeWithContentDescription("Alternative 1").performTextInput("Carts")
    onNodeWithContentDescription("Alternative 2").performTextInput("Slim")
    onNodeWithContentDescription("Not ticked: Inserts for alternative 1").performScrollTo().performClick()
    waitForIdle()
    onNodeWithContentDescription("Ticked: Inserts for alternative 1").assertExists()
    assertEquals(1, onAllNodesWithTextCompat("prints every time").fetchSemanticsNodes().size)
    shot("16-setup-choice")
    onNodeWithText("Add choice").performClick()
    waitForIdle()

    val variant = ProjectOption("Variant", OptionKind.SHAPE, choices = listOf(ShapeChoice("Carts", listOf("Inserts")), ShapeChoice("Slim", emptyList())), defaultChoice = "Carts")
    assertEquals(listOf(variant), server.project.options)
    onNodeWithContentDescription("Choice Variant").assertIsSelected()
    onNodeWithText("Plate 2 · not always printed").assertExists()

    // A third alternative, made the default; and the job says which it prints for.
    onNodeWithText("Add an alternative").performClick()
    waitForIdle()
    onNodeWithContentDescription("Alternative 3").performTextInput("Deep Logo")
    // In a narrow window the third column is reached by scrolling the grid sideways.
    onNodeWithContentDescription("Not ticked: Inserts for alternative 3").performScrollTo().performClick()
    onAllNodesWithTextCompat("Default").onLast().performScrollTo().performClick()
    waitForIdle()
    onNodeWithText("Save choice").performClick()
    waitForIdle()
    assertEquals(variant.copy(choices = variant.choices + ShapeChoice("Deep Logo", listOf("Inserts")), defaultChoice = "Deep Logo"), server.project.options.single())
    onNodeWithContentDescription("Plate Inserts").performClick()
    waitForIdle()
    onNodeWithText("Only for Carts or Deep Logo, of the choice “Variant”.").assertExists()

    // Deleting it takes a second press, and the job prints every time again.
    onNodeWithText("Open Variant").performClick()
    waitForIdle()
    onNodeWithText("Delete choice").performClick()
    waitForIdle()
    onNodeWithText("Really delete Variant?").performClick()
    waitForIdle()
    assertEquals(emptyList(), server.project.options)
  }

  /** A rounded slab 60 by 40 with a hinge block on its +y side, placed on the plate by [placement]. */
  private fun hinged(placement: List<Double>, upright: Boolean = true): ObjectShape {
    fun arc(cx: Double, cy: Double, from: Int) = (0..4).map { k -> ((from + k / 4.0) * Math.PI / 2).let { FlatPoint(cx + 6 * kotlin.math.cos(it), cy + 6 * kotlin.math.sin(it)) } }
    val outline = arc(24.0, 14.0, 0) + listOf(FlatPoint(14.0, 20.0), FlatPoint(14.0, 26.0), FlatPoint(-14.0, 26.0), FlatPoint(-14.0, 20.0)) + arc(-24.0, 14.0, 1) + arc(-24.0, -14.0, 2) + arc(24.0, -14.0, 3)
    val tip = 6 * kotlin.math.sqrt(0.5)
    return ObjectShape(outline, SeamCorner.entries.map { CornerSpot(it, FlatPoint(it.x * (24 + tip), it.y * (14 + tip))) }, listOf(-30.0, -20.0, 0.0), listOf(30.0, 26.0, 8.0), placement, upright)
  }

  /** The case job with a body as designed, two clips of one name, the first a quarter turned, and one lying on its side. */
  private fun FakeServer.withObjects() {
    val straight = listOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 30.0, 20.0, 0.0)
    val turned = listOf(0.0, 1.0, 0.0, -1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 120.0, 40.0, 0.0)
    val objects = listOf(JobObject("1", "Case body", 1, hinged(straight)), JobObject("2", "Clip", 1, hinged(turned)), JobObject("3", "Clip", 2, hinged(straight, upright = false)))
    val version = project.versions.last()
    project = project.copy(versions = listOf(version.copy(jobs = version.jobs.map { if (it.id == "j1") it.copy(objects = objects) else it })))
  }

  @Test
  fun `set up, an object's seam is hidden at a corner pressed on its outline, and cleared again`() = runDesktopComposeUiTest(width = 1280, height = 860) {
    val server = FakeServer().apply { withObjects() }
    setUp(server)
    onNodeWithContentDescription("Plate Case and lid").performClick()
    waitForIdle()
    onNodeWithContentDescription("No corner for Case body").assertIsSelected()
    assertEquals(3, onAllNodesWithTextCompat("As the file has it").fetchSemanticsNodes().size)
    // One that lies on its side has no corner to press.
    onNodeWithText("It lies on its side on the plate, so none of its corners prints upright.").assertExists()
    onNodeWithContentDescription("Seam at back left of Clip (2)").assertDoesNotExist()

    onNodeWithContentDescription("Seam at back right of Case body").performClick()
    waitForIdle()
    // The clip is a quarter turned, so what is at the back right of the plate is another corner of its own.
    onNodeWithContentDescription("Seam at back right of Clip (1)").performClick()
    waitForIdle()
    assertEquals(listOf(SaveJobSeam("Case and lid", "Case body", 1, SeamCorner.HIGH_X_HIGH_Y), SaveJobSeam("Case and lid", "Clip", 1, SeamCorner.HIGH_X_LOW_Y)), server.seamsSent)
    onNodeWithContentDescription("Seam at back right of Case body").assertIsSelected()
    onNodeWithContentDescription("Seam at back right of Clip (1)").assertIsSelected()
    assertEquals(2, onAllNodesWithTextCompat("Back right").fetchSemanticsNodes().size)
    shot("33-seam-corner")

    onNodeWithContentDescription("No corner for Case body").performClick()
    waitForIdle()
    assertEquals(SaveJobSeam("Case and lid", "Case body", 1, null), server.seamsSent.last())
    onNodeWithContentDescription("No corner for Case body").assertIsSelected()
    assertEquals(listOf("Clip"), server.project.seams.map { it.objectName })

    // A refusal is shown, and nothing changes.
    server.refuseSeam = "plate 'Case and lid' has no object named 'Case body'"
    onNodeWithContentDescription("Seam at back right of Case body").performClick()
    waitForIdle()
    onNodeWithText("plate 'Case and lid' has no object named 'Case body'").assertExists()
    onNodeWithContentDescription("No corner for Case body").assertIsSelected()
  }

  @Test
  fun `set up, a corner for an object this version lacks can be cleared, and a job with no objects has no seam to set`() = runComposeUiTest {
    val server = FakeServer().apply { withObjects() }
    server.project = server.project.copy(seams = listOf(JobSeam("Case and lid", "Tray", 1, SeamCorner.LOW_X_LOW_Y)))
    setUp(server)
    onNodeWithContentDescription("Plate Inserts").performClick()
    waitForIdle()
    onNodeWithText("SEAM").assertDoesNotExist()
    onNodeWithContentDescription("Plate Case and lid").performClick()
    waitForIdle()
    onNodeWithText("A corner is chosen for Tray, which this version does not have.").assertExists()
    onNodeWithText("Clear it").performScrollTo().performClick()
    waitForIdle()
    assertEquals(emptyList(), server.project.seams)
    onNodeWithText("Clear it").assertDoesNotExist()
  }

  @Test
  fun `the model shows where the seam is hidden, and a seam that could not be moved is a warning once sliced`() = runDesktopComposeUiTest(width = 1280, height = 860) {
    val warning = "The seam of Case body was not moved to the chosen corner: no surface there faces out of the corner."
    val server = FakeServer().apply { withObjects() }
    server.project = server.project.copy(seams = listOf(JobSeam("Case and lid", "Case body", 1, SeamCorner.LOW_X_LOW_Y)))
    openProject(services(server, warnings = listOf(warning)))
    onNodeWithText("$turning · the green post is where the seam is hidden").assertExists()
    shot("33-seam-model")

    makeJob()
    press("Open job Pocket Case · Black, Gold")
    press("Send Case and lid")
    onNodeWithText(warning).assertExists()
  }

  @Test
  fun `set up, a colorway is picked from what each slot offers, and a refusal changes nothing`() = runComposeUiTest {
    val server = FakeServer()
    server.project = server.project.copy(
      options = listOf(
        ProjectOption("Body color", OptionKind.COLOR, slot = "Body", materials = listOf("mat"), excludedColors = listOf("c2"), defaultColor = "c1"),
        ProjectOption("Logo color", OptionKind.COLOR, slot = "Logo", materials = listOf("mat"), defaultColor = "c2"),
        ProjectOption("Inserts", OptionKind.SHAPE, choices = listOf(ShapeChoice("With Inserts", listOf("Inserts")), ShapeChoice("Without Inserts", emptyList())), defaultChoice = "With Inserts"),
      ),
      colorways = emptyList(),
    )
    setUp(server)
    onNodeWithText("New colorway").performClick()
    waitForIdle()
    // It starts from the defaults, and only offers what the slot does.
    onNodeWithText("Add colorway").assertIsNotEnabled()
    onNodeWithContentDescription("Colorway name").performTextInput("Royal")
    onNodeWithContentDescription("Body color").performClick()
    waitForIdle()
    onNodeWithContentDescription("Pick Black").assertIsSelected()
    onNodeWithContentDescription("Pick Gold").assertDoesNotExist()
    onNodeWithContentDescription("Pick Royal Purple").performClick()
    waitForIdle()
    // The picture follows before anything is saved.
    assertEquals(mapOf("Body color" to "c3", "Logo color" to "c2", "Inserts" to "With Inserts"), server.pictured?.choices)
    assertEquals(emptyList(), server.project.colorways)
    onNodeWithContentDescription("INSERTS").performClick()
    waitForIdle()
    onNodeWithText("Without Inserts").performClick()
    waitForIdle()
    shot("17-setup-colorway")
    onNodeWithText("Add colorway").performClick()
    waitForIdle()

    val royal = server.project.colorways.single()
    assertEquals(mapOf("Body color" to "c3", "Logo color" to "c2", "Inserts" to "Without Inserts"), royal.choices)
    // It is now the one in hand, and the one a print would use.
    onNodeWithContentDescription("Colorway Royal").assertIsSelected()
    onNodeWithText("Save colorway").assertIsNotEnabled()

    // Leaving out a color it uses is refused in the server's words, and the color stays offered.
    onNodeWithContentDescription("Slot Body").performClick()
    waitForIdle()
    onNodeWithContentDescription("Offered: Royal Purple").performClick()
    waitForIdle()
    onNodeWithText("colorway 'Royal' would no longer work: 'Body color' does not offer that color").assertExists()
    onNodeWithContentDescription("Offered: Royal Purple").assertExists()

    // Back in the print mode it is there to choose; and it is deleted after a second press.
    onNodeWithText("Print").performClick()
    waitForIdle()
    onNodeWithContentDescription("Colorway: Royal").assertIsSelected()
    onNodeWithText("Configure").performClick()
    waitForIdle()
    onNodeWithContentDescription("Colorway Royal").performClick()
    waitForIdle()
    onNodeWithText("Delete colorway").performClick()
    waitForIdle()
    assertEquals(1, server.project.colorways.size)
    onNodeWithText("Really delete Royal?").performClick()
    waitForIdle()
    assertEquals(emptyList(), server.project.colorways)
    onNodeWithContentDescription("Colorway Royal").assertDoesNotExist()
  }

  private fun ComposeUiTest.openPresets(services: Services) {
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Presets").performClick()
    waitForIdle()
  }

  /** Adds the Box printer from the list a fresh server starts with. */
  private fun ComposeUiTest.addBox() {
    onNodeWithText("Box 0.4 nozzle").performClick()
    waitForIdle()
  }

  @Test
  fun `presets start with adding a printer, which sends its preset and makes the printer`() = runComposeUiTest {
    val presets = FakePresets()
    openPresets(services(FakeServer(), presets = presets))

    onNodeWithText("Start with a printer").assertExists()
    onNodeWithText("None yet. Add one to see what goes with it.").assertExists()
    // Before any printer, the user's own presets are still offered, on the left.
    onNodeWithContentDescription("Show 3 presets of yours").assertExists()
    shot("9-presets-empty")

    addBox()

    assertEquals(listOf(Printer("printer-1", "Box 0.4 nozzle", "Box", "MACHINE/Box 0.4 nozzle")), presets.printers)
    onNodeWithText("Added Box 0.4 nozzle as a printer. Its print settings and your filaments for it are ready to review.").assertExists()
    // With a printer there, the list closes; it opens again to add another, and can be searched.
    onNodeWithContentDescription("Find a printer").assertDoesNotExist()
    onNodeWithText("+ Add a printer…").performClick()
    waitForIdle()
    onNodeWithText("Tower 0.4 nozzle").assertExists()
    onNodeWithContentDescription("Find a printer").performTextInput("nothing like this")
    waitForIdle()
    onNodeWithText("No printer preset matches.").assertExists()
    onNodeWithText("Cancel").performClick()
    waitForIdle()

    // The printer is on the left with what it owes, and opens on the filaments in use: the user's own, never the built-in list.
    onNodeWithContentDescription("Show Box 0.4 nozzle").assertExists()
    onNodeWithText("2 to send").assertExists()
    onNodeWithText("Filaments · 1").assertExists()
    onNodeWithContentDescription("Always synced: PLA tuned").assertExists()
    onNodeWithText("Will be added").assertExists()
    onNodeWithText("PETG HF @Box").assertDoesNotExist()
    // Print settings, the two readable presets of the user's; not the machine (just sent), built-in filaments or the unreadable one.
    onNodeWithText("Review 3 changes…").assertIsEnabled()
    shot("10-presets-printer-added")

    // The other kinds are a tab away and have nothing to tick.
    onNodeWithText("Print settings · 1").performClick()
    waitForIdle()
    onNodeWithContentDescription("Always synced: 0.20mm Standard @Box").assertExists()
    onNodeWithText("Machine").performClick()
    waitForIdle()
    onNodeWithContentDescription("Always synced: Box 0.4 nozzle").assertExists()
    onNodeWithText("On server").assertExists()
  }

  @Test
  fun `OrcaSlicer's presets are worked with apart, and go to the printer that is there`() = runDesktopComposeUiTest(1280, 820) {
    val presets = FakePresets()
    openPresets(services(FakeServer(), presets = presets, orca = orca()))
    onNodeWithText("Bambu Studio presets: ACME 01.00   ·   OrcaSlicer presets: ACME 02.03").assertExists()
    addBox()
    onNodeWithContentDescription("Show Box 0.4 nozzle").assertExists()

    onNodeWithText("OrcaSlicer").performClick()
    waitForIdle()
    onNodeWithText("OrcaSlicer's preset for Box 0.4 nozzle").assertExists()
    onNodeWithText("No preset yet").assertExists()
    onNodeWithText("for this model").assertExists()
    shot("11-presets-orca-waiting")
    onAllNodes(androidx.compose.ui.test.hasText("for this model")).onLast().performClick()
    waitForIdle()
    val bambu = "MACHINE/Box 0.4 nozzle"
    assertEquals(listOf(Printer("printer-1", "Box 0.4 nozzle", "Box", bambu, mapOf(SlicerId.ORCA to "orca/$bambu"))), presets.printers)
    onNodeWithText("Box 0.4 nozzle now has OrcaSlicer's preset Box 0.4 nozzle. Its print settings and your filaments for it are ready to review.").assertExists()
    onNodeWithContentDescription("Always synced: TPU soft").assertExists()
    onNodeWithContentDescription("Always synced: PLA tuned").assertDoesNotExist()
    shot("11-presets-orca")
    onNodeWithText("Review 2 changes…").performClick()
    waitForIdle()
    onNodeWithText("Send 2 presets").performClick()
    waitForIdle()
    assertEquals(setOf("Box 0.4 nozzle", "0.20mm Quality @Box", "TPU soft"), presets.presets().filter { it.flavor == "orca" }.map { it.name }.toSet())
    // Bambu Studio's are as they were: its own are still to be sent.
    onNodeWithText("Bambu Studio").performClick()
    waitForIdle()
    onNodeWithText("Review 3 changes…").assertExists()
  }

  @Test
  fun `without OrcaSlicer its side of the presets says so, and the way back is there`() = runComposeUiTest {
    openPresets(services(FakeServer()))
    onNodeWithText("Bambu Studio presets: ACME 01.00").assertExists()
    onNodeWithText("OrcaSlicer").performClick()
    waitForIdle()
    onNodeWithText("OrcaSlicer has no printer presets on this Mac yet.").assertExists()
    shot("11-presets-orca-missing")
    onNodeWithText("Bambu Studio").performClick()
    waitForIdle()
    onNodeWithText("Start with a printer").assertExists()
  }

  @Test
  fun `a material has a profile of each slicer`() = runDesktopComposeUiTest(1280, 820) {
    val presets = FakePresets()
    val library = orca()()
    presets.save(library.prepare(library.machines().first { it.name == "Box 0.4 nozzle" }))
    presets.save(library.prepare(library.custom().single()))
    presets.printers += Printer("printer-1", "Workshop Box", "Box", null, mapOf(SlicerId.ORCA to "orca/MACHINE/Box 0.4 nozzle"))
    val materials = FakeMaterials(presets)
    materials.materials += app.printdesk.model.Material("mat", "TPU 95A", "TPU", mapOf("printer-1" to "x"))
    openMaterials(services(FakeServer(), presets = presets, materials = materials))
    onNodeWithText("OrcaSlicer profiles").performClick()
    waitForIdle()
    onNode(androidx.compose.ui.test.hasText("cannot print this material from OrcaSlicer", substring = true)).assertExists()
    press("Profile for Workshop Box")
    onNodeWithText("TPU soft").performClick()
    waitForIdle()
    assertEquals(app.printdesk.model.Material("mat", "TPU 95A", "TPU", mapOf("printer-1" to "x"), mapOf(SlicerId.ORCA to mapOf("printer-1" to "orca/FILAMENT/TPU soft"))), materials.materials.single())
    shot("18-material-orca-profile")
  }

  @Test
  fun `nothing is sent before the review, which lists exactly what will go`() = runComposeUiTest {
    val presets = FakePresets()
    openPresets(services(FakeServer(), presets = presets))
    addBox()
    val before = presets.presets().map { it.name }.toSet()

    onNodeWithText("Review 3 changes…").performClick()
    waitForIdle()

    assertEquals(before, presets.presets().map { it.name }.toSet())
    onNodeWithText("3 presets will be sent to the server").assertExists()
    onNodeWithText("0.20mm Standard @Box").assertExists()
    onNodeWithText("PLA tuned").assertExists()
    onNodeWithText("Tower PLA").assertExists()
    onNodeWithText("Orphan").assertDoesNotExist()
    shot("11-presets-review")

    onNodeWithText("‹ Keep choosing").performClick()
    waitForIdle()
    assertEquals(before, presets.presets().map { it.name }.toSet())
    onNodeWithText("Review 3 changes…").assertIsEnabled()
  }

  @Test
  fun `sending takes what is always sent plus the ticked built-in filaments, and then nothing is left`() = runComposeUiTest {
    val presets = FakePresets()
    openPresets(services(FakeServer(), presets = presets))
    addBox()

    onNodeWithText("All built in · 3").performClick()
    waitForIdle()
    onNodeWithText("PETG HF @Box").performClick()
    waitForIdle()
    onNodeWithContentDescription("Ticked: PETG HF @Box").assertExists()
    onNodeWithText("Review 4 changes…").performClick()
    waitForIdle()
    onNodeWithText("Send 4 presets").performClick()
    waitForIdle()

    assertEquals(
      setOf("Box 0.4 nozzle", "0.20mm Standard @Box", "PLA tuned", "PETG HF @Box", "Tower PLA"),
      presets.presets().map { it.name }.toSet(),
    )
    onNodeWithText("Sent 4 presets.").assertExists()
    onNodeWithText("Nothing to send").assertIsNotEnabled()
    onNodeWithContentDescription("Show Box 0.4 nozzle").assertExists()
    // The ticked built-in stays ticked because the server has it; the others stay out.
    onNodeWithContentDescription("Ticked: PETG HF @Box").assertExists()
    onNodeWithContentDescription("Not ticked: PLA Basic @Box").assertExists()
    // And it now counts as in use, beside the user's own.
    onNodeWithText("In use · 2").performClick()
    waitForIdle()
    onNodeWithContentDescription("Ticked: PETG HF @Box").assertExists()
    onNodeWithContentDescription("Always synced: PLA tuned").assertExists()
    shot("12-presets-sent")

    // The preset whose parent is gone says why, and is not counted.
    onNodeWithText("1 can't be read").assertExists()
    onNodeWithContentDescription("Show 2 presets of yours").performClick()
    waitForIdle()
    onNodeWithText("Can't be read").assertExists()
    onNodeWithText("It is based on the process preset 'A preset that is gone', which Bambu Studio does not have on this computer.", substring = true).assertExists()
    shot("13-presets-others")
  }

  @Test
  fun `a preset tuned in the slicer since the last send shows what changed`() = runComposeUiTest {
    val presets = FakePresets()
    val library = slicer()
    val first = library()
    presets.save(first.prepare(first.machines().first { it.name == "Box 0.4 nozzle" }))
    presets.printers += Printer("printer-1", "Workshop Box", "Box", "MACHINE/Box 0.4 nozzle")
    presets.save(first.prepare(first.custom().first { it.name == "PLA tuned" }))
    File(root, "slicer/user/filament/PLA tuned.json").writeText("""{"name":"PLA tuned","inherits":"PLA Basic @Box","nozzle_temperature":["225"]}""")

    openPresets(services(FakeServer(), presets = presets, library = library))

    // The printer goes by the name it has on the server, with its preset's name under it.
    onNodeWithContentDescription("Show Workshop Box").assertExists()
    onNodeWithText("Changed · nozzle_temperature 215 → 225").assertExists()
    shot("14-presets-changed")
  }

  @Test
  fun `the filament search narrows the list, and a refused preset is reported without stopping the rest`() = runComposeUiTest {
    val presets = FakePresets().apply { refuse = "PLA tuned" }
    openPresets(services(FakeServer(), presets = presets))
    addBox()

    onNodeWithText("All built in · 3").performClick()
    waitForIdle()
    onNodeWithContentDescription("Find a filament").performTextInput("tpu brand")
    waitForIdle()
    onNodeWithText("Brand TPU @Box").assertExists()
    onNodeWithText("PETG HF @Box").assertDoesNotExist()

    onNodeWithText("Review 3 changes…").performClick()
    waitForIdle()
    onNodeWithText("Send 3 presets").performClick()
    waitForIdle()
    onNodeWithText("Sent 2 presets.").assertExists()
    onNodeWithText("PLA tuned was not sent: the server would not take it").assertExists()
    onNodeWithText("Review 1 change…").assertIsEnabled() // still owed
  }

  private fun ComposeUiTest.openMaterials(services: Services) {
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Materials").performClick()
    waitForIdle()
  }

  @Test
  fun `with no materials yet the catalog opens on Bambu's PLA Basic, and one press adds a whole line`() = runComposeUiTest {
    val presets = FakePresets()
    val materials = FakeMaterials(presets)
    openMaterials(services(FakeServer(), presets = presets, materials = materials))

    onNodeWithText("Add colors from the catalog").assertExists()
    onNodeWithContentDescription("Maker: Bambu Lab").assertExists()
    onNodeWithContentDescription("Line: PLA Basic").assertExists()
    onNodeWithText("Adding makes a material named Bambu PLA Basic, of type PLA.").assertExists()
    onNodeWithText("1 color of this line is left out: the catalog gives no single shade for it.").assertExists()
    onNodeWithText("Filament data from the Open Filament Database. Release 2026.12.29.").assertExists()
    onNodeWithContentDescription("Ticked: Jade White").assertExists()
    shot("15-materials-catalog")

    // Untick one, and the count follows.
    onNodeWithText("Add 3 colors").assertIsEnabled()
    onNodeWithContentDescription("Ticked: Orange").performClick()
    waitForIdle()
    onNodeWithContentDescription("Not ticked: Orange").assertExists()
    onNodeWithText("Add 2 colors").performClick()
    waitForIdle()

    assertEquals(listOf("Bambu PLA Basic" to "PLA"), materials.materials.map { it.name to it.type })
    assertEquals(listOf("Black" to "#000000", "Jade White" to "#FFFFFF"), materials.colors.map { it.name to it.hex })
    onNodeWithText("Added 2 colors to Bambu PLA Basic.").assertExists()
    // What is there now says so and cannot be added twice; the one left out can still follow.
    onNodeWithContentDescription("Already added: Black").assertExists()
    onNodeWithText("These go into your material Bambu PLA Basic, which has 2 colors of this line already.").assertExists()
    onNodeWithText("Nothing to add").assertIsNotEnabled()
    onNodeWithContentDescription("Not ticked: Orange").performClick()
    waitForIdle()
    onNodeWithText("Add 1 color").assertIsEnabled()
    shot("16-materials-catalog-added")

    // Another line of the same maker is a click away.
    onNodeWithContentDescription("Line: PLA Matte").performClick()
    waitForIdle()
    onNodeWithText("Adding makes a material named Bambu PLA Matte, of type PLA.").assertExists()
    onNodeWithContentDescription("Ticked: Charcoal").assertExists()

    // And back among the materials, the new one is there.
    onNodeWithText("‹ Materials").performClick()
    waitForIdle()
    onNodeWithContentDescription("Show Bambu PLA Basic").assertExists()
    onNodeWithText("COLORS · 2").assertExists()
  }

  @Test
  fun `makers are found by name and narrowed by kind of plastic, and a maker's lines follow`() = runComposeUiTest {
    val presets = FakePresets()
    openMaterials(services(FakeServer(), presets = presets))

    onNodeWithContentDescription("Find a maker").performTextInput("over")
    waitForIdle()
    onNodeWithContentDescription("Maker: Bambu Lab").assertDoesNotExist()
    onNodeWithContentDescription("Maker: Overture").performClick()
    waitForIdle()
    onNodeWithContentDescription("Line: Overture PETG").assertExists()
    onNodeWithText("Adding makes a material named Overture PETG, of type PETG.").assertExists()
    onNodeWithContentDescription("Ticked: Space Gray").assertExists()

    // Narrowing to PLA leaves only the maker that makes it, and its lines.
    onNodeWithContentDescription("Find a maker").performTextClearance()
    onNodeWithText("PLA").performClick()
    waitForIdle()
    onNodeWithContentDescription("Maker: Overture").assertDoesNotExist()
    onNodeWithContentDescription("Maker: Bambu Lab").assertExists()
    onNodeWithContentDescription("Line: PLA Basic").assertExists()
    shot("19-materials-catalog-narrowed")
  }

  @Test
  fun `a server that has not fetched the catalog offers to, and one from before the catalog says so`() = runComposeUiTest {
    val presets = FakePresets()
    val materials = FakeMaterials(presets).apply { fetched = false }
    openMaterials(services(FakeServer(), presets = presets, materials = materials))

    onNodeWithContentDescription("Maker: Bambu Lab").assertDoesNotExist()
    onNodeWithText("Fetch the catalog").performClick()
    waitForIdle()
    onNodeWithText("Fetched the catalog: 2 makers and 5 colors.").assertExists()
    onNodeWithContentDescription("Maker: Bambu Lab").assertExists()

    materials.hasCatalog = false
    onNodeWithText("Reload").performClick()
    waitForIdle()
    onNodeWithText("This server is older than the app and has no filament catalog yet. Update the server, then reload.").assertExists()
    // Materials still work without it.
    onNodeWithText("‹ Materials").performClick()
    waitForIdle()
    onNodeWithText("Create material").assertExists()
  }

  @Test
  fun `a material's colors are added, changed and deleted by hand, and a refusal loses nothing typed`() = runComposeUiTest {
    val presets = FakePresets()
    val materials = FakeMaterials(presets)
    materials.materials += app.printdesk.model.Material("m1", "Overture PLA Pro", "PLA")
    materials.colors += app.printdesk.model.Color("c1", "Forest Green", "#2E5D3A", "m1")
    openMaterials(services(FakeServer(), presets = presets, materials = materials))

    // With a material there, the screen opens on it.
    onNodeWithText("COLORS · 1").assertExists()
    onNodeWithText("Forest Green").assertExists()
    onNodeWithText("No printers yet. Add one under Presets, and each material can then say which profile it prints with there.").assertExists()

    onNodeWithContentDescription("New color name").performTextInput("Signal Red")
    onNodeWithContentDescription("New color shade").performTextInput("red")
    waitForIdle()
    onNodeWithText("Add color").performClick()
    waitForIdle()
    onNodeWithText("Not done: '#red' is not a color like #1B1B1D").assertExists()
    onNodeWithText("Signal Red").assertExists() // still in the field

    onNodeWithContentDescription("New color shade").performTextClearance()
    onNodeWithContentDescription("New color shade").performTextInput("c1272d") // the hash sign is optional
    waitForIdle()
    onNodeWithText("Add color").performClick()
    waitForIdle()
    assertEquals(listOf("Forest Green" to "#2E5D3A", "Signal Red" to "#C1272D"), materials.colors.map { it.name to it.hex })
    onNodeWithText("Added Signal Red.").assertExists()
    onNodeWithText("COLORS · 2").assertExists()
    shot("17-materials-colors")

    onNodeWithContentDescription("Edit Forest Green").performClick()
    waitForIdle()
    onNodeWithContentDescription("Name of Forest Green").performTextClearance()
    onNodeWithContentDescription("Name of Forest Green").performTextInput("Pine")
    waitForIdle()
    onNodeWithContentDescription("Save Forest Green").performClick()
    waitForIdle()
    assertEquals("Pine" to "#2E5D3A", materials.colors.first { it.id == "c1" }.let { it.name to it.hex })

    // Deleting takes a second press.
    onNodeWithContentDescription("Delete Pine").performClick()
    waitForIdle()
    assertEquals(2, materials.colors.size)
    onNodeWithText("Really delete?").performClick()
    waitForIdle()
    assertEquals(listOf("Signal Red"), materials.colors.map { it.name })
    onNodeWithText("Deleted Pine.").assertExists()
  }

  @Test
  fun `a new material is made by hand, and says which profile each printer prints it with`() = runComposeUiTest {
    val presets = FakePresets()
    val library = slicer()()
    presets.save(library.prepare(library.machines().first { it.name == "Box 0.4 nozzle" }))
    presets.printers += Printer("printer-1", "Workshop Box", "Box", "MACHINE/Box 0.4 nozzle")
    presets.save(library.prepare(library.custom().first { it.name == "PLA tuned" }))
    val materials = FakeMaterials(presets)
    openMaterials(services(FakeServer(), presets = presets, materials = materials))

    // With no materials the screen opens on the catalog; making one by hand is a step back.
    onNodeWithText("‹ Materials").performClick()
    waitForIdle()
    onNodeWithText("+ New material").performClick()
    waitForIdle()
    onNodeWithContentDescription("New material name").performTextInput("Overture PLA Pro")
    onNodeWithContentDescription("New material type").performTextInput("PLA")
    waitForIdle()
    onNodeWithText("Create material").performClick()
    waitForIdle()

    // The screen turns to the new material, which no printer can print yet.
    onNodeWithText("Added Overture PLA Pro.").assertExists()
    onNodeWithText("COLORS · 0").assertExists()
    onNodeWithText("no profile for Workshop Box").assertExists()
    onNodeWithContentDescription("Profile for Workshop Box").performClick()
    waitForIdle()
    onNodeWithText("PLA tuned").performClick()
    waitForIdle()

    assertEquals(mapOf("printer-1" to "FILAMENT/PLA tuned"), materials.materials.single().presets)
    onNodeWithText("no profile for Workshop Box").assertDoesNotExist()
    onNodeWithText("0 colors").assertExists()
    shot("18-materials-profile")

    // A material with nothing made of it can go, after a second press.
    onNodeWithText("Delete material").performClick()
    waitForIdle()
    onNodeWithText("Really delete?").performClick()
    waitForIdle()
    assertTrue(materials.materials.isEmpty())
  }

  /** Runs only when pointed at a real home folder: draws the screen with the slicer's real presets, sending nothing anywhere. */
  private val p1s = Printer("p1s", "P1S", "Bambu Lab P1S", "m2")
  private fun machine(id: String, name: String, printer: Printer) = Machine(id, name, printer.id, "192.0.2.10", "01P00A000000000", "ab", true)
  private fun passed(state: PrinterState) = MachineTest(true, true, true, "ab", signedIn = true, fullReport = true, state = state, problem = null, issuer = "CN=Made-up CA", issuerVerified = true, certificateCount = 2)
  private val wrongCode = MachineTest(true, true, true, "ab", signedIn = false, fullReport = false, state = null, problem = StatusProblem(StatusProblem.Kind.NOT_AUTHORIZED, "The access code was not accepted."), issuer = "CN=Made-up CA", issuerVerified = true, certificateCount = 2)
  private fun spool(position: Int, brand: String, hex: String, left: Int?, unit: Int? = 0) = Tray(unit, position, false, "PLA", hex, subBrand = brand, remainingPercent = left)

  private fun printers() = FakePresets().apply { printers += listOf(p2s, p1s) }
  private fun twoMachines() = FakeServer().apply {
    kept = mutableListOf(machine("m1", "Left P1S", p1s), machine("m2", "Right P1S", p1s))
    machines = {
      listOf(
        MachineStatus("m1", "Left P1S", readAt, state(activity = PrinterActivity.PRINTING, progress = 43, minutes = 75), null),
        MachineStatus("m2", "Right P1S", readAt, null, StatusProblem(StatusProblem.Kind.UNREACHABLE, "Nothing answered.")),
      )
    }
  }

  private fun ComposeUiTest.openProject(services: Services) {
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
  }

  /** Presses New job and creates it as the dialog has it. */
  private fun ComposeUiTest.makeJob() {
    onNodeWithText("New job").performClick()
    waitForIdle()
    onNodeWithText("Create job").performClick()
    waitForIdle()
    onNodeWithText("Create job").assertDoesNotExist()
  }

  private fun ComposeUiTest.assertMachine(name: String, words: String) =
    onNode(androidx.compose.ui.test.hasText(name) and androidx.compose.ui.test.hasText(words)).assertExists()

  private fun ComposeUiTest.press(description: String) {
    onNodeWithContentDescription(description).performClick()
    waitForIdle()
  }

  /** Everything on screen that is or could be read out: no text node may hold an access code. */
  private fun ComposeUiTest.assertNeverShown(secret: String) {
    for (root in onAllNodes(androidx.compose.ui.test.isRoot(), useUnmergedTree = true).fetchSemanticsNodes()) {
      fun look(node: androidx.compose.ui.semantics.SemanticsNode) {
        for ((key, value) in node.config) assertTrue(secret !in value.toString(), "${key.name} holds the access code")
        node.children.forEach(::look)
      }
      look(root)
    }
  }

  private fun ComposeUiTest.openMachines(server: FakeServer, presets: FakePresets = printers()) {
    val services = services(server, presets = presets)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    press("Machines")
    // Without a machine there is only setting up, and nothing to choose between.
    if (server.kept?.isNotEmpty() == true && server.statusUnavailable == null) openSetup()
  }

  private fun ComposeUiTest.openSetup() {
    onNodeWithText("Setup").performClick()
    waitForIdle()
  }

  @Test
  fun `machines are listed under their printers with their spools, and read again one at a time`() = runComposeUiTest {
    val server = twoMachines().apply {
      kept!!.add(0, machine("m3", "Bench P2S", p2s))
      states["m1"] = { MachineStatus("m1", "Left P1S", readAt, state(spool(0, "PLA Basic", "#C12E1F", 82), Tray(0, 1, isEmpty = true), tray(2, "PETG", "#1B1B1D"), spool(3, "PLA Matte", "#E8DBB7", 54)), null) }
      states["m2"] = { MachineStatus("m2", "Right P1S", readAt, null, StatusProblem(StatusProblem.Kind.UNREACHABLE, "Nothing answered at the machine's address. Is it on?")) }
      states["m3"] = {
        val spools = (0..1).flatMap { unit -> listOf(spool(0, "PLA Basic", "#0078BF", 95, unit), spool(1, "PLA Matte", "#FFFFFF", 12, unit), spool(2, "PLA Silk+", "#C9A24A", null, unit), spool(3, "Support for PLA", "#F4F4F4", 40, unit)) }
        MachineStatus("m3", "Bench P2S", readAt, state(*spools.toTypedArray(), tray(254, "TPU", "#808080", unit = null), activity = PrinterActivity.PRINTING, progress = 43, minutes = 75).copy(jobName = "Pocket Case_Inserts", nozzles = listOf(Nozzle(0, 0.4, null))), null)
      }
    }
    openMachines(server)
    assertEquals(listOf("m3", "m1", "m2"), server.statusReads)
    onNodeWithText("P2S").assertExists()
    onNodeWithText("P1S").assertExists()
    assertEquals(3, onAllNodesWithTextCompat("192.0.2.10 · 01P00…0000").fetchSemanticsNodes().size)
    onNodeWithText("Printing 43%, 1h 15m left").assertExists()
    onNodeWithText("Pocket Case_Inserts · 0.4 mm nozzle").assertExists()
    onNodeWithContentDescription("AMS 2, slot 1: PLA Basic, #0078BF, 95% left").assertExists()
    onNodeWithContentDescription("AMS 1, slot 2: Empty").assertExists()
    onNodeWithContentDescription("external spool: TPU, #808080").assertExists()
    onNodeWithText("Nothing answered at the machine's address. Is it on?").assertExists()
    assertEquals(2, onAllNodesWithTextCompat("Read at ${timeOf(readAt)}").fetchSemanticsNodes().size)
    onNodeWithText("Tried at ${timeOf(readAt)}").assertExists()
    shot("25-machines")

    server.states["m2"] = { MachineStatus("m2", "Right P1S", readAt, state(), null) }
    press("Refresh Right P1S")
    assertEquals(listOf("m3", "m1", "m2", "m2"), server.statusReads)
    onNodeWithText("Nothing answered at the machine's address. Is it on?").assertDoesNotExist()
    onNodeWithText("Reload").performClick()
    waitForIdle()
    assertEquals(7, server.statusReads.size)
  }

  @Test
  fun `a machine is added once its status is read, and its access code is never shown`() = runComposeUiTest {
    val server = FakeServer().apply { kept = mutableListOf(); tried = { wrongCode } }
    openMachines(server)
    onNodeWithText("Add machine").performClick()
    waitForIdle()
    onNodeWithText("Test").assertIsNotEnabled()
    onNodeWithContentDescription("Machine name").performTextInput("Left P1S")
    onNodeWithContentDescription("Address").performTextInput("192.0.2.10")
    onNodeWithContentDescription("Serial number").performTextInput("01P00A000000000")
    waitForIdle()
    onNodeWithText("Test").assertIsNotEnabled()
    onNodeWithContentDescription("Access code").performTextInput("12345678")
    waitForIdle()
    assertNeverShown("12345678")
    onNodeWithText("Save").assertIsNotEnabled() // which printer it is has not been said
    press("Printer")
    onNodeWithText("P1S").performClick()
    waitForIdle()

    onNodeWithText("Test").performClick()
    waitForIdle()
    onNodeWithContentDescription("Certificate matches the serial: passed").assertExists()
    onNodeWithContentDescription("Issued by a known Bambu authority: passed").assertExists()
    onNodeWithText("Issued by CN=Made-up CA. 2 certificates presented.").assertExists()
    onNodeWithContentDescription("Signed in: failed").assertExists()
    onNodeWithContentDescription("Status received: not reached").assertExists()
    onNodeWithText("The access code was not accepted.").assertExists()
    shot("26-machine-add-failed")

    // A save is refused for the same reason, and shows the same stages. Nothing typed is lost.
    onNodeWithText("Save").performClick()
    waitForIdle()
    assertEquals(emptyList(), server.kept!!.toList())
    onNodeWithContentDescription("Signed in: failed").assertExists()
    assertEquals(2, onAllNodesWithTextCompat("The access code was not accepted.").fetchSemanticsNodes().size)
    assertNeverShown("12345678")

    // What was found goes when what was tried changes.
    onNodeWithContentDescription("Access code").performTextClearance()
    onNodeWithContentDescription("Access code").performTextInput("87654321")
    waitForIdle()
    onNodeWithContentDescription("Signed in: failed").assertDoesNotExist()
    server.tried = { passed(state(spool(0, "PLA Basic", "#C12E1F", 82), spool(1, "PLA Matte", "#E8DBB7", 54), Tray(0, 2, isEmpty = true), Tray(0, 3, isEmpty = true))) }
    onNodeWithText("Test").performClick()
    waitForIdle()
    onNodeWithContentDescription("Status received: passed").assertExists()
    onNodeWithContentDescription("AMS 1, slot 1: PLA Basic, #C12E1F, 82% left").assertExists()
    assertNeverShown("87654321")
    shot("26-machine-add")

    onNodeWithText("Save").performClick()
    waitForIdle()
    onNodeWithText("Added Left P1S.").assertExists()
    assertEquals(listOf("Left P1S" to "p1s"), server.kept!!.map { it.name to it.printerId })
    assertEquals(listOf("m1"), server.statusReads)
    assertNeverShown("87654321")

    // Opened again, there is nothing of the last one.
    // With a machine there, the page opens on how it is now.
    openSetup()
    press("Edit Left P1S")
    assertNeverShown("87654321")
    onNodeWithText("Leave empty to keep the current one.").assertExists()
    onNodeWithText("Testing needs the access code.").assertExists()
  }

  @Test
  fun `a machine with an unknown issuer is added only by saying so twice`() = runComposeUiTest {
    val fingerprint = "ab".repeat(32)
    val server = FakeServer().apply { kept = mutableListOf(); unknownIssuer = fingerprint }
    openMachines(server)
    onNodeWithText("Add machine").performClick()
    waitForIdle()
    onNodeWithContentDescription("Machine name").performTextInput("New P1S")
    onNodeWithContentDescription("Address").performTextInput("192.0.2.10")
    onNodeWithContentDescription("Serial number").performTextInput("01P00A000000000")
    onNodeWithContentDescription("Access code").performTextInput("12345678")
    press("Printer")
    onNodeWithText("P1S").performClick()
    waitForIdle()

    // A test that is let past shows that the issuer was not verified.
    onNodeWithText("Test").performClick()
    waitForIdle()
    onNodeWithContentDescription("Issued by a known Bambu authority: failed").assertExists()
    onNodeWithContentDescription("Signed in: not reached").assertExists()
    onNodeWithText("Test anyway").performScrollTo().performClick()
    waitForIdle()
    onNodeWithText("Really send the access code?").performScrollTo().performClick()
    waitForIdle()
    onNodeWithContentDescription("Issued by a known Bambu authority: not verified, accepted anyway").assertExists()
    onNodeWithContentDescription("Status received: passed").assertExists()

    // Another address is another device, so what was agreed to no longer holds.
    onNodeWithContentDescription("Address").performTextClearance()
    onNodeWithContentDescription("Address").performTextInput("192.0.2.11")
    waitForIdle()
    onNodeWithText("Save").performClick()
    waitForIdle()
    onNodeWithText("Issued by CN=Somebody. 1 certificate presented.").assertExists()
    onNodeWithText(fingerprint).assertExists()
    onNodeWithText("Add anyway").performScrollTo().performClick()
    waitForIdle()
    onNodeWithText("Your access code will be sent to this unverified device.", substring = true).performScrollTo().assertExists()
    assertEquals(listOf(null, fingerprint, null), server.accepted)
    assertEquals(0, server.kept!!.size)
    shot("26-machine-unknown-issuer")
    onNodeWithText("Really send the access code?").performScrollTo().performClick()
    waitForIdle()
    assertEquals(listOf(null, fingerprint, null, fingerprint), server.accepted)
    onNodeWithText("Added New P1S.").assertExists()
    openSetup()
    onNodeWithText("Issuer not verified").assertExists()
    shot("26-machine-not-verified")
    assertNeverShown("12345678")
  }

  @Test
  fun `a machine is changed without its access code, unless the server asks for it again`() = runComposeUiTest {
    val server = twoMachines()
    openMachines(server)
    press("Edit Left P1S")
    onNodeWithContentDescription("Machine name").performTextClearance()
    onNodeWithContentDescription("Machine name").performTextInput("Shelf P1S")
    waitForIdle()
    onNodeWithText("Save").performClick()
    waitForIdle()
    assertEquals(listOf<Pair<String?, Boolean>>("m1" to false), server.saves)
    onNodeWithText("Saved Shelf P1S.").assertExists()
    // Only the one that was saved is read again.
    assertEquals(listOf("m1", "m2", "m1"), server.statusReads)

    server.codesUsable = false
    press("Edit Shelf P1S")
    onNodeWithContentDescription("Address").performTextClearance()
    onNodeWithContentDescription("Address").performTextInput("192.0.2.11")
    waitForIdle()
    onNodeWithText("Save").performClick()
    waitForIdle()
    onNodeWithText("The access code must be entered again.").assertExists()
    onNodeWithText("Save").assertIsNotEnabled()
    shot("26-machine-edit-code-needed")
    onNodeWithContentDescription("Access code").performTextInput("12345678")
    waitForIdle()
    onNodeWithText("Save").performClick()
    waitForIdle()
    assertEquals("m1" to true, server.saves.last())
    assertEquals("192.0.2.11", server.kept!!.first().host)
    assertNeverShown("12345678")
  }

  @Test
  fun `a machine given another serial needs that printer's access code`() = runComposeUiTest {
    val server = twoMachines()
    openMachines(server)
    val hint = "Needed: a different serial is a different printer."
    fun serial(text: String) {
      onNodeWithContentDescription("Serial number").performTextClearance()
      onNodeWithContentDescription("Serial number").performTextInput(text)
      waitForIdle()
    }
    press("Edit Left P1S")
    onNodeWithText(hint).assertDoesNotExist()
    serial("01P00A000000001")
    onNodeWithText(hint).assertExists()
    onNodeWithText("Save").assertIsNotEnabled()
    shot("26-machine-edit-serial")
    // Put back, it is the same printer again.
    serial("01P00A000000000")
    onNodeWithText(hint).assertDoesNotExist()
    onNodeWithText("Save").assertIsEnabled()
    serial("01P00A000000001")
    onNodeWithContentDescription("Access code").performTextInput("12345678")
    waitForIdle()
    onNodeWithText("Save").performClick()
    waitForIdle()
    assertEquals(listOf<Pair<String?, Boolean>>("m1" to true), server.saves)
    assertEquals("01P00A000000001", server.kept!!.first().serial)
    assertNeverShown("12345678")

    // What the server refuses is said in the form, which stays open.
    press("Edit Right P1S")
    serial("01P00A000000001")
    onNodeWithContentDescription("Access code").performTextInput("12345678")
    waitForIdle()
    onNodeWithText("Save").performClick()
    waitForIdle()
    onNodeWithText("the machine with that serial is already here, as 'Left P1S'").assertExists()
    assertEquals(1, server.saves.size)
  }

  @Test
  fun `deleting a machine takes a second press`() = runComposeUiTest {
    val server = twoMachines()
    openMachines(server)
    press("Delete Left P1S")
    assertEquals(2, server.kept!!.size)
    onNodeWithText("Its access code is forgotten with it.").assertExists()
    onNodeWithText("Really delete?").performClick()
    waitForIdle()
    assertEquals(listOf("Right P1S"), server.kept!!.map { it.name })
    onNodeWithText("Deleted Left P1S.").assertExists()
  }

  @Test
  fun `without a key on the server machines are listed, but neither read, added nor changed`() = runComposeUiTest {
    val server = twoMachines().apply { statusUnavailable = "Set PRINTDESK_SECRET_KEY to use machines." }
    openMachines(server)
    onNodeWithText("Set PRINTDESK_SECRET_KEY to use machines.").assertExists()
    onNodeWithText("Add machine").assertIsNotEnabled()
    onNodeWithContentDescription("Edit Left P1S").assertIsNotEnabled()
    onNodeWithContentDescription("Refresh Left P1S").assertDoesNotExist()
    assertEquals(emptyList(), server.statusReads)
    // The project page names them and reads nothing either.
    press("Open Pocket Case")
    onNodeWithContentDescription("Refresh machines").assertDoesNotExist()
    onNodeWithText("New job").performClick()
    waitForIdle()
    press("Machine for Inserts")
    onNodeWithText("Left P1S").assertExists()
    onNodeWithText("Set PRINTDESK_SECRET_KEY to use machines.").assertExists()
    assertEquals(emptyList(), server.lookedAt)
  }

  @Test
  fun `machines say when printers come first, and when the server is too old for them`() = runComposeUiTest {
    val server = FakeServer().apply { kept = mutableListOf() }
    openMachines(server, FakePresets())
    onNodeWithText("No printers yet. They come first, from Presets: every machine is one of them.").assertExists()
    onNodeWithText("Add machine").assertDoesNotExist()
    server.kept = null
    onNodeWithText("Reload").performClick()
    waitForIdle()
    onNodeWithText("This server is older than the app and has no machines yet. Update the server, then reload.").assertExists()
    onNodeWithText("Open Presets").assertDoesNotExist()
  }

  @Test
  fun `the presets screen with the real slicer's presets, when asked for`() = runComposeUiTest {
    val home = System.getenv("PRINTDESK_REAL_HOME")?.let(::File)?.takeIf { it.isDirectory } ?: return@runComposeUiTest
    val machine = System.getenv("PRINTDESK_REAL_MACHINE") ?: return@runComposeUiTest
    openPresets(services(FakeServer(), library = { app.printdesk.desktop.bambuStudioLibrary(home) }))
    shot("real-0-start")
    onNodeWithContentDescription("Find a printer").performTextInput(machine)
    waitForIdle()
    onAllNodesWithTextCompat(machine)[1].performClick() // the row; the first is the search field itself
    waitForIdle()
    shot("real-1-in-use")
    onNodeWithText("All built in", substring = true).performClick()
    waitForIdle()
    shot("real-2-all-built-in")
    onNodeWithText("Print settings", substring = true).performClick()
    waitForIdle()
    shot("real-3-print-settings")
  }

  @Test
  fun `without a slicer the presets screen says so`() = runComposeUiTest {
    openPresets(services(FakeServer(), library = { throw SlicerNotFound("Bambu Studio was not found at /Applications/BambuStudio.app.") }))

    // Said on the screen and, quietly, in the status bar.
    assertEquals(2, onAllNodesWithTextCompat("Bambu Studio was not found at /Applications/BambuStudio.app.").fetchSemanticsNodes().size)
  }

  @Test
  fun `the sidebar has the app's mark and name under the window's buttons, and every place answers`() {
    // The tests' usual window, and the smallest the real one can be.
    for ((width, height, name) in listOf(Triple(1024, 768, "30-sidebar-1024"), Triple(1120, 640, "30-sidebar"))) runDesktopComposeUiTest(width, height) {
      val services = services(FakeServer())
      services.store.save(Connection("https://printdesk.test", "pd_good"))
      start(services)
      val logo = onNodeWithTag("logo").fetchSemanticsNode().boundsInRoot
      val wordmark = onNodeWithText("Printdesk").fetchSemanticsNode().boundsInRoot
      assertTrue(logo.top >= 28f && wordmark.top >= 28f, "the window's own buttons are in the top 28")
      assertTrue(logo.width >= 28f && wordmark.left > logo.right && wordmark.right < 216f)
      assertEquals(logo.center.y, wordmark.center.y, 1f)
      for (place in listOf("Jobs", "Materials", "Presets", "Machines", "Projects")) {
        onNodeWithContentDescription(place).performClick()
        waitForIdle()
        onNodeWithContentDescription(place).assertIsSelected()
      }
      shot(name)
      onNodeWithContentDescription("Open Pocket Case").performClick()
      waitForIdle()
      onNodeWithContentDescription("Open Pocket Case").assertIsSelected()
      shot("$name-project")
    }
  }

  @Test
  fun `in a short window many projects scroll and the connection stays in view`() = runDesktopComposeUiTest(1120, 640) {
    val services = services(FakeServer())
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    // The list behind them shows the same projects, so they need a version each. None is left out, however many there are.
    services.recent = (1..15).map { Project("x$it", "Project number $it", 0, FakeServer().project.versions) }
    waitForIdle()
    shot("30-sidebar-many")
    val out = onNodeWithText("Disconnect").fetchSemanticsNode().boundsInRoot
    assertTrue(out.height >= 28f && out.bottom <= 640 - 27, "Disconnect is cut off")
    onNodeWithContentDescription("Open Project number 15").performScrollTo().assertIsDisplayed()
  }

  /** The sidebar's projects, from the top down as they are drawn. */
  private fun ComposeUiTest.sidebarProjects(): List<String> =
    onAllNodes(SemanticsMatcher("is a project in the sidebar") { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith("Open ") } == true && node.boundsInRoot.right < 216f })
      .fetchSemanticsNodes().sortedBy { it.boundsInRoot.top }.map { it.config[SemanticsProperties.ContentDescription].single().removePrefix("Open ") }

  /** The projects screen's rows, from the top down. */
  private fun ComposeUiTest.listedProjects(vararg names: String): List<String> =
    names.sortedBy { name -> onNode(hasClickLabel("Open $name")).fetchSemanticsNode().boundsInRoot.top }

  private fun fourProjects() = FakeServer().withOthers("Travel Case", "Desk Stand", "Wall Mount")

  private fun ComposeUiTest.startConnected(services: Services) {
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
  }

  @Test
  fun `a project dragged down the sidebar takes its new place there, in the list and on the server`() = runComposeUiTest {
    val server = fourProjects()
    val services = services(server)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    var moves = 0
    setContent {
      // Stands in for what the window is dragged by: it must never have the button held over it.
      App(circuitFor(services), services) { bar ->
        Box(Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) if (awaitPointerEvent(PointerEventPass.Final).type in listOf(PointerEventType.Press, PointerEventType.Move)) moves++ } }) { bar() }
      }
    }
    waitForIdle()
    assertEquals(listOf("Pocket Case", "Travel Case", "Desk Stand", "Wall Mount"), sidebarProjects())
    val step = onNodeWithContentDescription("Open Travel Case").fetchSemanticsNode().boundsInRoot.top - onNodeWithContentDescription("Open Pocket Case").fetchSemanticsNode().boundsInRoot.top

    onNodeWithContentDescription("Open Pocket Case").performMouseInput { moveTo(center); press(); moveBy(Offset(0f, 8f)); moveBy(Offset(0f, step * 1.9f - 8f)) }
    waitForIdle()
    // Lifted, two places down, with the two it passed moved up; nothing is saved before it is let go.
    assertEquals(listOf("Travel Case", "Desk Stand", "Pocket Case", "Wall Mount"), sidebarProjects())
    assertEquals(emptyList(), server.orders)
    shot("34-sidebar-drag")
    onNodeWithContentDescription("Open Pocket Case").performMouseInput { release() }
    waitForIdle()

    assertEquals(listOf(listOf("o1", "o2", "p1", "o3")), server.orders)
    assertEquals(listOf("Travel Case", "Desk Stand", "Pocket Case", "Wall Mount"), sidebarProjects())
    assertEquals(sidebarProjects(), listedProjects("Pocket Case", "Travel Case", "Desk Stand", "Wall Mount"))
    shot("34-sidebar-dragged")
    // It was a drag and not a click, and it did not take the window along.
    onNodeWithText("NAME").assertExists()
    assertEquals(0, moves)

    // Up again, far past the top, which is as far as it goes.
    onNodeWithContentDescription("Open Wall Mount").performMouseInput { moveTo(center); press(); moveBy(Offset(0f, -20f)); moveBy(Offset(0f, -step * 4)); release() }
    waitForIdle()
    assertEquals(listOf("Wall Mount", "Travel Case", "Desk Stand", "Pocket Case"), sidebarProjects())

    // Listed anew, the order is the server's own.
    services.commands.tryEmit(Command.Reload)
    waitForIdle()
    assertEquals(listOf("Wall Mount", "Travel Case", "Desk Stand", "Pocket Case"), sidebarProjects())
  }

  @Test
  fun `a click that shakes a little still opens the project, and one dropped where it was changes nothing`() = runComposeUiTest {
    val server = fourProjects()
    startConnected(services(server))

    onNodeWithContentDescription("Open Desk Stand").performMouseInput { moveTo(center); press(); moveBy(Offset(0f, 9f)); moveBy(Offset(0f, -7f)); release() }
    waitForIdle()
    onNodeWithText("NAME").assertExists()
    assertEquals(emptyList(), server.orders)

    onNodeWithContentDescription("Open Desk Stand").performMouseInput { moveTo(center); press(); moveBy(Offset(1f, 3f)); release() }
    waitForIdle()
    onNodeWithContentDescription("Open Desk Stand").assertIsSelected()
    onNodeWithContentDescription("Rename Desk Stand").assertExists()
    assertEquals(emptyList(), server.orders)
  }

  @Test
  fun `an order the server refuses goes back, with the reason, and the list is read again`() = runComposeUiTest {
    val server = fourProjects()
    val services = services(server)
    startConnected(services)
    fun dragFirstDown() {
      onNodeWithContentDescription("Open Pocket Case").performMouseInput { moveTo(center); press(); moveBy(Offset(0f, 10f)); moveBy(Offset(0f, 20f)); release() }
      waitForIdle()
    }

    server.refuseOrder = ServerRefusal(500, "something broke")
    dragFirstDown()
    assertEquals(1, server.orders.size)
    assertEquals(listOf("Pocket Case", "Travel Case", "Desk Stand", "Wall Mount"), sidebarProjects())
    onNodeWithText("something broke").assertExists()
    shot("34-sidebar-refused")
    // For a short while only.
    mainClock.advanceTimeBy(11_000)
    waitForIdle()
    onNodeWithText("something broke").assertDoesNotExist()

    // Somebody else deleted one.
    server.others = server.others.dropLast(1)
    server.refuseOrder = ServerRefusal(409, "the list of projects has changed since, so the new order was not saved")
    dragFirstDown()
    onNodeWithText("the list of projects has changed since, so the new order was not saved").assertExists()
    assertEquals(listOf("Pocket Case", "Travel Case", "Desk Stand"), sidebarProjects())

    // The next one that is taken clears what was said.
    server.refuseOrder = null
    dragFirstDown()
    onNodeWithText("the list of projects has changed since, so the new order was not saved").assertDoesNotExist()
    assertEquals(listOf("Travel Case", "Pocket Case", "Desk Stand"), sidebarProjects())
  }

  @Test
  fun `menu commands move the open project, or the one the keyboard is on`() = runComposeUiTest {
    val server = fourProjects()
    val services = services(server)
    startConnected(services)
    fun command(command: Command) { services.commands.tryEmit(command); waitForIdle() }

    // With no project open or focused there is nothing to move.
    command(Command.MoveProjectDown)
    assertEquals(emptyList(), server.orders)
    assertTrue(!services.canMove(1))

    press("Open Pocket Case")
    assertTrue(services.canMove(1) && !services.canMove(-1))
    command(Command.MoveProjectUp)
    assertEquals(emptyList(), server.orders)
    command(Command.MoveProjectDown)
    command(Command.MoveProjectDown)
    assertEquals(listOf(listOf("o1", "p1", "o2", "o3"), listOf("o1", "o2", "p1", "o3")), server.orders)
    assertEquals(listOf("Travel Case", "Desk Stand", "Pocket Case", "Wall Mount"), sidebarProjects())

    onNodeWithContentDescription("Open Wall Mount").requestFocus()
    waitForIdle()
    command(Command.MoveProjectUp)
    command(Command.MoveProjectUp)
    assertEquals(listOf("Travel Case", "Wall Mount", "Desk Stand", "Pocket Case"), sidebarProjects())
    // The page in front is still the one that was open, and Return still opens the focused one.
    onNodeWithContentDescription("Open Pocket Case").assertIsSelected()
    onNodeWithContentDescription("Open Wall Mount").performKeyInput { pressKey(Key.Enter) }
    waitForIdle()
    onNodeWithContentDescription("Open Wall Mount").assertIsSelected()
  }

  @Test
  fun `orders made while one is being saved are sent as one, and a refusal goes back to the last one saved`() = runComposeUiTest {
    val gate = CountDownLatch(1)
    val server = fourProjects()
    val slow = object : ProjectEditor by server {
      override fun orderProjects(ids: List<String>): List<Project> {
        if (server.orders.isEmpty()) gate.await()
        if (server.orders.size == 1) server.refuseOrder = ServerRefusal(500, "something broke")
        return server.orderProjects(ids)
      }
    }
    val base = services(server, io = Dispatchers.IO)
    val services = Services(base.apiFor, base.presetsFor, base.materialsFor, { slow }, base.machinesFor, base.jobsFor, base.library, base.slicers, base.driver, base.store, base.workRoot, base.io)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    setContent { App(circuitFor(services), services) }
    waitUntil(timeoutMillis = 10_000) { onAllNodes(hasContentDescription("Open Wall Mount")).fetchSemanticsNodes().isNotEmpty() }
    press("Open Pocket Case")

    repeat(3) { services.commands.tryEmit(Command.MoveProjectDown); waitForIdle() }
    assertEquals(listOf("Travel Case", "Desk Stand", "Wall Mount", "Pocket Case"), sidebarProjects())
    gate.countDown()
    waitUntil(timeoutMillis = 10_000) { services.orderProblem != null }
    waitForIdle()

    assertEquals(listOf(listOf("o1", "p1", "o2", "o3"), listOf("o1", "o2", "o3", "p1")), server.orders)
    assertEquals(listOf("Travel Case", "Pocket Case", "Desk Stand", "Wall Mount"), sidebarProjects())
  }

  @Test
  fun `the toolbar's buttons are at its right edge in every mode, whatever the name's length`() {
    for (width in listOf(1120, 1280)) for (name in listOf("Case", "A case with a name that is so long that no toolbar could ever have the room to show all of it in one line")) runDesktopComposeUiTest(width, 700) {
      val server = FakeServer().apply { project = project.copy(name = name) }
      startConnected(services(server))
      fun right(text: String) = onNodeWithText(text).fetchSemanticsNode().boundsInRoot.right
      fun assertAtEdge(text: String) = assertEquals(width - 12f, right(text), 1f, "$text in a window of $width with '${name.take(6)}'")

      assertAtEdge("Reload") // the projects screen
      press("Open $name")
      assertAtEdge("New job")
      assertEquals(onNodeWithText("New job").fetchSemanticsNode().boundsInRoot.left - 8f, right("Reload"), 1f)
      onNodeWithText("Configure").performClick()
      waitForIdle()
      assertAtEdge("Reload")
      if (name == "Case") shot("34-toolbar-configure-$width")
      // While the name is a field the buttons are put away, and come back where they were.
      press("Rename $name")
      assertTrue(right("Cancel") < width - 12f)
      onNodeWithText("Reload").assertDoesNotExist()
      onNodeWithText("Cancel").performClick()
      waitForIdle()
      assertAtEdge("Reload")
    }
  }

  @Test
  fun `menu commands reach the screen in front`() = runComposeUiTest {
    val services = services(FakeServer())
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    onNodeWithText("New job").assertExists()

    // The toolbar's main action is also a menu command with a shortcut.
    services.commands.tryEmit(Command.Primary)
    waitForIdle()
    onNodeWithText("Create job").assertExists()
    onNodeWithText("Cancel").performClick()
    waitForIdle()

    services.commands.tryEmit(Command.Back)
    waitForIdle()
    onNodeWithText("NAME").assertExists()
    onNodeWithText("Slice 2 plates").assertDoesNotExist()

    services.commands.tryEmit(Command.Disconnect)
    waitForIdle()
    onNodeWithText("Connect to Printdesk").assertExists()
    assertNull(services.store.load())
  }

  @Test
  fun `the real wiring builds, with every screen known to it`() {
    val graph = dev.zacsweers.metro.createGraph<AppGraph>()

    assertEquals(graph.services, graph.services) // one instance, not one per ask
    for (screen in listOf(ConnectScreen, ProjectsScreen, ProjectScreen("x"), app.printdesk.desktop.app.screens.PresetsScreen, JobsScreen, JobScreen("x"), app.printdesk.desktop.app.screens.MaterialsScreen, app.printdesk.desktop.app.screens.MachinesScreen)) {
      assertNotNull(graph.circuit.presenter(screen, com.slack.circuit.runtime.Navigator.NoOp), "presenter for $screen")
      assertNotNull(graph.circuit.ui(screen), "ui for $screen")
    }
  }

  @Test
  fun `the connection file can be read only by its owner`() {
    val file = File(root, "x/connection.json")
    for (vault in listOf(null, FakeVault())) {
      file.delete()
      ConnectionStore(file, vault).save(Connection("https://printdesk.test", "pd_secret"))
      assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath())))
    }
  }

  // What the machines are at, and the jobs on them (D117)

  private val heron = "Heron"
  private val magpie = "Magpie"
  private val wren = "Wren"

  /** Three machines with names of their own, and jobs at every step on them. */
  private fun shop() = FakeServer().apply {
    kept = mutableListOf(machine("m1", heron, p1s), machine("m2", magpie, p1s), machine("m3", wren, p2s))
    fun job(name: String, quantity: Int, vararg plates: Pair<String, String>) =
      createPrintJob(CreatePrintJob("p1", name, quantity, plates.map { (plate, on) -> PlateCopies(plate, listOf(CopiesOn(quantity, on))) }, orderRef = null))
    fun PrintJob.sliced(at: Int, status: PrintStatus = PrintStatus.READY, seconds: Long = 7500, change: (JobPrint) -> JobPrint = { it }) =
      change(id, prints[at].id) { change(it.copy(status = status, slice = PrintSlice(seconds, 62.4, listOf(50.0, 12.4), "a".repeat(64), "the server", SlicedFile(5, "0".repeat(32))))) }
    val now = System.currentTimeMillis()
    val gift = job("Gift set", 3, "Case and lid" to "m1")
    gift.sliced(0, PrintStatus.PRINTING) { it.copy(progress = 42, statusSource = StatusSource.MACHINE, startedAtEpochMillis = now - 53 * 60_000) }
    gift.sliced(1, PrintStatus.SENT) { it.copy(sentAtEpochMillis = now - 20 * 60_000) }
    gift.sliced(2)
    job("Market stock", 1, "Inserts" to "m2", "Case and lid" to "m3").apply { sliced(0, seconds = 2700); sliced(1) }
    job("Shop sample", 1, "Inserts" to "m2", "Case and lid" to "m1").apply {
      sliced(0, PrintStatus.DONE) { it.copy(finishedAtEpochMillis = now - 3 * 3_600_000) }
      sliced(1, PrintStatus.DONE) { it.copy(finishedAtEpochMillis = now - 26 * 3_600_000) }
    }
  }

  private val held = listOf(spool(0, "PLA Basic", "#161616", 82), spool(1, "PLA Matte", "#C9A24A", 54), tray(2, "PETG", "#1B6CA8"), Tray(0, 3, isEmpty = true))
  private val atPrint = state(*held.toTypedArray(), activity = PrinterActivity.PRINTING, progress = 42, minutes = 72).copy(
    layer = 84, totalLayers = 200, jobName = "Pocket Case - Case and lid PD-TEST1-1", nozzles = listOf(Nozzle(0, 0.4, null)),
    nozzleTemperature = Temperature(220, 220), bedTemperature = Temperature(55, 55),
  )
  private val resting = state(*held.toTypedArray()).copy(nozzles = listOf(Nozzle(0, 0.4, null)), nozzleTemperature = Temperature(24, 0), bedTemperature = Temperature(23, 0))
  private fun told(id: String, state: PrinterState?, problem: StatusProblem? = null, code: String? = null, heard: Long? = null) =
    LiveMessage.MachineStatusChanged(MachineStatus(id, id, System.currentTimeMillis(), state, problem, code, heard))

  private fun ComposeUiTest.openShop(server: FakeServer, live: FakeLive, feed: FakeFeed? = null) {
    val services = services(server, presets = printers(), live = live, feed = feed)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    hear(live) { connect() }
    press("Machines")
  }

  @Test
  fun `each machine says what it is at, what comes next and what it did last`() = runDesktopComposeUiTest(1280, 860) {
    val server = shop()
    val live = FakeLive()
    openShop(server, live)
    hear(live) { for (id in listOf("m1", "m2", "m3")) say(told(id, resting)) }
    onNodeWithText("3 idle").assertExists()
    onAllNodesWithTextCompat("Nothing printing.").assertCountEquals(3)
    onNodeWithContentDescription("Open job Market stock, Inserts").assertExists()
    // Where a machine is and how it is signed in to is not for everyone who walks past.
    onAllNodesWithTextCompat("192.0.2.10").assertCountEquals(0)
    onAllNodesWithTextCompat("01P00").assertCountEquals(0)
    shot("43-machines-idle")
    hear(live) { say(told("m1", atPrint, code = "PD-TEST1-1")) }
    onNodeWithText("1 printing · 2 idle").assertExists()
    onNodeWithText("Pocket Case · Case and lid 1 of 3").assertExists()
    onNodeWithText("PD-TEST1-1").assertExists()
    onNodeWithText("Layer 84 of 200").assertExists()
    onNodeWithText("Nozzle 220 °C · Bed 55 °C", substring = true).assertExists()
    shot("43-machines-printing")
    hear(live) { say(told("m2", atPrint.copy(jobName = "Cable clip x12", progressPercent = 88, remainingMinutes = 9, layer = 40, totalLayers = 46))) }
    onNodeWithText("Cable clip x12").assertExists()
    onNodeWithText("Not from Printdesk: there is no print code in its name.").assertExists()
    shot("43-machines-foreign")
    hear(live) {
      say(told("m2", resting.copy(activity = PrinterActivity.PAUSED, jobName = "Cable clip x12", progressPercent = 31, remainingMinutes = 95, error = PrinterError("0300-8004", "The filament ran out."))))
      say(told("m3", null, StatusProblem(StatusProblem.Kind.UNREACHABLE, "Could not reach port 8883 of 192.0.2.10. The printer is off."), heard = System.currentTimeMillis() - 42 * 60_000))
    }
    onNodeWithText("1 printing · 1 offline · 1 needs you").assertExists()
    onNodeWithText("The filament ran out. (0300-8004)").assertExists()
    onNodeWithText("Paused · 1h 35m left once it resumes").assertExists()
    onNodeWithText("It can't be reached on the network. It may be switched off.").assertExists()
    onNodeWithText("Last heard from", substring = true).assertExists()
    onAllNodesWithTextCompat("192.0.2.10").assertCountEquals(0)
    shot("43-machines-trouble")

    // The whole of what went wrong is where it can be mended.
    press("Open setup for Wren")
    onNodeWithText("Could not reach port 8883 of 192.0.2.10. The printer is off.").assertExists()
    shot("43-machines-setup")
    onNodeWithText("Now").performClick()
    waitForIdle()

    // A print whose job was deleted is still one of Printdesk's.
    hear(live) { say(told("m2", atPrint, code = "PD-GONE22-1")) }
    onNodeWithText("Its job is no longer in Printdesk.").assertExists()
    press("Open job Gift set")
    onNodeWithText("DETAILS").assertExists()
  }

  @Test
  fun `without a live connection machines are asked about again, but not one that waits for a person`() = runDesktopComposeUiTest(1280, 860) {
    val server = shop()
    server.states["m1"] = { MachineStatus("m1", heron, System.currentTimeMillis(), resting, null) }
    server.states["m2"] = { MachineStatus("m2", magpie, System.currentTimeMillis(), null, StatusProblem(StatusProblem.Kind.NOT_AUTHORIZED, "No.")) }
    server.states["m3"] = { MachineStatus("m3", wren, System.currentTimeMillis(), null, StatusProblem(StatusProblem.Kind.UNREACHABLE, "Off.")) }
    val services = services(server, presets = printers())
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    press("Machines")
    onNodeWithText("Needs setup").assertExists()
    onNodeWithText("It refused the access code.").assertExists()
    onNodeWithText("Not live, read at", substring = true).assertExists()
    server.statusReads.clear()
    repeat(4) {
      mainClock.advanceTimeBy(15_000)
      waitForIdle()
    }
    assertEquals(4, server.statusReads.count { it == "m1" })
    assertEquals(1, server.statusReads.count { it == "m3" })
    assertEquals(0, server.statusReads.count { it == "m2" })
  }

  @Test
  fun `a job's page says what ends when, and what has not begun`() = runDesktopComposeUiTest(1440, 900) {
    val server = shop()
    val live = FakeLive()
    openShop(server, live)
    hear(live) { say(told("m1", atPrint, code = "PD-TEST1-1")); say(told("m2", resting)); say(told("m3", resting)) }
    press("Jobs")
    press("Open job Gift set")
    onNodeWithText("Printing now finishes", substring = true).assertTextContains("4h 10m of printing still to start", substring = true)
    onNodeWithText("Finishes ", substring = true).assertTextContains("1h 12m left", substring = true)
    onNodeWithText("not started · takes about 2h 05m", substring = true).assertExists()
    onNodeWithText("Takes about 2h 05m").assertExists()
    onAllNodesWithTextCompat("Ends about").assertCountEquals(0)
    shot("44-job-timing")
  }

  // Sending from the server (D118)

  /** The shop, where the server sends to Magpie and to no other. */
  private fun sendingShop() = shop().apply { kept = kept.orEmpty().map { if (it.id == "m2") it.copy(lanSend = true) else it }.toMutableList() }

  private fun ComposeUiTest.openMarketStock(server: FakeServer, live: FakeLive, sent: Sent = Sent()) {
    val services = services(server, sent, presets = printers(), live = live)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    hear(live) { connect(); for (id in listOf("m1", "m2", "m3")) say(told(id, resting)) }
    press("Jobs")
    press("Open job Market stock")
  }

  private fun ComposeUiTest.server(live: FakeLive, server: FakeServer, change: (JobPrint) -> JobPrint) {
    server.change("job2", "job2-1", change)
    hear(live) { say(LiveMessage.JobChanged("job2", "p1")) }
  }

  @Test
  fun `sending from the server is switched on under Setup after saying what it takes, and a machine says whether it would`() = runDesktopComposeUiTest(1280, 860) {
    val server = shop()
    val live = FakeLive()
    openShop(server, live)
    hear(live) { for (id in listOf("m1", "m2", "m3")) say(told(id, resting)) }
    onNodeWithText("Sends from server").assertDoesNotExist()
    openSetup()
    onAllNodesWithTextCompat("Off. Prints for it are sent from the desktop app.").assertCountEquals(3)
    onNodeWithContentDescription("Send from the server to Magpie").assertIsOff()
    shot("50-send-switch-off")
    press("Send from the server to Magpie")
    onNodeWithText("Send prints to Magpie from the server?").assertExists()
    onNodeWithText("switch on LAN Only Mode and then Developer Mode", substring = true).assertExists()
    onNodeWithText("Pause or stop a print", substring = true).assertExists()
    shot("50-send-switch-explained")
    onNodeWithText("Cancel").performClick()
    waitForIdle()
    assertEquals(emptyList(), server.switched)
    press("Send from the server to Magpie")
    onNodeWithText("Switch on").performClick()
    waitForIdle()
    assertEquals(listOf("m2" to true), server.switched)
    onNodeWithContentDescription("Send from the server to Magpie").assertIsOn()
    onNodeWithText("Accepts prints").assertExists()
    shot("51-send-switch-accepts")
    // Someone at the printer switches Developer Mode off while this is open.
    server.readiness = LanReadiness.REFUSES
    mainClock.advanceTimeBy(15_000)
    waitForIdle()
    onNodeWithText("Refuses prints").assertExists()
    shot("51-send-switch-refuses")
    server.readiness = LanReadiness.UNKNOWN
    mainClock.advanceTimeBy(15_000)
    waitForIdle()
    onNodeWithText("Can't tell whether it accepts prints").assertExists()
    shot("51-send-switch-unknown")
    onNodeWithText("Now").performClick()
    waitForIdle()
    onAllNodesWithTextCompat("Sends from server").assertCountEquals(1)
    shot("52-send-badge")

    // Another printer behind the same name.
    server.kept = server.kept!!.map { it.copy(lanSend = false) }.toMutableList()
    server.endedFor += "m2"
    hear(live) { say(LiveMessage.MachinesChanged) }
    openSetup()
    onNodeWithText("The server switched this off", substring = true).assertExists()
    shot("51-send-switch-ended")
    press("Send from the server to Magpie")
    onNodeWithText("Switch on").performClick()
    waitForIdle()
    // Off again takes no explaining.
    press("Send from the server to Magpie")
    assertEquals(listOf("m2" to true, "m2" to true, "m2" to false), server.switched)
    onNodeWithText("The server switched this off", substring = true).assertDoesNotExist()
  }

  @Test
  fun `a server from before it could send offers no switch`() = runDesktopComposeUiTest(1280, 860) {
    val live = FakeLive()
    openShop(shop().apply { sendsPrints = false }, live)
    openSetup()
    onNodeWithText("Send from the server").assertDoesNotExist()
  }

  @Test
  fun `the server sends a print after a check, once, and its row says how far it is`() = runDesktopComposeUiTest(1440, 900) {
    val server = sendingShop()
    val live = FakeLive()
    val sent = Sent()
    openMarketStock(server, live, sent)
    // The other machine's print goes as it always did.
    onNodeWithContentDescription("Send Case and lid").assertExists()
    onNodeWithContentDescription("Send Inserts").assertDoesNotExist()
    shot("53-send-job-before")
    press("Send Inserts from the server")
    onNodeWithText("Before you send Inserts").assertExists()
    onNodeWithText("Idle · live").assertExists()
    onNodeWithContentDescription("Tray for Black").assertTextContains("A1", substring = true)
    onNodeWithContentDescription("Tray for Gold").assertTextContains("A2", substring = true)
    onNodeWithText("Send to Magpie").assertIsNotEnabled()
    shot("54-send-check")
    onNodeWithText("Record a timelapse").performClick()
    onNodeWithText("The plate on Magpie is clear.", substring = true).performClick()
    waitForIdle()
    shot("54-send-check-ready")
    onNodeWithText("Send to Magpie").performClick()
    waitForIdle()
    assertEquals(listOf("job2-1" to SendOverLan(timelapse = true)), server.sends.toList())
    onNodeWithText("Before you send Inserts").assertDoesNotExist()
    onNodeWithContentDescription("Sending Inserts from the server").assertIsNotEnabled()
    onNodeWithContentDescription("Machine for Inserts").assertDoesNotExist()

    server(live, server) { it.copy(lanSend = LanSendProgress(LanSendStage.UPLOADING, 42)) }
    onNodeWithText("Uploading to Magpie · 42%").assertExists()
    shot("55-send-uploading")
    server(live, server) { it.copy(lanSend = LanSendProgress(LanSendStage.STARTING, 100)) }
    onNodeWithText("Starting · waiting for Magpie to begin").assertExists()
    shot("55-send-starting")
    val at = System.currentTimeMillis()
    server(live, server) { it.copy(lanSend = null, status = PrintStatus.SENT, sentOverLan = true, sentAtEpochMillis = at) }
    onNodeWithText("Sent from the server at", substring = true).assertTextContains("takes about 45m", substring = true)
    // It has begun there, so a second one would be another print.
    onNodeWithContentDescription("Send Inserts again").assertDoesNotExist()
    server(live, server) { it.copy(status = PrintStatus.PRINTING, statusSource = StatusSource.MACHINE, startedAtEpochMillis = at) }
    hear(live) { say(told("m2", atPrint, code = "PD-TEST2-1")) }
    onNodeWithText("Finishes ", substring = true).assertExists()
    onNodeWithText("Sent from the server at ${timeOf(at)}").assertExists()
    shot("56-send-printing")
    assertEquals(1, server.sends.size)
    assertEquals(emptyList(), sent.jobs)
  }

  @Test
  fun `where the server will not guess a person picks the tray, but never another plastic`() = runDesktopComposeUiTest(1440, 900) {
    val server = sendingShop()
    val live = FakeLive()
    server.loaded = { resting.copy(amsUnits = listOf(AmsUnit(0, null, null, listOf(spool(0, "PLA Basic", "#161616", null), spool(1, "PLA Matte", "#FFFFFF", null), tray(2, "PETG", "#C9A24A"), tray(3, null, null))))) }
    openMarketStock(server, live)
    press("Send Inserts from the server")
    onNodeWithText("Filament 2 (PLA #C9A24A) is in another color: #161616 in A1, #FFFFFF in A2.").assertExists()
    onNodeWithContentDescription("Tray for Gold").assertTextContains("Choose a tray")
    onNodeWithText("The plate on Magpie is clear.", substring = true).performClick()
    waitForIdle()
    onNodeWithText("Send to Magpie").assertIsNotEnabled()
    shot("57-send-check-refused")
    // It is open by itself, as there is something to choose.
    onNodeWithText("Choose the tray for Gold (filament 2, PLA)").assertExists()
    onNodeWithContentDescription("A3: PETG", substring = true).assertIsNotEnabled()
    onNodeWithText("A3 holds PETG, not PLA.").assertExists()
    onNodeWithText("A1 is taken by filament 1.").assertExists()
    onNodeWithContentDescription("A2: PLA Matte, White", substring = true).performClick()
    waitForIdle()
    onNodeWithText("Another color").assertExists()
    onAllNodesWithTextCompat("A2 is another color: #FFFFFF.").assertCountEquals(1)
    shot("57-send-check-picked")
    onNodeWithText("Send to Magpie").performClick()
    waitForIdle()
    assertEquals(listOf("job2-1" to SendOverLan(listOf(FilamentTray(2, 0, 1)))), server.sends.toList())
  }

  private val red = PrintFilament(3, NeededFilament("PLA", "#B3261E", "GFA00"), 4.2)
  private val twoUnits = listOf(
    AmsUnit(0, null, null, held), AmsUnit(1, null, null, listOf(spool(0, "PLA Basic", "#FFFFFF", 97, 1), spool(1, "PLA Basic", "#B3261E", 12, 1), tray(2, null, null, 1), Tray(1, 3, isEmpty = true))),
  )

  /** What was sent along with the last check. */
  private fun FakeServer.picked() = checks.last().trays.map { Triple(it.filament, it.unit, it.position) }.toSet()

  @Test
  fun `a tray is changed in the drawing of the AMS, two can be swapped, and it goes back to automatic`() = runDesktopComposeUiTest(1440, 900) {
    val server = sendingShop()
    val live = FakeLive()
    server.needed = listOf(server.needed[0].copy(grams = 50.0), server.needed[1].copy(grams = 12.4), red)
    server.loaded = { resting.copy(amsUnits = twoUnits, externalSpools = listOf(tray(254, "PLA", "#1B6CA8", null))) }
    openMarketStock(server, live)
    press("Send Inserts from the server")
    onNodeWithContentDescription("Tray for Black").assertTextContains("Matched automatically")
    onNodeWithContentDescription("Tray for Red").assertTextContains("B2")
    onNodeWithContentDescription("Tray for Red").assertTextContains("PLA Basic · 12% left")
    onNodeWithText("LOADED IN MAGPIE").assertExists()
    onNodeWithText("Reset to automatic").assertDoesNotExist()
    shot("59-trays-automatic")

    press("Tray for Gold")
    onNodeWithText("The external spool can only be used by a print with one filament.").assertExists()
    onNodeWithText("B2 is taken by filament 3. Choosing it swaps the two.").assertExists()
    onNodeWithContentDescription("A4: Empty", substring = true).assertIsNotEnabled()
    shot("59-trays-open")
    // Escape closes the trays and not the dialog.
    onNodeWithContentDescription("A2: PLA Matte", substring = true).performKeyInput { pressKey(Key.Escape) }
    waitForIdle()
    onNodeWithText("LOADED IN MAGPIE").assertExists()
    press("Tray for Gold")
    onNodeWithContentDescription("B1: PLA Basic, White", substring = true).performClick()
    waitForIdle()
    assertEquals(setOf(Triple(2, 1, 0)), server.picked())
    onNodeWithContentDescription("Tray for Gold").assertTextContains("Another color")
    onNodeWithContentDescription("Tray for Black").assertTextContains("Matched automatically")
    shot("59-trays-another-color")

    press("Tray for Gold")
    onNodeWithContentDescription("B2: PLA Basic, Red", substring = true).performClick()
    waitForIdle()
    assertEquals(setOf(Triple(2, 1, 1), Triple(3, 1, 0)), server.picked())
    onNodeWithContentDescription("Tray for Red").assertTextContains("B1")
    onNodeWithText("Reset to automatic").performClick()
    waitForIdle()
    assertEquals(emptySet(), server.picked())
    onNodeWithContentDescription("Tray for Gold").assertTextContains("A2")
  }

  @Test
  fun `what is put in or taken out while choosing is seen, and a pick stays as long as it can`() = runDesktopComposeUiTest(1440, 900) {
    val server = sendingShop()
    val live = FakeLive()
    fun load(vararg trays: Tray) {
      val state = resting.copy(amsUnits = listOf(AmsUnit(0, null, null, trays.toList())))
      server.loaded = { state }
      hear(live) { say(told("m2", state)) }
    }
    openMarketStock(server, live)
    press("Send Inserts from the server")
    press("Tray for Gold")
    val (coal, gold) = held
    load(coal, gold, spool(2, "PLA Basic", "#FFFFFF", 90), Tray(0, 3, isEmpty = true))
    onNodeWithContentDescription("A3: PLA Basic, White", substring = true).performClick()
    waitForIdle()
    assertEquals(setOf(Triple(2, 0, 2)), server.picked())
    // Something else changes, and the pick stays.
    load(coal, gold, spool(2, "PLA Basic", "#FFFFFF", 90), spool(3, "PLA Basic", "#B3261E", 40))
    assertEquals(setOf(Triple(2, 0, 2)), server.picked())
    onNodeWithContentDescription("A4: PLA Basic, Red", substring = true).assertExists()
    // Its own spool is taken out.
    load(coal, gold, Tray(0, 2, isEmpty = true), spool(3, "PLA Basic", "#B3261E", 40))
    onNodeWithText("A3 is empty. Gold was matched automatically again.").assertExists()
    assertEquals(emptySet(), server.picked())
    onNodeWithContentDescription("Tray for Gold").assertTextContains("A2")
    shot("59-trays-pick-lost")
  }

  @Test
  fun `the check of a partial print says what it leaves out, and matches only the filaments it needs`() = runDesktopComposeUiTest(1440, 900) {
    val server = sendingShop()
    val live = FakeLive()
    server.needed = listOf(PrintFilament(1, NeededFilament("PLA", "#C9A24A"), 9.0))
    server.change("job2", "job2-1") { it.copy(parts = PlateParts(lidOnly, listOf(PlatePart("Body insert"), PlatePart("Clip")))) }
    openMarketStock(server, live)
    press("Send Inserts · Lid insert only from the server")
    onAllNodesWithTextCompat("Prints Lid insert. Leaves out Body insert, Clip.").onLast().assertExists()
    onNodeWithContentDescription("Tray for Gold").assertTextContains("A2")
    onNodeWithContentDescription("Tray for Black").assertDoesNotExist()
    shot("76-server-check-parts")
  }

  @Test
  fun `a print with more filaments than trays says what to load`() = runDesktopComposeUiTest(1440, 900) {
    val server = sendingShop()
    val live = FakeLive()
    server.needed = server.needed + red + PrintFilament(4, NeededFilament("PLA", "#FFFFFF"))
    val state = resting.copy(amsUnits = listOf(AmsUnit(0, null, null, held)))
    server.loaded = { state }
    openMarketStock(server, live)
    press("Send Inserts from the server")
    onNodeWithText("The print needs 4 filaments, and Magpie has trays for 2 of them.").assertExists()
    onNodeWithText("Load PLA in Red and PLA in White, then Check again.").assertExists()
    onNodeWithContentDescription("Tray for Red").assertTextContains("Load PLA")
    onNodeWithText("The plate on Magpie is clear.", substring = true).performClick()
    waitForIdle()
    onNodeWithText("Send to Magpie").assertIsNotEnabled()
    shot("59-trays-too-few")
  }

  @Test
  fun `what is said of the machine and of the slice stands above the trays`() = runDesktopComposeUiTest(1440, 900) {
    val server = sendingShop()
    val live = FakeLive()
    val drive = "Magpie says that no USB drive is plugged in. It needs one to receive files over the network."
    val colors = "This slice uses 1 filament, but the plate has parts in 4, so some would come out in the wrong color. Slice it again before sending it."
    server.warns = listOf(drive)
    openMarketStock(server, live)
    press("Send Inserts from the server")
    fun top(text: String) = onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
    assertTrue(top(drive) < top("FILAMENTS AND THEIR TRAYS"))
    // A warning holds nothing back, and the wrong number of colors does.
    onNodeWithText("The plate on Magpie is clear.", substring = true).performClick()
    waitForIdle()
    onNodeWithText("Send to Magpie").assertIsEnabled()
    server.needed = server.needed.take(1)
    server.speaksAgainst = listOf(colors)
    onNodeWithText("Check again").performClick()
    waitForIdle()
    assertTrue(top(colors) < top("FILAMENTS AND THEIR TRAYS"))
    onNodeWithText("Send to Magpie").assertIsNotEnabled()
    shot("59-trays-wrong-colors")
  }

  @Test
  fun `a print with one filament can come from the external spool`() = runDesktopComposeUiTest(1440, 900) {
    val server = sendingShop()
    val live = FakeLive()
    server.needed = server.needed.drop(1)
    server.loaded = { resting.copy(amsUnits = listOf(AmsUnit(0, null, null, held.take(1) + listOf(Tray(0, 1, isEmpty = true)) + held.drop(2))), externalSpools = listOf(tray(254, "PLA", "#C9A24A", null))) }
    openMarketStock(server, live)
    press("Send Inserts from the server")
    onNodeWithContentDescription("Tray for Gold").assertTextContains("External")
    press("Tray for Gold")
    onNodeWithContentDescription("External spool: PLA, Gold", substring = true).assertIsEnabled()
    shot("59-trays-external")
  }

  @Test
  fun `a print that was not sent says why on its row, and can be tried again`() = runDesktopComposeUiTest(1440, 900) {
    val server = sendingShop()
    val live = FakeLive()
    openMarketStock(server, live)
    press("Send Inserts from the server")
    onNodeWithText("The plate on Magpie is clear.", substring = true).performClick()
    waitForIdle()
    // It got busy between the check and the press.
    server.refuseSend = "Magpie is busy with another print."
    onNodeWithText("Send to Magpie").performClick()
    waitForIdle()
    onNodeWithText("Before you send Inserts").assertExists()
    assertTrue(onAllNodesWithTextCompat("Magpie is busy with another print.").fetchSemanticsNodes().isNotEmpty())
    shot("58-send-refused")
    onNodeWithText("Cancel").performClick()
    waitForIdle()
    onNodeWithText("Magpie is busy with another print.").assertExists()
    onNodeWithContentDescription("Send Inserts from the server").assertTextContains("Try again")

    server.refuseSend = null
    press("Send Inserts from the server")
    onNodeWithText("The plate on Magpie is clear.", substring = true).performClick()
    waitForIdle()
    onNodeWithText("Send to Magpie").performClick()
    waitForIdle()
    val why = "Magpie has the file, but did not show within 90 seconds that it began to print. Look at the machine before sending again: it may still start. If it does nothing at all, Developer Mode is probably off."
    server(live, server) { it.copy(lanSend = null, message = why) }
    onNodeWithText(why).assertExists()
    onNodeWithContentDescription("Status of Inserts").assertTextContains("Ready")
    onNodeWithContentDescription("Send Inserts from the server").assertTextContains("Try again")
    shot("58-send-failed")
  }

  @Test
  fun `Bambu Connect is still a choice where the server sends`() = runDesktopComposeUiTest(1440, 900) {
    val server = sendingShop()
    val print = server.made.first { it.id == "job2" }.prints.first()
    val hash = java.security.MessageDigest.getInstance("SHA-256").digest("gcode".encodeToByteArray()).joinToString("") { "%02x".format(it) }
    server.sliced[print.id] = "gcode"
    server.change("job2", print.id) { it.copy(slice = it.slice!!.copy(fingerprint = hash)) }
    val live = FakeLive()
    val sent = Sent()
    openMarketStock(server, live, sent)
    press("Send Inserts from the server")
    onNodeWithText("Use Bambu Connect instead").performClick()
    waitForIdle()
    onNodeWithText("Tick all").performClick()
    waitForIdle()
    onNodeWithText("Open in Bambu Connect").performClick()
    waitForIdle()
    assertEquals(listOf("Inserts"), sent.jobs.toList())
    assertEquals(emptyList(), server.sends.toList())
    onNodeWithText("not started", substring = true).assertExists()
  }

  @Test
  fun `without a live connection a send is asked about every other second until it is over`() = runDesktopComposeUiTest(1440, 900) {
    val server = sendingShop()
    server.change("job2", "job2-1") { it.copy(lanSend = LanSendProgress(LanSendStage.UPLOADING, 7)) }
    val services = services(server, presets = printers())
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    press("Jobs")
    press("Open job Market stock")
    onNodeWithText("Uploading to Magpie · 7%").assertExists()
    server.change("job2", "job2-1") { it.copy(lanSend = LanSendProgress(LanSendStage.UPLOADING, 61)) }
    mainClock.advanceTimeBy(2_100)
    waitForIdle()
    onNodeWithText("Uploading to Magpie · 61%").assertExists()
  }

  // Cameras (D121)

  private fun standing(id: String, kind: CameraKind = CameraKind.FRAMES, state: CameraState = CameraState.OFF, message: String = "") = Camera(
    id, state != CameraState.OFF, kind, state, message,
    if (kind == CameraKind.FRAMES) "The server must be able to reach this printer on TCP port 6000." else "On the printer's screen, switch on LAN Mode Liveview under Settings. The server must be able to reach this printer on TCP port 322.",
  )

  /** The shop, where Heron's and Magpie's cameras may be looked through. */
  private fun watchedShop() = shop().apply {
    kept = kept.orEmpty().map { if (it.id == "m3") it else it.copy(camera = true) }.toMutableList()
    still = { if (it == "m1") CameraPicture(DrawnScene.jpeg(12), System.currentTimeMillis(), null) else CameraPicture(null, null, "The printer ended the camera's connection. Another program may be watching, such as Bambu Studio.") }
  }

  private fun ComposeUiTest.hear(feed: FakeFeed, vararg events: CameraEvent) {
    events.forEach { feed.events.trySend(it) }
    waitForIdle()
  }

  @Test
  fun `a camera is switched on under Setup, which says what it takes and how the last try went`() = runDesktopComposeUiTest(1280, 1100) {
    val server = shop().apply {
      cameras["m1"] = standing("m1")
      cameras["m2"] = standing("m2", state = CameraState.REFUSED, message = "The printer refused the access code.").copy(lastTriedAtEpochMillis = System.currentTimeMillis())
      cameras["m3"] = standing("m3", CameraKind.VIDEO)
    }
    val live = FakeLive()
    openShop(server, live)
    hear(live) { for (id in listOf("m1", "m2", "m3")) say(told(id, resting)) }
    onNodeWithContentDescription("Watch Heron").assertDoesNotExist()
    openSetup()
    onNodeWithContentDescription("Camera of Heron").assertIsOff()
    onNodeWithText("records nothing. The server must be able to reach this printer on TCP port 6000.", substring = true).assertExists()
    onNodeWithText("LAN Mode Liveview", substring = true).assertExists()
    onNodeWithText("Access code refused").assertExists()
    onNodeWithContentDescription("Try the camera of Heron").assertDoesNotExist()
    press("Camera of Heron")
    assertEquals(listOf("m1" to true), server.cameraSwitched)
    onNodeWithContentDescription("Camera of Heron").assertIsOn()
    onNodeWithText("Not tried yet").assertExists()
    press("Try the camera of Heron")
    assertEquals(listOf("m1"), server.cameraTried)
    onNodeWithText("Works").assertExists()
    shot("60-camera-setup")
    press("Camera of Heron")
    onNodeWithContentDescription("Camera of Heron").assertIsOff()
  }

  @Test
  fun `a machine's card has a still, which opens a live view with the print below it`() = runDesktopComposeUiTest(1280, 900) {
    val server = watchedShop()
    val live = FakeLive()
    val feed = FakeFeed()
    openShop(server, live, feed)
    hear(live) { say(told("m1", atPrint, code = "PD-TEST1-1")); say(told("m2", resting)); say(told("m3", resting)) }
    onNodeWithContentDescription("What the camera of Heron saw").assertExists()
    onNodeWithText("Picture taken", substring = true).assertExists()
    onNodeWithText("Another program may be watching", substring = true).assertExists()
    onNodeWithContentDescription("Watch Wren").assertDoesNotExist()
    shot("61-camera-cards")
    assertEquals(setOf("m1", "m2"), server.stillsAsked.toSet())
    assertEquals(0, feed.watched.size, "a card alone watches nothing")

    press("Watch Heron")
    onNodeWithText("Connecting to the camera…").assertExists()
    hear(feed, CameraEvent.Said(standing("m1", state = CameraState.LIVE)), CameraEvent.Part(DrawnScene.jpeg(21)))
    onNodeWithContentDescription("What the camera of Heron sees").assertExists()
    onNodeWithText("Slow feed, about 1 frame a second").assertExists()
    onNodeWithText("Connecting to the camera…").assertDoesNotExist()
    onAllNodes(androidx.compose.ui.test.hasContentDescription("Open job Gift set")).assertCountEquals(2)
    onAllNodes(androidx.compose.ui.test.hasText("1h 12m left", substring = true)).assertCountEquals(2)
    shot("62-camera-live-frames")
    // What is no picture is passed over.
    hear(feed, CameraEvent.Part(byteArrayOf(1, 2, 3)))
    onNodeWithContentDescription("What the camera of Heron sees").assertExists()
    hear(feed, CameraEvent.Cut)
    onNodeWithText("Lost the connection to the server").assertExists()
    onNodeWithText("Close").performClick()
    waitForIdle()
    assertEquals(1, feed.left, "closing it ends the watching")
  }

  @Test
  fun `what keeps a camera from showing is said, and tried again only when asked`() = runDesktopComposeUiTest(1280, 900) {
    val server = watchedShop().apply { cameras["m2"] = standing("m2", state = CameraState.REFUSED) }
    val live = FakeLive()
    val feed = FakeFeed()
    openShop(server, live, feed)
    press("Watch Magpie")
    hear(feed, CameraEvent.Said(standing("m2", state = CameraState.REFUSED, message = "The printer ended the camera's connection right after the sign-in, most likely because the access code is wrong.")))
    onNodeWithText("Access code refused").assertExists()
    shot("63-camera-refused")
    assertEquals(0, server.cameraTried.size)
    onNodeWithText("Try again").performClick()
    waitForIdle()
    assertEquals(listOf("m2"), server.cameraTried)
    assertEquals(listOf("m2", "m2"), feed.watched)
    hear(feed, CameraEvent.Said(standing("m2", CameraKind.VIDEO, CameraState.OFF_ON_PRINTER, "The printer says its camera is off for the local network.")))
    onNodeWithText("Camera off on the printer").assertExists()
    onNodeWithText("LAN Mode Liveview", substring = true).assertExists()
    hear(feed, CameraEvent.Said(standing("m2", state = CameraState.PAUSED, message = "Paused after 1h.")))
    onNodeWithText("Keep watching").performClick()
    waitForIdle()
    assertEquals(listOf("m2"), server.cameraTried, "a pause is no trouble to try again")
    assertEquals(3, feed.watched.size)
  }

  @Test
  fun `a camera that sends video is shown as video, or said to be beyond this computer`() = runDesktopComposeUiTest(1280, 900) {
    val server = watchedShop().apply {
      cameras["m2"] = standing("m2", CameraKind.VIDEO, CameraState.LIVE, "Live video.")
      still = { CameraPicture(DrawnVideo.pieces[0] + DrawnVideo.pieces[1], System.currentTimeMillis(), null) }
    }
    val live = FakeLive()
    val feed = FakeFeed()
    openShop(server, live, feed)
    hear(live) { say(told("m1", atPrint, code = "PD-TEST1-1")); say(told("m2", resting)); say(told("m3", resting)) }
    onNodeWithContentDescription("What the camera of Magpie saw").assertExists()
    press("Watch Magpie")
    fun start() = arrayOf(CameraEvent.Said(standing("m2", CameraKind.VIDEO, CameraState.LIVE)), CameraEvent.Video(640, 360), CameraEvent.Part(DrawnVideo.pieces[0]))
    hear(feed, *start(), *DrawnVideo.pieces.subList(1, 12).map { CameraEvent.Part(it) }.toTypedArray())
    waitUntil { videoDecoded == 11 + 2 }
    waitForIdle()
    onNodeWithContentDescription("What the camera of Magpie sees").assertExists()
    onAllNodesWithTextCompat("Live").assertCountEquals(2) // with the connection's own in the window's bar
    shot("65-camera-live-video")

    playsVideo = false
    hear(feed, *start())
    onNodeWithText("This computer cannot play the camera's video").assertExists()
    playsVideo = true
    hear(feed, *start(), CameraEvent.Part(DrawnVideo.pieces[1]))
    onNodeWithText("This computer cannot play the camera's video").assertDoesNotExist()
  }

  @Test
  fun `a job's printing row opens its machine's camera`() = runDesktopComposeUiTest(1440, 900) {
    val server = watchedShop()
    val live = FakeLive()
    val feed = FakeFeed()
    openShop(server, live, feed)
    hear(live) { say(told("m1", atPrint, code = "PD-TEST1-1")); say(told("m2", resting)); say(told("m3", resting)) }
    press("Jobs")
    press("Open job Gift set")
    shot("64-camera-job-row")
    onAllNodesWithTextCompat("Watch").assertCountEquals(1)
    onNodeWithText("Watch").performClick()
    waitForIdle()
    assertEquals(listOf("m1"), feed.watched)
    hear(feed, CameraEvent.Said(standing("m1", state = CameraState.LIVE)), CameraEvent.Part(DrawnScene.jpeg(21)))
    onNodeWithContentDescription("What the camera of Heron sees").assertExists()
  }

  // The live connection (D110)

  private fun ComposeUiTest.hear(live: FakeLive, what: FakeLive.() -> Unit) {
    live.what()
    waitForIdle()
  }

  @Test
  fun `a job that changed is read once and shown, with no clock asking while the connection is up`() = runComposeUiTest {
    val server = FakeServer()
    val live = FakeLive()
    openProject(services(server, live = live))
    onNodeWithText("Connected").assertExists()
    hear(live) { connect() }
    onNodeWithText("Connected · live").assertExists()
    makeJob()
    press("Open job Pocket Case · Black, Gold")
    val lists = server.listReads.get()
    mainClock.advanceTimeBy(65_000)
    waitForIdle()
    assertEquals(lists, server.listReads.get())

    server.change("job1", "job1-1") { it.copy(status = PrintStatus.PRINTING, statusSource = StatusSource.MACHINE, progress = 37) }
    waitForIdle()
    onNodeWithText("Printing 37%").assertDoesNotExist()
    server.jobReads.clear()
    hear(live) { say(LiveMessage.JobChanged("job1", "p1")) }
    onNodeWithText("Printing 37%").assertExists()
    assertEquals(listOf("job1"), server.jobReads)
    assertEquals(lists, server.listReads.get())
    shot("40-live")

    // Deleted elsewhere.
    server.made.clear()
    hear(live) { say(LiveMessage.JobChanged("job1", "p1", deleted = true)) }
    onNodeWithText("This job is no longer on the server.").assertExists()
  }

  @Test
  fun `when the connection drops the jobs are asked for by a clock, and all is read again when it is back`() = runComposeUiTest {
    val server = FakeServer()
    val live = FakeLive()
    openProject(services(server, live = live))
    hear(live) { connect() }
    makeJob()
    hear(live) { drop() }
    onNodeWithText("Reconnecting…").assertExists()
    shot("41-reconnecting")
    val lists = server.listReads.get()
    mainClock.advanceTimeBy(16_000)
    waitForIdle()
    assertTrue(server.listReads.get() > lists)

    // What happened meanwhile is not told of again: it is there because everything is read.
    val before = server.listReads.get()
    server.change("job1", "job1-1") { it.copy(status = PrintStatus.ATTENTION, message = "Stopped") }
    server.project = server.project.copy(name = "Pocket Case II")
    hear(live) { connect() }
    assertTrue(server.listReads.get() > before)
    onNodeWithText("Case and lid: Stopped", substring = true).assertExists()
    assertTrue(onAllNodesWithTextCompat("Pocket Case II").fetchSemanticsNodes().isNotEmpty())
    val after = server.listReads.get()
    mainClock.advanceTimeBy(65_000)
    waitForIdle()
    assertEquals(after, server.listReads.get())
    assertEquals(1, live.listeners)
  }

  @Test
  fun `a print set back to slicing elsewhere is sliced here when it is this computer's, and left alone when not`() = runComposeUiTest {
    val server = FakeServer()
    val live = FakeLive()
    openProject(services(server, live = live))
    hear(live) { connect() }
    makeJob()
    assertEquals(PrintStatus.READY, server.made.single().prints[0].status)
    server.change("job1", "job1-1") { it.copy(status = PrintStatus.SLICING, slice = null) }
    hear(live) { say(LiveMessage.JobChanged("job1", "p1")) }
    assertEquals(PrintStatus.READY, server.made.single().prints[0].status)

    val theirs = server.createPrintJob(server.asked.single())
    val sliced = slices.size
    hear(live) { say(LiveMessage.JobChanged(theirs.id, "p1")) }
    assertEquals(PrintStatus.SLICING, server.made[1].prints[0].status)
    assertEquals(sliced, slices.size)
  }

  @Test
  fun `what a machine says is shown as it says it, and no machine is read for it`() = runDesktopComposeUiTest(1280, 820) {
    val server = twoMachines()
    val live = FakeLive()
    openProject(services(server, presets = printers(), live = live))
    fun says(id: String, state: PrinterState, later: Long = 1) = LiveMessage.MachineStatusChanged(MachineStatus(id, id, readAt + later, state, null))
    hear(live) {
      connect()
      say(says("m1", state()))
      say(says("m2", state()))
    }
    onNodeWithText("machines live").assertExists()
    server.lookedAt.clear()
    server.statusReads.clear()
    press("Machines")
    openSetup()
    assertEquals(emptyList(), server.statusReads)
    onAllNodesWithTextCompat("Live").assertCountEquals(2)
    onAllNodesWithTextCompat("Idle").assertCountEquals(2)
    hear(live) { say(says("m2", state(activity = PrinterActivity.PRINTING, progress = 43, minutes = 75), 2)) }
    onNodeWithText("Printing 43%, 1h 15m left").assertExists()
    shot("42-machines-live")

    // The dialog's choices too.
    press("Open Pocket Case")
    onNodeWithText("New job").performClick()
    waitForIdle()
    press("Machine for Case and lid")
    assertMachine("Right P1S", "Printing 43%, 1h 15m left")
    hear(live) { say(says("m2", state(activity = PrinterActivity.PRINTING, progress = 44, minutes = 74), 3)) }
    assertMachine("Right P1S", "Printing 44%, 1h 14m left")
    assertEquals(emptyList(), server.lookedAt)
    assertEquals(emptyList(), server.statusReads)
  }

  @Test
  fun `a machine that is added is in the list at once, and Refresh and Reload still read`() = runComposeUiTest {
    val server = twoMachines()
    val live = FakeLive()
    val services = services(server, presets = printers(), live = live)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    hear(live) { connect(); for (id in listOf("m1", "m2")) say(LiveMessage.MachineStatusChanged(MachineStatus(id, id, readAt, state(), null))) }
    press("Machines")
    openSetup()
    server.statusReads.clear()
    server.kept!! += machine("m3", "Bench P1S", p1s)
    hear(live) { say(LiveMessage.MachinesChanged) }
    onNodeWithText("Bench P1S").assertExists()
    // Nothing was told of it yet, so it is asked about.
    assertEquals(listOf("m3"), server.statusReads.distinct())
    server.statusReads.clear()
    press("Refresh Left P1S")
    assertEquals(listOf("m1"), server.statusReads)
    onNodeWithText("Reload").performClick()
    waitForIdle()
    assertEquals(setOf("m1", "m2", "m3"), server.statusReads.toSet())
  }

  @Test
  fun `a spool put in while the check is open is seen there`() = runComposeUiTest {
    val server = FakeServer().apply { machines = { listOf(read("Left", state(tray(0, "PLA", "#161616")))) } }
    val live = FakeLive()
    val sent = Sent()
    openProject(services(server, sent, live = live))
    hear(live) { connect() }
    makeJob()
    press("Open job Pocket Case · Black, Gold")
    press("Send Case and lid")
    assertFit("2, Gold", "Same material, different color")
    onNodeWithText("Idle · live").assertExists()
    hear(live) { say(LiveMessage.MachineStatusChanged(read("Left", state(tray(0, "PLA", "#161616"), tray(1, "PLA", "#C9A24A"))).copy(readAtEpochMillis = readAt + 1))) }
    assertFit("2, Gold", "Loaded · AMS 1, slot 2")
    // It informs, and ticks nothing.
    assertTicksDecide(sent)
  }

  @Test
  fun `a token that is refused ends the connection and is said as anywhere else`() = runComposeUiTest {
    val server = FakeServer()
    val live = FakeLive()
    val services = services(server, live = live)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    hear(live) { connect() }
    server.token = "pd_revoked"
    hear(live) { refuse() }
    onNodeWithText("Token not accepted").assertExists()
    onNodeWithText("the server did not accept the token").assertExists()
    onNodeWithText("Disconnect").assertIsEnabled()
  }

  private fun news(id: String, kind: NotificationKind, message: String, print: Boolean = true) = LiveMessage.Notification(
    id, kind, "job1", "Pocket Case · Black, Gold", "p1", "job1-1".takeIf { print }, "Case and lid".takeIf { print }, 1.takeIf { print }, "Left P1S".takeIf { print }, message, 0,
  )

  @Test
  fun `each piece of news is shown once, as far as it is switched on, and leads to its job`() = runComposeUiTest {
    val server = FakeServer()
    val live = FakeLive()
    val notifier = FakeNotifier()
    val services = services(server, live = live, notifier = notifier)
    openProject(services)
    assertEquals(0, notifier.asked)
    hear(live) { connect() }
    assertEquals(1, notifier.asked)
    hear(live) {
      say(news("n1", NotificationKind.PRINT_FINISHED, "Finished printing"))
      say(news("n1", NotificationKind.PRINT_FINISHED, "Finished printing"))
      say(news("n2", NotificationKind.JOB_FINISHED, "All prints are done", print = false))
    }
    assertEquals(
      listOf(
        Note("n1", "Pocket Case · Black, Gold", "Case and lid, copy 1 on Left P1S: Finished printing", "job1"),
        Note("n2", "Pocket Case · Black, Gold", "All prints are done", "job1"),
      ),
      notifier.shown,
    )

    press("Notifications")
    onNodeWithText("A print is finished").performClick()
    waitForIdle()
    shot("43-notifications")
    onNodeWithText("Close").performClick()
    waitForIdle()
    makeJob()
    hear(live) {
      say(news("n3", NotificationKind.PRINT_FINISHED, "Finished printing"))
      say(news("n4", NotificationKind.PRINT_NEEDS_ATTENTION, "Stopped on the printer at 61%"))
    }
    // A job of one copy has no need to say which.
    assertEquals(listOf("n4" to "Case and lid on Left P1S: Stopped on the printer at 61%"), notifier.shown.drop(2).map { it.id to it.body })
    // On for someone who switched another off before there was such news. About several copies, it names none.
    hear(live) { say(LiveMessage.Notification("n5", NotificationKind.SLICE_FAILED, "job1", "Pocket Case · Black, Gold", "p1", null, "Case and lid", null, null, "Could not be sliced for P1S: It does not fit", 0)) }
    assertEquals("Case and lid: Could not be sliced for P1S: It does not fit", notifier.shown.last().body)
    press("Notifications")
    onNodeWithText("The server could not slice a plate").performClick()
    onNodeWithText("Close").performClick()
    hear(live) { say(news("n6", NotificationKind.SLICE_FAILED, "Could not be sliced for P1S")) }
    assertEquals("n5", notifier.shown.last().id)
    // The choice is there at the next launch.
    assertEquals(setOf(NotificationKind.PRINT_FINISHED, NotificationKind.SLICE_FAILED), services(server).notifications.off)

    notifier.press("job1")
    waitForIdle()
    assertNull(services.notifications.pressed)
    assertEquals(listOf("Jobs", "Pocket Case · Black, Gold"), services.chrome.crumbs)
  }

  @Test
  fun `notifications the Mac does not allow are said to be so where they are switched`() = runComposeUiTest {
    val live = FakeLive()
    openProject(services(FakeServer(), live = live, notifier = FakeNotifier(allows = false)))
    hear(live) { connect() }
    press("Notifications")
    onNodeWithText("macOS does not let Printdesk show notifications. Allow them in System Settings, under Notifications.").assertExists()
    shot("44-notifications-refused")
  }

  // Parts of a plate (D125)

  private val lidOnly = listOf(PlatePart("Lid insert"))

  @Test
  fun `one part of a plate is printed without the others, in every place that names the print`() = runDesktopComposeUiTest(1280, 900) {
    val server = workshop().withInserts("Body insert", "Lid insert", "Clip", "Clip")
    val sent = Sent()
    val services = services(server, sent, presets = printers())
    openProject(services)
    onNodeWithText("New job").performClick()
    waitForIdle()
    press("Print Case and lid")
    onNodeWithText("All 4 parts").assertExists()
    press("Choose the parts of Inserts")
    for (each in listOf("Body insert", "Clip (1)", "Clip (2)")) press("Print $each of Inserts")
    onNodeWithContentDescription("Print Lid insert of Inserts").assertIsOn()
    onNodeWithContentDescription("Print Clip (2) of Inserts").assertIsOff()
    onNodeWithText("Lid insert only").assertExists()
    Thread.sleep(300)
    waitForIdle()
    shot("70-new-job-parts")
    // Only the lid insert is in the Logo's color, so the Body's is not asked for.
    assertEquals(0, onAllNodes(androidx.compose.ui.test.hasText("PLA Basic Black")).fetchSemanticsNodes().size)
    assertEquals("j2 v1-o1", server.meshed.last())
    assertEquals(lidOnly, server.estimated.last().plates.single().parts)

    onNodeWithText("Create job").performClick()
    waitForIdle()
    assertEquals(lidOnly, server.asked.single().plates.single().parts)
    assertEquals(listOf("Gold"), server.made.single().slots.map { it.colorName })
    press("Open job Pocket Case · Gold")
    onAllNodesWithTextCompat("Inserts · Lid insert only").onFirst().assertExists()
    onNodeWithText("Prints Lid insert. Leaves out Body insert, Clip (1), Clip (2).").assertExists()
    Thread.sleep(300)
    waitForIdle()
    shot("71-job-page-parts")
    press("Send Inserts · Lid insert only")
    onNodeWithText("Before you send Inserts · Lid insert only").assertExists()
    onAllNodesWithTextCompat("Prints Lid insert. Leaves out Body insert, Clip (1), Clip (2).").onLast().assertExists()
    shot("72-check-parts")
    onNodeWithText("Tick all").performClick()
    waitForIdle()
    onNodeWithText("Open in Bambu Connect").performClick()
    waitForIdle()
    assertEquals("Pocket Case - Inserts - Lid insert only PD-TEST1-1.gcode.3mf", sent.files.single().name)

    press("Jobs")
    onNodeWithText("Inserts · Lid insert only").assertExists()
    press("Show the prints of Pocket Case · Gold")
    onNodeWithText("Lid insert only").assertExists()
    shot("73-job-rows-parts")
    press("Open job Pocket Case · Gold")
    onNodeWithText("Duplicate").performClick()
    waitForIdle()
    onNodeWithText("Create job").performClick()
    waitForIdle()
    assertEquals(server.asked[0].plates, server.asked[1].plates)
  }

  @Test
  fun `a plate with its last part unticked is left out, and has all of them when it is ticked again`() = runDesktopComposeUiTest(1280, 900) {
    val server = FakeServer().withInserts("Body insert", "Lid insert")
    openProject(services(server, presets = printers()))
    onNodeWithText("New job").performClick()
    waitForIdle()
    // There is nothing to choose where the server names no more than one.
    onNodeWithContentDescription("Choose the parts of Case and lid").assertDoesNotExist()
    press("Choose the parts of Inserts")
    press("Print Body insert of Inserts")
    press("Print Lid insert of Inserts")
    onNodeWithText("Left out").assertExists()
    onNodeWithContentDescription("Print Inserts").assertIsOff()
    press("Print Inserts")
    onNodeWithText("All 2 parts").assertExists()

    press("Choose the parts of Inserts")
    press("Print Body insert of Inserts")
    // Leaving the plate out and taking it back is no reason to forget what was chosen on it.
    press("Print Inserts")
    press("Print Inserts")
    onNodeWithText("Lid insert only").assertExists()
    press("Print all parts of Inserts")
    onNodeWithText("Create job").performClick()
    waitForIdle()
    assertEquals(listOf(null, null), server.asked.single().plates.map { it.parts })
  }

  @Test
  fun `a server too old to leave parts out is said to be, and nothing is made`() = runDesktopComposeUiTest(1280, 900) {
    val server = FakeServer().withInserts("Body insert", "Lid insert").apply { knowsParts = false }
    openProject(services(server, presets = printers()))
    onNodeWithText("New job").performClick()
    waitForIdle()
    press("Choose the parts of Inserts")
    press("Print Body insert of Inserts")
    onNodeWithText("Create job").performClick()
    waitForIdle()
    onNodeWithText("The job was not created: this server cannot print only some parts of a plate yet. Update it, or tick them all.").assertExists()
    press("Print all parts of Inserts")
    onNodeWithText("Create job").performClick()
    waitForIdle()
    assertEquals(1, server.made.size)
  }

  @Test
  fun `a duplicate for a newer version keeps the parts it knows by name, and says what it could not`() = runDesktopComposeUiTest(1280, 900) {
    val server = FakeServer().withInserts("Body insert", "Lid insert", "Clip")
    fun make(vararg parts: String) = server.createPrintJob(CreatePrintJob("p1", parts.joinToString(), 1, listOf(PlateCopies("Inserts", listOf(CopiesOn(1, null, "p1s")), parts.map { PlatePart(it) }))))
    make("Lid insert", "Clip")
    make("Clip")
    server.withInserts("Body insert", "Lid insert", "Hook", versionId = "v2")
    openProject(services(server, presets = printers()))
    press("Open job Lid insert, Clip")
    onNodeWithText("Duplicate").performClick()
    waitForIdle()
    onNodeWithText("Inserts no longer has Clip, which this job printed.", substring = true).assertExists()
    onNodeWithText("Inserts has Hook now, which this job did not know. It is left out.", substring = true).assertExists()
    onNodeWithText("Lid insert only").assertExists()
    shot("74-duplicate-parts")
    onNodeWithText("Create job").performClick()
    waitForIdle()
    assertEquals(lidOnly, server.asked.last().plates.single().parts)

    press("Jobs")
    press("Open job Clip")
    onNodeWithText("Duplicate").performClick()
    waitForIdle()
    onNodeWithText("None of the parts this job printed of Inserts are in the project's newest version, so all of it is ticked.", substring = true).assertExists()
    onNodeWithText("All 3 parts").assertExists()
  }

  @Test
  fun `a machine's card says that a print is only part of its plate, while it prints and when it comes next`() = runDesktopComposeUiTest(1280, 860) {
    val server = shop().withInserts("Body insert", "Lid insert", "Clip")
    val parts = { printed: Int -> server.project.versions.last().jobs.first { it.name == "Inserts" }.objects.map { it.asPart }.let { all -> PlateParts(all.takeLast(printed), all.dropLast(printed)) } }
    val job = server.createPrintJob(CreatePrintJob("p1", "Lid insert for a friend", 1, listOf(PlateCopies("Inserts", listOf(CopiesOn(1, "m2")), lidOnly))))
    server.change(job.id, job.prints[0].id) { it.copy(status = PrintStatus.PRINTING, slice = PrintSlice(2400, 9.0, listOf(9.0), "b".repeat(64), "the server")) }
    server.change("job2", "job2-1") { it.copy(parts = parts(2)) }
    val live = FakeLive()
    openShop(server, live)
    hear(live) { say(told("m1", resting)); say(told("m2", atPrint, code = "PD-TEST4-1")); say(told("m3", resting)) }
    onNodeWithText("Pocket Case · Inserts · Lid insert only").assertExists()
    onNodeWithText("Inserts · 2 of 3 parts").assertExists()
    shot("75-machines-parts")
  }
}

@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.onAllNodesWithTextCompat(text: String) = onAllNodes(androidx.compose.ui.test.hasText(text))

/** The check's button that hands a print over. */
@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.handOffs() = onAllNodes(androidx.compose.ui.test.hasText("Open in Bambu Connect"))

private fun hasClickLabel(label: String) = SemanticsMatcher("has click label $label") { it.config.getOrNull(SemanticsActions.OnClick)?.label == label }
