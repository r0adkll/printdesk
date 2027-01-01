package app.printdesk.desktop.app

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
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import app.printdesk.desktop.DispatchDriver
import app.printdesk.desktop.PresetLibrary
import app.printdesk.desktop.PresetServer
import app.printdesk.desktop.PresetSync
import app.printdesk.desktop.SlicerNotFound
import app.printdesk.model.Preset
import app.printdesk.model.PresetVersion
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrinter
import app.printdesk.model.SavedPreset
import app.printdesk.desktop.MachineServer
import app.printdesk.desktop.MachineUnread
import app.printdesk.desktop.PrintdeskApi
import app.printdesk.desktop.ServerRefusal
import app.printdesk.desktop.SliceFailed
import app.printdesk.desktop.SlicedJob
import app.printdesk.desktop.SlicerEngine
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
import app.printdesk.status.PrinterState
import app.printdesk.status.StatusProblem
import app.printdesk.status.Tray
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import app.printdesk.desktop.ProjectEditor
import app.printdesk.model.Material
import app.printdesk.model.Recipe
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
import kotlinx.serialization.json.JsonObject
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

  private inner class FakeServer(var ready: Boolean = true, val projects: Boolean = true, val logoFirst: Boolean = false) : PrintdeskApi, ProjectEditor, MachineServer {
    val goodToken = "pd_good"
    var token = ""
    private val version = ProjectVersion("v1", 2, "t", 0, listOf(Slot("s1", 1, "Body"), Slot("s2", 2, "Logo")), listOf(Job("j1", 1, "Case and lid", emptyMap(), emptyList()), Job("j2", 2, "Inserts", emptyMap(), emptyList())))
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
    override fun recipes() = listOf(Recipe("r1", "Case"), Recipe("r2", "TPU insert"))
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
    val packaged = mutableListOf<ResolveRequest>()
    override fun resolve(projectId: String, request: ResolveRequest): Resolution {
      resolved = request
      val body = if (request.colorway == "cw1") purple else black
      return Resolution(
        "v1", listOf(ResolvedJob("j1", "Case and lid", p2s), ResolvedJob("j2", "Inserts", p2s)),
        listOf(ResolvedSlot("s1", "Body", body), ResolvedSlot("s2", "Logo", gold)),
        emptyList(), if (ready) emptyList() else listOf("plate 'Inserts' has no recipe"), ready,
      )
    }
    override fun jobPackage(projectId: String, jobId: String, request: ResolveRequest): JobPackage {
      packaged += request
      val body = if (request.colorway == "cw1") purple else black
      return JobPackage(
        jobId, if (jobId == "j1") "Case and lid" else "Inserts", jobId.repeat(32), 1, p2s, PresetRef("m", "P2S", 1), PresetRef("p", "Case", 1),
        // Positions say where each is loaded; the order they are listed in need not follow them.
        filaments ?: listOf(PackageFilament(1, "Body", body, "PLA Basic", PresetRef("f", "PLA", 1)), PackageFilament(2, "Logo", gold, "PLA Basic", PresetRef("f", "PLA", 1))).let { if (logoFirst) it.reversed() else it },
      )
    }
    /** What each job prints with, in place of a body and a logo. */
    var filaments: List<PackageFilament>? = null
    /** Answers what the machines of a printer say, and which printers were asked about. */
    var machines: () -> List<MachineStatus>? = { emptyList() }
    val lookedAt = mutableListOf<String>()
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

    override fun file(hash: String) = ByteArray(0)
    /** A slab in the Body slot with a small block of the Logo slot on it; asked for per job. */
    val meshed = mutableListOf<String>()
    var models = true
    var meshFails: String? = null
    override fun mesh(projectId: String, jobId: String): ByteArray? {
      meshed += jobId
      meshFails?.let { throw ServerRefusal(500, it) }
      if (!models) return null
      fun box(slot: String, x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float) = app.printdesk.model.MeshPart(
        slot, floatArrayOf(x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1),
        intArrayOf(0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7, 0, 1, 5, 0, 5, 4, 1, 2, 6, 1, 6, 5, 2, 3, 7, 2, 7, 6, 3, 0, 4, 3, 4, 7),
      )
      return app.printdesk.model.MeshPack.encode(listOf(box("s1", 0f, 0f, 0f, 60f, 40f, 8f), box("s2", 20f, 12f, 8f, 40f, 28f, 10f)))
    }
    override fun flattenedPreset(ref: PresetRef) = JsonObject(emptyMap())
    override fun preview(projectId: String, jobId: String?, request: ResolveRequest): ByteArray {
      pictured = request
      val body = project.options.firstOrNull { it.slot == "Body" }
      val chosen = colors().firstOrNull { it.id == (request.choices[body?.name] ?: project.colorways.firstOrNull { it.id == request.colorway }?.choices?.get(body?.name)) }
      return png(chosen?.hex?.removePrefix("#")?.toInt(16) ?: if (request.colorway == "cw1") 0x5B2A86 else 0x161616)
    }
  }

  private class Sent : DispatchDriver {
    val jobs = mutableListOf<String>()
    override val name = "Bambu Connect"
    override fun send(job: SlicedJob) { jobs += job.job.jobName }
  }

  /** Stands in for the server's presets and printers. */
  private class FakePresets : PresetServer {
    val saved = LinkedHashMap<String, MutableList<SavePreset>>()
    val printers = mutableListOf<Printer>()
    var refuse: String? = null
    override fun presets() = saved.map { (id, versions) -> Preset(id, versions.last().kind, versions.last().name, "bambu", versions.size, "ACME 01.00", 0) }
    override fun version(presetId: String, number: Int) = saved.getValue(presetId)[number - 1].let { PresetVersion(number, it.systemBase, 0, it.document, it.flattened) }
    override fun save(preset: SavePreset): SavedPreset {
      if (preset.name == refuse) throw ServerRefusal(422, "the server would not take it")
      val id = "${preset.kind}/${preset.name}"
      val versions = saved.getOrPut(id) { mutableListOf() }
      val changed = versions.lastOrNull()?.let { it.flattened != preset.flattened || it.document != preset.document } ?: true
      if (changed) versions += preset
      return SavedPreset(presets().first { it.id == id }, changed)
    }
    override fun printers() = printers.toList()
    override fun addPrinter(printer: SavePrinter) = Printer("printer-${printers.size + 1}", printer.name, printer.model, printer.machinePreset).also { printers += it }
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
      val saved = app.printdesk.model.Material(id ?: "material-${++made}", material.name, material.type, material.presets)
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
    server: FakeServer, sent: Sent = Sent(), failSlice: Boolean = false, presets: FakePresets = FakePresets(), library: (() -> PresetLibrary)? = null,
    materials: FakeMaterials = FakeMaterials(presets), warnings: List<String> = emptyList(), vault: TokenVault = FakeVault(),
    // Inline, so a screen has settled by the time the test looks at it.
    io: CoroutineContext = Dispatchers.Unconfined,
  ) = Services(
    apiFor = { server.also { s -> s.token = it.token } },
    presetsFor = { presets },
    materialsFor = { materials },
    editorFor = { server },
    machinesFor = { server },
    library = library ?: slicer(),
    slicer = SlicerEngine { job, _, workDir ->
      if (failSlice) throw SliceFailed("${job.jobName} could not be sliced for ${job.printer.name}: it does not fit")
      SlicedJob(job.copy(warnings = warnings), File(workDir, "${job.jobName}.gcode.3mf"), if (job.jobId == "j1") 13985 else 1500, listOf(140.19, 3.06), rearranged = job.jobId == "j2")
    },
    driver = sent,
    store = ConnectionStore(File(root, "connection.json"), vault),
    workRoot = File(root, "work"),
    io = io,
  )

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

  @Test
  fun `a project is sliced in a chosen colorway and each job handed to the printer app`() = runComposeUiTest {
    val sent = Sent()
    val services = services(FakeServer(), sent)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()

    onNodeWithText("Black").assertExists()
    onNodeWithText("Slice 2 plates").assertIsEnabled()
    shot("4-project")

    onNodeWithContentDescription("Colorway: Royal").performClick()
    waitForIdle()
    onNodeWithText("Royal Purple").assertExists()

    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()
    onNodeWithText("3h 53m").assertExists()
    // The inspector turns to what to load, per job.
    onNodeWithText("LOAD FOR CASE AND LID").assertExists()
    assertEquals(2, onAllNodesWithTextCompat("PLA Basic · Body").fetchSemanticsNodes().size)
    assertEquals(2, onAllNodesWithTextCompat("140.2 g").fetchSemanticsNodes().size)
    // And the jobs are in the queue, whatever screen is in front.
    onNodeWithContentDescription("Queue").performClick()
    waitForIdle()
    onNodeWithContentDescription("Remove Case and lid").assertExists()
    onNodeWithContentDescription("Remove Inserts").assertExists()
    onNodeWithContentDescription("Remove the run Pocket Case, Royal").assertExists()
    shot("5-queue")
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    onNodeWithContentDescription("Colorway: Royal").performClick()
    waitForIdle()
    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()
    onNodeWithText("Parts were placed again to fit this printer.").assertExists()
    assertEquals(emptyList(), sent.jobs)
    shot("6-sliced")
    assertEquals(2, handOffs().fetchSemanticsNodes().size)
  }

  @Test
  fun `a run chooses its variant and a slot's color for itself, over the colorway's`() = runComposeUiTest {
    val server = FakeServer()
    server.project = server.project.copy(
      options = listOf(
        ProjectOption("Body color", OptionKind.COLOR, slot = "Body", materials = listOf("mat"), defaultColor = "c1"),
        ProjectOption("Variant", OptionKind.SHAPE, choices = listOf(ShapeChoice("Carts", listOf("Case and lid")), ShapeChoice("Slim", listOf("Inserts"))), defaultChoice = "Carts"),
      ),
      colorways = listOf(Colorway("cw1", "Royal", mapOf("Body color" to "c3", "Variant" to "Carts"))),
    )
    val services = services(server)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    // The default variant is marked, and the colorway's once that is chosen.
    onNodeWithContentDescription("Variant: Carts").assertIsSelected()
    onNodeWithContentDescription("Colorway: Royal").performClick()
    waitForIdle()

    onNodeWithContentDescription("Variant: Slim").performClick()
    waitForIdle()
    onNodeWithContentDescription("Variant: Slim").assertIsSelected()
    assertEquals(ResolveRequest(colorway = "cw1", choices = mapOf("Variant" to "Slim")), server.resolved)
    onNodeWithContentDescription("Body color").performClick()
    waitForIdle()
    onNodeWithContentDescription("Pick Gold").performClick()
    waitForIdle()
    val asked = ResolveRequest(colorway = "cw1", choices = mapOf("Variant" to "Slim", "Body color" to "c2"))
    assertEquals(asked, server.resolved)
    shot("18-print-choices")

    // Slicing asks for the same, and the queue says what it was.
    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()
    assertEquals(listOf(asked, asked), server.packaged)
    onNodeWithContentDescription("Queue").performClick()
    waitForIdle()
    onNodeWithContentDescription("Remove the run Pocket Case, Royal · Slim · Gold").assertExists()

    // Another colorway starts again from its own answers.
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    onNodeWithContentDescription("Colorway: The defaults").performClick()
    waitForIdle()
    assertEquals(ResolveRequest(), server.resolved)
  }

  @Test
  fun `with more than one printer a job can be given one, and that is what is sliced for`() = runComposeUiTest {
    val server = FakeServer()
    val presets = FakePresets()
    presets.printers += listOf(p2s, Printer("p1s", "P1S", "Bambu Lab P1S", "m2"))
    val services = services(server, presets = presets)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    // Left alone, the server picks, and the chip it picked says so.
    for (job in listOf("Inserts", "Case and lid")) assertChosen(job, "P2S", auto = true)
    onNodeWithContentDescription("Let the server pick").assertDoesNotExist()

    onNodeWithContentDescription("Print Inserts on P1S").performClick()
    waitForIdle()
    assertEquals(ResolveRequest(printers = mapOf("Inserts" to "p1s")), server.resolved)
    assertChosen("Inserts", "P1S", auto = false)
    assertChosen("Case and lid", "P2S", auto = true)
    shot("19-pick-printer")
    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()
    assertEquals(mapOf("Inserts" to "p1s"), server.packaged.last().printers)

    // The choice is still there after a look at the queue.
    onNodeWithContentDescription("Queue").performClick()
    waitForIdle()
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    assertChosen("Inserts", "P1S", auto = false)
    assertEquals(ResolveRequest(printers = mapOf("Inserts" to "p1s")), server.resolved)

    // Sliced, the printer can still be changed: that puts the slice aside and the job is sliced for the other.
    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()
    assertEquals(2, handOffs().fetchSemanticsNodes().size)
    onNodeWithContentDescription("Print Case and lid on P1S").performClick()
    waitForIdle()
    assertEquals(0, handOffs().fetchSemanticsNodes().size)
    assertEquals(ResolveRequest(printers = mapOf("Inserts" to "p1s", "Case and lid" to "p1s")), server.resolved)
    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()
    assertEquals(mapOf("Inserts" to "p1s", "Case and lid" to "p1s"), server.packaged.last().printers)
    onAllNodes(hasContentDescription("Let the server pick"))[0].performClick()
    waitForIdle()
    assertChosen("Case and lid", "P2S", auto = true)

    // Back to the server's pick.
    onNodeWithContentDescription("Colorway: Royal").performClick()
    waitForIdle()
    onNodeWithContentDescription("Let the server pick").performClick()
    waitForIdle()
    assertEquals(ResolveRequest(colorway = "cw1"), server.resolved)
    assertEquals(RunChoices(colorway = "cw1"), services.runChoices["p1"])

    // Pressing the chip the server picked makes it the person's own.
    onNodeWithContentDescription("Print Inserts on P2S").performClick()
    waitForIdle()
    assertChosen("Inserts", "P2S", auto = false)
    assertEquals(ResolveRequest(colorway = "cw1", printers = mapOf("Inserts" to p2s.id)), server.resolved)
  }

  /** A job's name in the tray: the same words are also on the model's tab for that job, which can be pressed. */
  private fun ComposeUiTest.jobName(job: String) = onNode(androidx.compose.ui.test.hasText(job) and !androidx.compose.ui.test.hasClickAction())

  /** Which chip of a job is chosen, and whether it says that the server chose it. */
  private fun ComposeUiTest.assertChosen(job: String, printer: String, auto: Boolean) {
    val chosen = onAllNodes(hasContentDescription("Print $job on ", substring = true) and androidx.compose.ui.test.isSelected()).fetchSemanticsNodes().single()
    assertEquals(listOf("Print $job on $printer"), chosen.config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription])
    assertEquals(listOfNotNull(printer, "AUTO".takeIf { auto }), chosen.config[androidx.compose.ui.semantics.SemanticsProperties.Text].map { it.text })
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
    onNodeWithContentDescription("Queue").performClick()
    waitForIdle()
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    assertOnPicture()
    assertEquals(listOf("j1"), server.meshed)
    assertEquals(RunChoices(picture = true), services.runChoices["p1"])
    // And at the next launch.
    services.keep()
    assertEquals(RunChoices(picture = true), services.runs.load("https://printdesk.test")?.second?.get("p1"))

    onNodeWithText("3D").performClick()
    awaitText(turning)
    assertEquals(RunChoices(), services.runChoices["p1"])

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
    assertEquals(RunChoices(), services.runChoices["p1"])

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
  fun `sending opens one job and says what to do next`() = runComposeUiTest {
    val sent = Sent()
    val server = FakeServer()
    val services = services(server, sent)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()

    sendThroughCheck(0)

    assertEquals(listOf("Case and lid"), sent.jobs)
    onNodeWithText("Open again").assertExists()
    onNodeWithText("In Bambu Connect, choose the printer and start it there.").assertExists()
    shot("7-sent")
  }

  /** Presses the hand-off of the job at [index] among those not sent, ticks every filament, and confirms. */
  private fun ComposeUiTest.sendThroughCheck(index: Int) {
    handOffs()[index].performClick()
    waitForIdle()
    onNodeWithText("Tick all").performClick()
    waitForIdle()
    // The dialog is the newest layer, so its button is the last with this label.
    handOffs().onLast().performClick()
    waitForIdle()
  }

  @Test
  fun `a job is sent only after each filament is ticked as loaded, and a sent one opens again at once`() = runComposeUiTest {
    val sent = Sent()
    val services = services(FakeServer(), sent, warnings = listOf("Purge volumes are placeholders."))
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()

    // The second job's parts were placed again, so its check has every kind of line.
    handOffs()[1].performClick()
    waitForIdle()
    val confirm = { handOffs().onLast() }
    onNodeWithText("Before you send Inserts").assertExists()
    onNodeWithText("Sliced for P2S · 25m · 143.3 g").assertExists()
    // Both lines are on the page behind as well: the warning once for each job, the other under its row.
    assertEquals(3, onAllNodesWithTextCompat("Purge volumes are placeholders.").fetchSemanticsNodes().size)
    assertEquals(2, onAllNodesWithTextCompat("Parts were placed again to fit this printer.").fetchSemanticsNodes().size)
    onNodeWithText("Which printer it goes to is chosen in Bambu Connect.").assertExists()
    onNodeWithContentDescription("Not loaded: 1, Black").assertExists()
    onNodeWithContentDescription("Not loaded: 2, Gold").assertExists()
    confirm().assertIsNotEnabled()

    // One tick is not enough; both are, and taking one back is not again.
    onNodeWithContentDescription("Not loaded: 1, Black").performClick()
    waitForIdle()
    onNodeWithContentDescription("Loaded: 1, Black").assertIsSelected()
    confirm().assertIsNotEnabled()
    shot("21-preflight")
    onNodeWithContentDescription("Not loaded: 2, Gold").performClick()
    waitForIdle()
    confirm().assertIsEnabled()
    onNodeWithContentDescription("Loaded: 1, Black").performClick()
    waitForIdle()
    confirm().assertIsNotEnabled()
    onNodeWithText("Tick all").performClick()
    waitForIdle()
    confirm().assertIsEnabled()

    // Cancelling sends nothing, and the ticks are gone the next time.
    onNodeWithText("Cancel").performClick()
    waitForIdle()
    onNodeWithText("Before you send Inserts").assertDoesNotExist()
    assertEquals(emptyList(), sent.jobs)
    handOffs()[1].performClick()
    waitForIdle()
    onNodeWithContentDescription("Not loaded: 1, Black").assertExists()
    confirm().assertIsNotEnabled()
    onNodeWithText("Tick all").performClick()
    waitForIdle()
    confirm().performClick()
    waitForIdle()
    onNodeWithText("Before you send Inserts").assertDoesNotExist()
    assertEquals(listOf("Inserts"), sent.jobs)

    // Sent once, it opens again without the check, here and in the queue.
    onNodeWithText("Open again").performClick()
    waitForIdle()
    assertEquals(listOf("Inserts", "Inserts"), sent.jobs)
    onNodeWithContentDescription("Queue").performClick()
    waitForIdle()
    onNodeWithText("Open again").performClick()
    waitForIdle()
    assertEquals(listOf("Inserts", "Inserts", "Inserts"), sent.jobs)
    // A job not sent yet is checked in the queue too.
    onNodeWithText("Open in Bambu Connect").performClick()
    waitForIdle()
    onNodeWithText("Before you send Case and lid").assertExists()
    onNodeWithText("Close").performClick()
    waitForIdle()
    assertEquals(3, sent.jobs.size)
  }

  private val readAt = 1_700_000_000_000

  private fun tray(position: Int, type: String?, hex: String?, unit: Int? = 0) = Tray(unit, position, isEmpty = false, materialType = type, colorHex = hex)

  private fun state(vararg trays: Tray, activity: PrinterActivity = PrinterActivity.IDLE, progress: Int? = null, minutes: Int? = null) = PrinterState(
    activity, activity.name, progress, minutes, null, null, null, emptyList(),
    trays.filter { it.unit != null }.groupBy { it.unit!! }.map { (id, held) -> AmsUnit(id, null, null, held) }, trays.filter { it.unit == null }, readAt,
  )

  private fun read(name: String, state: PrinterState) = MachineStatus("id-$name", name, readAt, state, null)
  private fun unread(name: String, message: String) = MachineStatus("id-$name", name, readAt, null, StatusProblem(StatusProblem.Kind.UNREACHABLE, message))

  /** Slices the project and opens the check of its first job. */
  private fun ComposeUiTest.openCheck(server: FakeServer, sent: Sent = Sent()) {
    val services = services(server, sent)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()
    handOffs()[0].performClick()
    waitForIdle()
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
    onNodeWithText("Printing 43%, 75 min left · read at ${timeOf(readAt)}").assertExists()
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
    handOffs()[0].performClick()
    waitForIdle()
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
  fun `a status call that never answers does not hold up ticking and sending`() = runComposeUiTest {
    val sent = Sent()
    val never = CountDownLatch(1)
    val stopped = CountDownLatch(1)
    val server = FakeServer().apply { machines = { try { never.await(); null } finally { stopped.countDown() } } }
    // Off the test's thread, as in the real app, or the wait would hold the test up.
    val services = services(server, sent, io = Dispatchers.IO)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    fun appears(text: String) = waitUntil(timeoutMillis = 10_000) { onAllNodesWithTextCompat(text).fetchSemanticsNodes().isNotEmpty() }
    start(services)
    waitUntil(timeoutMillis = 10_000) { onAllNodes(hasContentDescription("Open Pocket Case")).fetchSemanticsNodes().isNotEmpty() }
    onNodeWithContentDescription("Open Pocket Case").performClick()
    appears("Slice 2 plates")
    onNodeWithText("Slice 2 plates").performClick()
    waitUntil(timeoutMillis = 10_000) { handOffs().fetchSemanticsNodes().size == 2 }
    handOffs()[0].performClick()
    appears("Reading what is loaded…")
    onNodeWithText("Reading…").assertIsNotEnabled()
    onNodeWithContentDescription("Not loaded: 1, Black").performClick()
    onNodeWithContentDescription("Not loaded: 2, Gold").performClick()
    handOffs().onLast().assertIsEnabled()
    handOffs().onLast().performClick()
    waitUntil(timeoutMillis = 10_000) { sent.jobs == listOf("Case and lid") }
    // The closed check gave up waiting.
    waitUntil(timeoutMillis = 10_000) { stopped.count == 0L }
  }

  @Test
  fun `sliced jobs keep readable names in a narrow window, where the hand-off's label gives way`() {
    // The tests' usual window, the smallest the real one can be, and the size it opens at.
    for ((width, height, label) in listOf(Triple(1024, 768, "Open"), Triple(1120, 640, "Open"), Triple(1280, 820, "Open in Bambu Connect"))) {
      runDesktopComposeUiTest(width, height) {
        val presets = FakePresets()
        presets.printers += listOf(p2s, Printer("p1s", "P1S", "Bambu Lab P1S", "m2"))
        val services = services(FakeServer(), presets = presets)
        services.store.save(Connection("https://printdesk.test", "pd_good"))
        start(services)
        onNodeWithContentDescription("Open Pocket Case").performClick()
        waitForIdle()
        onNodeWithText("Slice 2 plates").performClick()
        waitForIdle()
        shot("22-sliced-$width")
        val name = jobName("Case and lid").fetchSemanticsNode().boundsInRoot
        assertTrue(name.width >= 140, "the name has ${name.width} at $width")
        assertEquals(2, onAllNodesWithTextCompat(label).fetchSemanticsNodes().size, "at $width")
        assertEquals(2, handOffs().fetchSemanticsNodes().size)
        handOffs()[0].performClick()
        waitForIdle()
        onNodeWithText("Before you send Case and lid").assertExists()
      }
    }
  }

  /** The grams on the same line as each showing of [color], to its right. */
  private fun ComposeUiTest.gramsBeside(color: String): List<String> {
    val weights = onAllNodes(androidx.compose.ui.test.hasText(" g", substring = true)).fetchSemanticsNodes()
    return onAllNodesWithTextCompat(color).fetchSemanticsNodes().map { name ->
      weights.filter { it.boundsInRoot.left > name.boundsInRoot.right }.minBy { kotlin.math.abs(it.boundsInRoot.center.y - name.boundsInRoot.center.y) }
        .config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
    }
  }

  @Test
  fun `each color shows its own grams, whatever order the package lists its filaments in`() = runComposeUiTest {
    // The stand-in slicer uses 140.19 g of the filament listed first, here the gold in position 2.
    val services = services(FakeServer(logoFirst = true))
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()
    assertEquals(listOf("140.2 g", "140.2 g"), gramsBeside("Gold"))
    assertEquals(listOf("3.1 g", "3.1 g"), gramsBeside("Black"))

    handOffs()[0].performClick()
    waitForIdle()
    onNode(hasContentDescription("Not loaded: 2, Gold") and androidx.compose.ui.test.hasText("140.2 g")).assertExists()
    onNode(hasContentDescription("Not loaded: 1, Black") and androidx.compose.ui.test.hasText("3.1 g")).assertExists()
    onNodeWithText("Cancel").performClick()
    waitForIdle()

    onNodeWithContentDescription("Queue").performClick()
    waitForIdle()
    assertEquals(listOf("140.2 g", "140.2 g"), gramsBeside("Gold"))
    assertEquals(listOf("3.1 g", "3.1 g"), gramsBeside("Black"))
  }

  @Test
  fun `the queue keeps sliced jobs across screens, a run at a time, and they are sent, shown and removed there`() = runComposeUiTest {
    val sent = Sent()
    val services = services(FakeServer(), sent)
    val shown = mutableListOf<String>()
    services.reveal = { shown += it.name }
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Queue").performClick()
    waitForIdle()
    onNodeWithText("Nothing sliced yet. Open a project and slice it; its plates wait here until you send them.").assertExists()
    onNodeWithText("No plates queued").assertExists()

    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()
    onNodeWithContentDescription("Queue").performClick()
    waitForIdle()
    // One run, with what it comes to, and what to load for each job.
    onNodeWithText("2 plates · 4h 18m · 286.5 g").assertExists()
    onNodeWithText("2 plates · 4h 18m of printing · 286.5 g").assertExists()
    assertEquals(2, onAllNodesWithTextCompat("PLA Basic · Body").fetchSemanticsNodes().size)
    sendThroughCheck(1)
    assertEquals(listOf("Case and lid"), sent.jobs)
    onNodeWithText("Sent").assertExists()
    onNodeWithText("Open again").assertExists()
    shot("5-queue-run")

    onNodeWithContentDescription("Show the file of Inserts").performClick()
    assertEquals(listOf("Inserts.gcode.3mf"), shown)
    onNodeWithText("Clear 1 sent plate").performClick()
    waitForIdle()
    assertEquals(listOf("Inserts"), services.queue.map { it.sliced.job.jobName })
    onNodeWithText("Open again").assertDoesNotExist()

    // A job is taken out on its own; and the run's project is a press away.
    onNodeWithContentDescription("Open project Pocket Case").performClick()
    waitForIdle()
    onNodeWithText("Slice 2 plates").assertExists()
    onNodeWithContentDescription("Queue").performClick()
    waitForIdle()
    onNodeWithContentDescription("Remove Inserts").performClick()
    waitForIdle()
    assertEquals(0, services.queue.size)
    onNodeWithText("No plates queued").assertExists()
  }

  @Test
  fun `the queue and a project's run choices are there at the next launch, for the same server only`() = runComposeUiTest {
    val server = FakeServer()
    val presets = FakePresets()
    presets.printers += listOf(p2s, Printer("p1s", "P1S", "Bambu Lab P1S", "m2"))
    val services = services(server, presets = presets)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    onNodeWithContentDescription("Colorway: Royal").performClick()
    waitForIdle()
    onNodeWithContentDescription("Print Inserts on P1S").performClick()
    waitForIdle()
    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()
    onNodeWithContentDescription("Queue").performClick()
    waitForIdle()
    sendThroughCheck(0)
    // The stand-in slicer writes no files; a real one would have left these.
    services.queue.forEach { it.sliced.file.apply { parentFile.mkdirs(); writeText("gcode") } }

    // The app, started again on the same folders.
    val again = services(server, presets = presets)
    again.session = again.open(Connection("https://printdesk.test", "pd_good"))
    assertEquals(listOf("Inserts" to true, "Case and lid" to false), again.queue.map { it.sliced.job.jobName to it.sent })
    assertEquals(listOf("Royal", "Royal"), again.queue.map { it.colorway })
    assertEquals(RunChoices(colorway = "cw1", printers = mapOf("Inserts" to "p1s")), again.runChoices["p1"])

    // A job whose sliced file is gone is not brought back; and another server sees none of it.
    again.queue.first().sliced.file.delete()
    val later = services(server, presets = presets)
    later.open(Connection("https://printdesk.test", "pd_good"))
    assertEquals(listOf("Case and lid"), later.queue.map { it.sliced.job.jobName })
    val elsewhere = services(server, presets = presets)
    elsewhere.open(Connection("https://other.test", "pd_good"))
    assertEquals(0, elsewhere.queue.size)
    assertEquals(emptyMap(), elsewhere.runChoices.toMap())
  }

  @Test
  fun `old slices are counted and cleared, but never one a queued job uses, and a project can be sliced anew`() = runComposeUiTest {
    val server = FakeServer()
    val services = services(server)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    // Two earlier slices on disk, and something that is not a slice at all.
    val stale = listOf("0123456789abcdef-printer", "fedcba9876543210-printer").map { File(services.workRoot, it).apply { mkdirs(); File(this, "old.gcode.3mf").writeBytes(ByteArray(1500)) } }
    val other = File(services.workRoot, "notes").apply { mkdirs() }
    start(services)
    onNodeWithContentDescription("Queue").performClick()
    waitForIdle()
    onNodeWithText("2 old slices on disk, 3 KB").assertExists()

    // Slicing puts jobs in the queue; their folders are not old.
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()
    val before = server.packaged.size
    onNodeWithText("Slice again").performClick()
    waitForIdle()
    assertEquals(before + 2, server.packaged.size)
    val queued = services.queue.map { it.sliced.file.parentFile.apply { mkdirs() } }
    onNodeWithContentDescription("Queue").performClick()
    waitForIdle()
    onNodeWithText("Clear old slices").performClick()
    waitForIdle()

    onNodeWithText("Cleared 2 old slices, 3 KB.").assertExists()
    assertEquals(listOf(false, false), stale.map { it.exists() })
    assertTrue(other.exists() && queued.all { it.exists() })
    onNodeWithText("Clear old slices").assertIsNotEnabled()
  }

  /** Puts the cursor at the end of the project's name and types over all of it. */
  private fun ComposeUiTest.typeName(name: String) {
    onNodeWithContentDescription("Project name").performTextClearance()
    onNodeWithContentDescription("Project name").performTextInput(name)
    waitForIdle()
  }

  @Test
  fun `renaming from the project page renames the title, the sidebar, the queue and the list`() = runComposeUiTest {
    val server = FakeServer()
    val services = services(server)
    openProject(services)
    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()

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
    assertEquals(listOf("Travel Case", "Travel Case"), services.queue.map { it.project })
    // The slice made under the old name is still on the page.
    assertEquals(2, handOffs().fetchSemanticsNodes().size)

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
  fun `set up, a slot is printed in a material and offers its colors, less the ones left out`() = runComposeUiTest {
    val server = FakeServer()
    setUp(server)
    // The first slot is in hand, and says what it needs. Slicing belongs to the other mode.
    onNodeWithContentDescription("Slot Body").assertIsSelected()
    assertEquals(2, onAllNodesWithTextCompat("needs a material").fetchSemanticsNodes().size)
    onNodeWithText("Slice 2 plates").assertDoesNotExist()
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
    val services = services(server, warnings = listOf(warning))
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    onNodeWithText("$turning · the green post is where the seam is hidden").assertExists()
    shot("33-seam-model")

    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()
    assertEquals(2, onAllNodesWithTextCompat(warning).fetchSemanticsNodes().size)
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

  @Test
  fun `a project that is not ready says what is missing and cannot be sliced`() = runComposeUiTest {
    val services = services(FakeServer(ready = false))
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()

    onNodeWithText("• plate 'Inserts' has no recipe").assertExists()
    onNodeWithText("Slice 2 plates").assertIsNotEnabled()
    shot("8-not-ready")
  }

  @Test
  fun `a failed slice shows the slicer's reason`() = runComposeUiTest {
    val services = services(FakeServer(), failSlice = true)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
    onNodeWithText("Slice 2 plates").performClick()
    waitForIdle()

    onNodeWithText("Case and lid could not be sliced for P2S: it does not fit").assertExists()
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
    onNodeWithText("not found (needed by 'Orphan')", substring = true).assertExists()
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

  private fun ComposeUiTest.openProject(services: Services, printers: Map<String, String> = emptyMap()) {
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    services.runChoices["p1"] = RunChoices(printers = printers)
    start(services)
    onNodeWithContentDescription("Open Pocket Case").performClick()
    waitForIdle()
  }

  private fun ComposeUiTest.assertMachine(name: String, words: String) =
    onNode(androidx.compose.ui.test.hasText(name) and androidx.compose.ui.test.hasText(words)).assertExists()

  private fun ComposeUiTest.press(description: String) {
    onNodeWithContentDescription(description).performClick()
    waitForIdle()
  }

  @Test
  fun `where a printer is chosen its machines are named, and each one's state is read once`() {
    for ((width, height) in listOf(1024 to 768, 1120 to 640, 1280 to 820)) runDesktopComposeUiTest(width, height) {
      val server = twoMachines()
      openProject(services(server, presets = printers()), mapOf("Inserts" to "p1s"))
      // Under each job's chips: the P2S has none, the P1S has two.
      onNodeWithText("No machine set up").assertExists()
      assertMachine("Left P1S", "printing 43%")
      assertMachine("Right P1S", "could not be read")
      // Only the printer with machines was asked about, and only once.
      assertEquals(listOf("p1s"), server.lookedAt)
      shot(if (width == 1024) "27-project-machines" else "27-project-machines-$width")
      val name = jobName("Case and lid").fetchSemanticsNode().boundsInRoot
      assertTrue(name.width >= 140, "the name has ${name.width} at $width")

      press("Print Inserts on P2S")
      // A printer without machines is not asked about: with neither job on a P1S there is only the way to add one.
      assertEquals(listOf("p1s"), server.lookedAt)
      onNodeWithText("No machine set up yet. Add one under Machines.").assertExists()
      shot("27-project-machines-none-$width")
      press("Print Inserts on P1S")
      assertMachine("Left P1S", "printing 43%")

      onNodeWithText("Slice 2 plates").performClick()
      waitForIdle()
      assertEquals(listOf("p1s"), server.lookedAt)
      assertEquals(2, handOffs().fetchSemanticsNodes().size)
      assertTrue(jobName("Case and lid").fetchSemanticsNode().boundsInRoot.width >= 140)
      shot("27-project-machines-sliced-$width")

      press("Refresh machines")
      assertEquals(listOf("p1s", "p1s"), server.lookedAt)
      // Reading again leaves the slice as it is.
      assertEquals(2, handOffs().fetchSemanticsNodes().size)
      onNodeWithText("Reload").performClick()
      waitForIdle()
      assertEquals(listOf("p1s", "p1s", "p1s"), server.lookedAt)
    }
  }

  @Test
  fun `a printer chosen after the page was read is read once, and again only when asked`() = runComposeUiTest {
    val server = twoMachines().apply { kept!!.add(machine("m3", "Bench P2S", p2s)) }
    openProject(services(server, presets = printers()))
    assertEquals(listOf(p2s.id), server.lookedAt)
    fun pick(printer: String) = press("Print Inserts on $printer")
    pick("P1S")
    assertEquals(listOf(p2s.id, "p1s"), server.lookedAt)
    assertMachine("Left P1S", "printing 43%")
    pick("P2S")
    pick("P1S")
    assertEquals(listOf(p2s.id, "p1s"), server.lookedAt)
    press("Refresh machines")
    assertEquals(listOf(p2s.id, "p1s", p2s.id, "p1s"), server.lookedAt)
  }

  @Test
  fun `changing picks while a printer is being read starts no second reading of it`() = runComposeUiTest {
    val answer = CountDownLatch(1)
    val server = twoMachines().apply { machines = { answer.await(); emptyList() } }
    val services = services(server, presets = printers(), io = Dispatchers.IO)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    start(services)
    fun until(done: () -> Boolean) = waitUntil(timeoutMillis = 10_000) { done() }
    until { onAllNodes(hasContentDescription("Open Pocket Case")).fetchSemanticsNodes().isNotEmpty() }
    onNodeWithContentDescription("Open Pocket Case").performClick()
    until { onAllNodes(hasContentDescription("Print Inserts on P1S")).fetchSemanticsNodes().isNotEmpty() }
    fun pick(printer: String) = press("Print Inserts on $printer")
    pick("P1S")
    until { server.lookedAt.isNotEmpty() }
    pick("P2S")
    pick("P1S")
    // Slicing does not wait for the reading.
    onNodeWithText("Slice 2 plates").performClick()
    until { handOffs().fetchSemanticsNodes().size == 2 }
    assertEquals(listOf("p1s"), server.lookedAt)
    answer.countDown()
    until { onAllNodesWithTextCompat("reading machines…").fetchSemanticsNodes().isEmpty() }
    assertEquals(listOf("p1s"), server.lookedAt)
  }

  @Test
  fun `with no machine for any of its printers the project page points to where they are added`() = runComposeUiTest {
    val server = FakeServer().apply { kept = mutableListOf() }
    openProject(services(server, presets = printers()))
    onNodeWithText("Open Machines").performClick()
    waitForIdle()
    onNodeWithText("No machines yet. Add the first to see what it has loaded.").assertExists()
    assertEquals(emptyList(), server.lookedAt)
  }

  @Test
  fun `a server without machines, or whose list fails, leaves the project page as it was`() = runComposeUiTest {
    val server = FakeServer()
    openProject(services(server, presets = printers()))
    fun asBefore() {
      onNodeWithText("no machine set up", substring = true).assertDoesNotExist()
      onNodeWithText("Open Machines").assertDoesNotExist()
      onNodeWithText("something broke").assertDoesNotExist()
      onNodeWithText("Slice 2 plates").assertIsEnabled()
      assertEquals(emptyList(), server.lookedAt)
    }
    asBefore()
    server.kept = mutableListOf(machine("m1", "Bench P2S", p2s))
    server.listFails = true
    onNodeWithText("Reload").performClick()
    waitForIdle()
    asBefore()
  }

  @Test
  fun `slicing works while the machines' state is awaited, and when it fails`() = runComposeUiTest {
    val never = CountDownLatch(1)
    val server = twoMachines().apply { machines = { never.await(); null } }
    val services = services(server, presets = printers(), io = Dispatchers.IO)
    services.store.save(Connection("https://printdesk.test", "pd_good"))
    services.runChoices["p1"] = RunChoices(printers = mapOf("Inserts" to "p1s"))
    fun until(done: () -> Boolean) = waitUntil(timeoutMillis = 10_000) { done() }
    start(services)
    until { onAllNodes(hasContentDescription("Open Pocket Case")).fetchSemanticsNodes().isNotEmpty() }
    onNodeWithContentDescription("Open Pocket Case").performClick()
    until { onAllNodesWithTextCompat("reading machines…").fetchSemanticsNodes().isNotEmpty() }
    // The names are there without a state.
    onNodeWithText("Left P1S").assertExists()
    onNodeWithText("could not be read").assertDoesNotExist()
    onNodeWithText("Slice 2 plates").performClick()
    until { handOffs().fetchSemanticsNodes().size == 2 }
    onNodeWithText("reading machines…").assertExists()

    server.machines = { throw ServerRefusal(500, "something broke") }
    onNodeWithText("Reload").performClick()
    until { onAllNodesWithTextCompat("P1S: something broke").fetchSemanticsNodes().isNotEmpty() }
    assertMachine("Left P1S", "could not be read")
    until { handOffs().fetchSemanticsNodes().size == 2 }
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
    onNodeWithText("Printing 43%, 75 min left").assertExists()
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

  /** A chip's mark, in the words it has for those who cannot see it; null when it has none. */
  private fun ComposeUiTest.mark(job: String, printer: String): String? =
    onNodeWithContentDescription("Print $job on $printer").fetchSemanticsNode().config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.StateDescription) { null }

  @Test
  fun `a printer's chip is marked with the best that is known of its machines`() = runComposeUiTest {
    val unread = StatusProblem(StatusProblem.Kind.UNREACHABLE, "Nothing answered.")
    fun says(left: PrinterState?, right: PrinterState?) = listOf("m1" to left, "m2" to right).map { (id, state) -> MachineStatus(id, id, readAt, state, if (state == null) unread else null) }
    val printing = state(activity = PrinterActivity.PRINTING, progress = 43)
    val idle = state(activity = PrinterActivity.IDLE)
    val server = twoMachines().apply { machines = { says(printing, idle) } }
    openProject(services(server, presets = printers()))
    // Not in use, so not read, and nothing is said of it.
    assertNull(mark("Inserts", "P1S"))
    assertEquals("no machine set up", mark("Inserts", "P2S"))
    press("Print Inserts on P1S")
    assertEquals("a machine is idle", mark("Inserts", "P1S"))
    // The same printer on another job's row has the same mark.
    assertEquals("a machine is idle", mark("Case and lid", "P1S"))

    for ((answer, mark) in listOf(
      says(printing, printing) to "every machine is printing",
      says(printing, null) to "every machine is printing",
      says(null, null) to "no machine could be read",
      says(printing, state(activity = PrinterActivity.OTHER)) to null,
      emptyList<MachineStatus>() to null,
    )) {
      server.machines = { answer }
      press("Refresh machines")
      assertEquals(mark, mark("Inserts", "P1S"))
    }
    // The server itself failing to answer says why, once.
    server.machines = { throw ServerRefusal(502, "the gateway gave up") }
    press("Refresh machines")
    assertEquals("no machine could be read", mark("Inserts", "P1S"))
    onNodeWithText("P1S: the gateway gave up").assertExists()
    onNodeWithText("Slice 2 plates").assertIsEnabled()
  }

  @Test
  fun `the tray's chips fit beside what slicing adds, at each width`() {
    val a1 = Printer("a1", "A1", "Bambu Lab A1", "m3")
    for ((width, height) in listOf(1024 to 768, 1120 to 640, 1280 to 820)) runDesktopComposeUiTest(width, height) {
      val server = twoMachines().apply { kept!!.add(machine("m3", "Bench P2S", p2s)) }
      val both = server.machines
      server.machines = { if (server.lookedAt.last() == p2s.id) listOf(MachineStatus("m3", "Bench P2S", readAt, state(activity = PrinterActivity.IDLE), null)) else both() }
      openProject(services(server, presets = printers().apply { printers += a1 }), mapOf("Inserts" to "p1s"))
      fun whole(description: String) {
        val node = onNodeWithContentDescription(description).fetchSemanticsNode()
        assertTrue(node.boundsInRoot.width >= 64 && node.boundsInRoot.right < width - 281, "$description is cut at $width")
      }
      fun check() {
        onNodeWithText("PLATES · 2").assertExists()
        onNodeWithText("machines read at ${timeOf(readAt)}").assertExists()
        for (job in listOf("Case and lid", "Inserts")) for (printer in listOf("P2S", "P1S", "A1")) whole("Print $job on $printer")
        assertTrue(jobName("Case and lid").fetchSemanticsNode().boundsInRoot.width >= 140)
        assertMachine("Bench P2S", "idle")
        assertEquals("no machine set up", mark("Inserts", "A1"))
      }
      shot(if (width == 1024) "28-tray-chips-before" else "28-tray-chips-before-$width")
      check()
      onNodeWithText("Slice 2 plates").performClick()
      waitForIdle()
      check()
      assertEquals(2, handOffs().fetchSemanticsNodes().size)
      onNodeWithText("3h 53m").assertExists()
      shot(if (width == 1024) "29-tray-chips-sliced" else "29-tray-chips-sliced-$width")

      // Another printer puts the slices aside, and the job is sliced for it.
      press("Print Case and lid on A1")
      assertEquals(0, handOffs().fetchSemanticsNodes().size)
      onNodeWithText("No machine set up").assertExists()
      onNodeWithText("Slice 2 plates").performClick()
      waitForIdle()
      assertEquals(mapOf("Inserts" to "p1s", "Case and lid" to "a1"), server.packaged.last().printers)
      assertEquals(2, handOffs().fetchSemanticsNodes().size)
      // Run choices are kept in the folder the next width starts from.
      onAllNodes(hasContentDescription("Let the server pick"))[0].performClick()
      waitForIdle()
      assertChosen("Case and lid", "P2S", auto = true)
    }
  }

  @Test
  fun `with more printers than there is room for a job has a drop-down in place of chips`() {
    val more = (1..6).map { Printer("more$it", "Workshop $it", "Box", "m") }
    for ((width, height) in listOf(1024 to 768, 1280 to 820)) runDesktopComposeUiTest(width, height) {
      val server = twoMachines()
      openProject(services(server, presets = printers().apply { printers += more }))
      onNodeWithContentDescription("Print Inserts on P1S").assertDoesNotExist()
      assertEquals(2, onAllNodesWithTextCompat("picked for you").fetchSemanticsNodes().size)
      press("Printer for Inserts")
      onNodeWithText("P2S · no machine set up").assertExists()
      shot("28-tray-many-printers-menu-$width")
      onNodeWithText("P1S · Left P1S, Right P1S").performClick()
      waitForIdle()
      assertEquals(ResolveRequest(printers = mapOf("Inserts" to "p1s")), server.resolved)
      onNodeWithText("your pick").assertExists()
      assertMachine("Left P1S", "printing 43%")
      onNodeWithText("Slice 2 plates").performClick()
      waitForIdle()
      assertEquals(2, handOffs().fetchSemanticsNodes().size)
      assertTrue(jobName("Case and lid").fetchSemanticsNode().boundsInRoot.width >= 140)
      shot("29-tray-many-printers-$width")
      press("Printer for Inserts")
      onNodeWithText("Let the server pick").performClick()
      waitForIdle()
      assertEquals(ResolveRequest(), server.resolved)
    }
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
    press("Print Inserts on P1S")
    onNodeWithText("Left P1S").assertExists()
    onNodeWithContentDescription("Refresh machines").assertDoesNotExist()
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
      for (place in listOf("Queue", "Materials", "Presets", "Machines", "Projects")) {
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
    val services = Services(base.apiFor, base.presetsFor, base.materialsFor, { slow }, base.machinesFor, base.library, base.slicer, base.driver, base.store, base.workRoot, base.io)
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
      assertAtEdge("Slice 2 plates")
      assertEquals(onNodeWithText("Slice 2 plates").fetchSemanticsNode().boundsInRoot.left - 8f, right("Reload"), 1f)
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
    onNodeWithText("Slice 2 plates").assertExists()

    // The toolbar's main action is also a menu command with a shortcut.
    services.commands.tryEmit(Command.Primary)
    waitForIdle()
    onNodeWithText("3h 53m").assertExists()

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
    for (screen in listOf(ConnectScreen, ProjectsScreen, ProjectScreen("x"), app.printdesk.desktop.app.screens.PresetsScreen, app.printdesk.desktop.app.screens.QueueScreen, app.printdesk.desktop.app.screens.MaterialsScreen, app.printdesk.desktop.app.screens.MachinesScreen)) {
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
}

@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.onAllNodesWithTextCompat(text: String) = onAllNodes(androidx.compose.ui.test.hasText(text))

/** The buttons that hand a job over. Where room is short they read "Open" and keep the whole wording as their description. */
@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.handOffs() = onAllNodes(androidx.compose.ui.test.hasText("Open in Bambu Connect") or hasContentDescription("Open in Bambu Connect"))

private fun hasClickLabel(label: String) = SemanticsMatcher("has click label $label") { it.config.getOrNull(SemanticsActions.OnClick)?.label == label }
