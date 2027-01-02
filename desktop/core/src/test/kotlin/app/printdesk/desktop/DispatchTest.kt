package app.printdesk.desktop

import app.printdesk.engine.BambuStudioCli
import app.printdesk.engine.ProcessRunner
import app.printdesk.engine.SliceChanged
import app.printdesk.engine.SliceFailed
import app.printdesk.engine.SlicedJob
import app.printdesk.engine.SlicerInstall
import app.printdesk.engine.isIntact
import app.printdesk.engine.requireIntact
import app.printdesk.model.AdjustmentOutcome
import app.printdesk.model.Color
import app.printdesk.model.Colorway
import app.printdesk.model.Job
import app.printdesk.model.JobPackage
import app.printdesk.model.PackageAdjustment
import app.printdesk.model.PackageFilament
import app.printdesk.model.PresetRef
import app.printdesk.model.Printer
import app.printdesk.model.Project
import app.printdesk.model.ProjectVersion
import app.printdesk.model.Resolution
import app.printdesk.model.ResolveRequest
import app.printdesk.model.ResolvedJob
import app.printdesk.model.SlicerId
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class DispatchTest {
  private val root: File = Files.createTempDirectory("printdesk-dispatch").toFile()
  @AfterTest fun cleanUp() { root.deleteRecursively() }

  private val p2s = Printer("printer-p2s", "P2S", "Bambu Lab P2S", "m")
  private fun ref(name: String) = PresetRef("id-$name", name, 2)
  private val casePackage = JobPackage(
    jobId = "job-case", jobName = "Case / lid", file = "a".repeat(64), plateIndex = 1, printer = p2s,
    machine = ref("P2S 0.4"), process = ref("Case 0.20"),
    filaments = listOf(
      PackageFilament(2, "Logo", Color("c2", "Gold", "#C9A24A", "mat"), "PLA", ref("PLA tuned")),
      PackageFilament(1, "Body", Color("c1", "Black", "#000000", "mat"), "PLA", ref("PLA tuned")),
    ),
    warnings = listOf("purge volumes are a placeholder"),
  )
  private val insertsPackage = casePackage.copy(jobId = "job-inserts", jobName = "Inserts", file = "b".repeat(64), plateIndex = 2, filaments = casePackage.filaments.take(1).map { it.copy(position = 1) })

  private fun entry(file: File, path: String) = ZipFile(file).use { zip -> zip.getInputStream(zip.getEntry(path)).readBytes().decodeToString() }

  /** Stands in for the server, with one project that has a colorway and two jobs. */
  private inner class FakeApi(var ready: Boolean = true) : PrintdeskApi {
    val asked = mutableListOf<String>()
    private val version = ProjectVersion("v1", 1, "t", 0, emptyList(), listOf(Job("job-case", 1, "Case / lid", emptyMap(), emptyList()), Job("job-inserts", 2, "Inserts", emptyMap(), emptyList())))
    override fun projects() = listOf(Project("p1", "Pocket Case", 0, listOf(version), colorways = listOf(Colorway("cw1", "Royal", emptyMap()))))
    override fun resolve(projectId: String, request: ResolveRequest): Resolution {
      asked += "resolve colorway=${request.colorway}"
      val jobs = listOf(ResolvedJob("job-case", "Case / lid", p2s), ResolvedJob("job-inserts", "Inserts", p2s))
      return Resolution("v1", jobs, emptyList(), emptyList(), if (ready) emptyList() else listOf("plate 'Inserts' has no recipe"), ready)
    }
    override fun jobPackage(projectId: String, jobId: String, request: ResolveRequest): JobPackage {
      asked += "package $jobId colorway=${request.colorway}"
      return if (jobId == "job-case") case else insertsPackage
    }
    /** What the server says the case job needs; a test changes it to stand for a retuned preset. */
    var case = casePackage
    override fun file(hash: String) = zip("hash" to hash, "Metadata/model_settings.config" to "<config/>")
    override fun flattenedPreset(ref: PresetRef) = JsonObject(mapOf("name" to JsonPrimitive(ref.name), "version" to JsonPrimitive(ref.version)))
  }

  /** What a slicer leaves: a 3mf with the plate's G-code, and its numbers. */
  private class FakeSlice(val grams: Double = 140.19)

  /** Stands in for Bambu Studio: records the command and writes the files the real one would. */
  private class FakeStudio(val failUnlessArranged: Boolean = false, val alwaysFail: Boolean = false, var slice: FakeSlice = FakeSlice()) : ProcessRunner {
    val commands = mutableListOf<List<String>>()
    override fun run(command: List<String>, log: File): Int {
      commands += command
      val out = File(command[command.indexOf("--outputdir") + 1])
      val arranged = "--arrange" in command
      val fails = alwaysFail || (failUnlessArranged && !arranged)
      log.writeText("log")
      if (fails) {
        File(out, "result.json").writeText("""{"error_string":"Some objects are located over the boundary of the heated bed.","return_code":-100}""")
        return 156
      }
      val plate = command[command.indexOf("--slice") + 1]
      File(out, command[command.indexOf("--export-3mf") + 1]).writeBytes(
        zip(
          "Metadata/plate_$plate.gcode" to "gcode",
          "Metadata/slice_info.config" to "<config><plate><metadata key=\"index\" value=\"$plate\"/><metadata key=\"prediction\" value=\"13985\"/>" +
            "<filament id=\"1\" used_g=\"${slice.grams}\"/><filament id=\"2\" used_g=\"3.06\"/></plate></config>",
        ),
      )
      File(out, "result.json").writeText(
        """{"error_string":"Success.","return_code":0,"sliced_plates":[{"total_predication":13985.4,"filaments":[{"id":1,"total_used_g":${slice.grams}},{"id":2,"total_used_g":3.06}]}]}""",
      )
      return 0
    }
  }

  private fun slicer(studio: FakeStudio) = BambuStudioCli(SlicerInstall(File("/fake/BambuStudio"), File("/fake/profiles"), null), studio)

  @Test
  fun `the slicer is given the job file, the plate, and the package's presets in filament order`() {
    val studio = FakeStudio()

    val sliced = slicer(studio).slice(casePackage, FakeApi(), File(root, "work"))

    val command = studio.commands.single()
    val work = File(root, "work").path
    assertEquals(
      listOf(
        "/fake/BambuStudio", "--slice", "1",
        "--load-settings", "$work/machine.json;$work/process.json",
        "--load-filaments", "$work/filament1.json;$work/filament2.json",
        "--export-3mf", "Case _ lid.gcode.3mf", "--outputdir", work, "$work/job.3mf",
      ),
      command,
    )
    assertEquals("a".repeat(64), entry(File(work, "job.3mf"), "hash"))
    assertEquals("""{"name":"Case 0.20","version":2}""", File(work, "process.json").readText())
    assertEquals(File(work, "Case _ lid.gcode.3mf"), sliced.file)
    assertTrue(sliced.file.isFile)
  }

  @Test
  fun `the owner's presets tell the slicer which settings they set themselves, so the sliced file can say so`() {
    val api = object : PrintdeskApi by FakeApi() {
      // The process and the filament preset are the owner's own; the machine is the slicer's.
      override fun ownSettings(ref: PresetRef) = when (ref) {
        casePackage.process -> listOf("sparse_infill_pattern", "wall_loops")
        casePackage.machine -> emptyList()
        else -> listOf("filament_flow_ratio", "textured_plate_temp")
      }
    }

    slicer(FakeStudio()).slice(casePackage, api, File(root, "work"))

    fun note(file: String) = (Json.parseToJsonElement(File(root, "work/$file").readText()).jsonObject["different_settings_to_system"] as? JsonArray)?.map { it.jsonPrimitive.content }
    // The process speaks for the whole run: itself, each filament in order, and the printer.
    assertEquals(listOf("sparse_infill_pattern;wall_loops", "filament_flow_ratio;textured_plate_temp", "filament_flow_ratio;textured_plate_temp", ""), note("process.json"))
    assertEquals(listOf("filament_flow_ratio;textured_plate_temp"), note("filament1.json"))
    assertEquals(listOf("filament_flow_ratio;textured_plate_temp"), note("filament2.json"))
    assertEquals(null, note("machine.json"))
    // With nothing of the owner's in the run, the files are as the server gave them.
    slicer(FakeStudio()).slice(casePackage, FakeApi(), File(root, "plain"))
    assertEquals("""{"name":"Case 0.20","version":2}""", File(root, "plain/process.json").readText())
  }

  @Test
  fun `the result gives print time and grams per filament in the package's order`() {
    val sliced = slicer(FakeStudio()).slice(casePackage, FakeApi(), File(root, "work"))

    assertEquals(13985, sliced.printSeconds)
    assertEquals(listOf(140.19, 3.06), sliced.grams) // Body is filament 1, Logo filament 2
    assertFalse(sliced.rearranged)
  }

  @Test
  fun `a plate that does not fit as laid out is tried once more with the slicer placing the parts`() {
    val studio = FakeStudio(failUnlessArranged = true)

    val sliced = slicer(studio).slice(casePackage, FakeApi(), File(root, "work"))

    assertEquals(listOf(false, true), studio.commands.map { "--arrange" in it })
    assertTrue(sliced.rearranged)
    assertTrue(sliced.file.isFile)
  }

  @Test
  fun `when both tries fail, the slicer's own reason for the first is reported`() {
    val failure = assertFailsWith<SliceFailed> { slicer(FakeStudio(alwaysFail = true)).slice(casePackage, FakeApi(), File(root, "work")) }

    assertEquals("Case / lid could not be sliced for P2S: Some objects are located over the boundary of the heated bed.", failure.message)
  }

  @Test
  fun `a run slices every job the colorway prints, each in its own folder`() {
    val api = FakeApi()
    val said = mutableListOf<String>()

    val sliced = Dispatcher(api, slicer(FakeStudio()), root).prepare(RunRequest("pocket case", "royal"), said::add)

    assertEquals(listOf("Case / lid", "Inserts"), sliced.map { it.job.jobName })
    assertEquals(listOf("resolve colorway=cw1", "package job-case colorway=cw1", "package job-inserts colorway=cw1"), api.asked)
    assertEquals(listOf("Slicing Case / lid for P2S…", "Slicing Inserts for P2S…"), said)
    assertEquals(2, sliced.map { it.file.parentFile }.toSet().size)
  }

  @Test
  fun `a run can be narrowed to named jobs, and uses the defaults when no colorway is named`() {
    val api = FakeApi()

    val sliced = Dispatcher(api, slicer(FakeStudio()), root).prepare(RunRequest("Pocket Case", jobs = listOf("inserts")))

    assertEquals(listOf("Inserts"), sliced.map { it.job.jobName })
    assertEquals(listOf("resolve colorway=null", "package job-inserts colorway=null"), api.asked)
  }

  @Test
  fun `nothing is sliced when the project is not ready, and the reasons are passed on`() {
    val studio = FakeStudio()

    val failure = assertFailsWith<NotReady> { Dispatcher(FakeApi(ready = false), slicer(studio), root).prepare(RunRequest("Pocket Case")) }

    assertEquals(listOf("plate 'Inserts' has no recipe"), failure.reasons)
    assertTrue(studio.commands.isEmpty())
  }

  @Test
  fun `a job sliced before is not sliced again while nothing it depends on has changed`() {
    val studio = FakeStudio()
    val dispatcher = Dispatcher(FakeApi(), slicer(studio), root)
    val first = dispatcher.prepare(RunRequest("Pocket Case"))
    val said = mutableListOf<String>()

    val second = Dispatcher(FakeApi(), slicer(studio), root).prepare(RunRequest("Pocket Case"), said::add)

    assertEquals(2, studio.commands.size) // both from the first run
    assertEquals(listOf("Reusing the earlier slice of Case / lid…", "Reusing the earlier slice of Inserts…"), said)
    assertEquals(first.map { it.copy(reused = true) }, second)
    assertTrue(first.none { it.reused })
  }

  @Test
  fun `a sliced file that something saved over is not sent, and is sliced again`() {
    val studio = FakeStudio()
    val api = FakeApi()
    fun slice() = Dispatcher(api, slicer(studio), root).prepare(RunRequest("Pocket Case", jobs = listOf("Case / lid"))).single()
    val sliced = slice()
    assertTrue(sliced.isIntact() && sliced.fingerprint.length == 64)
    assertFalse(sliced.file.canWrite(), "a sliced file is read-only")
    sliced.requireIntact()

    // As when it is opened in the slicer and saved: another file under the same name.
    sliced.file.delete()
    sliced.file.writeText("a project, with no G-code in it")

    assertFalse(sliced.isIntact())
    assertEquals(
      "Case _ lid.gcode.3mf was changed after it was sliced, so it is no longer the slice. Slice Case / lid again before sending it.",
      assertFailsWith<SliceChanged> { sliced.requireIntact() }.message,
    )
    // The hand-off refuses it before the printer app is touched.
    val mac = FakeMac(running = true)
    assertFailsWith<SliceChanged> { BambuConnectHandoff(mac).send(sliced) }
    assertEquals(emptyList(), mac.opened)

    val again = slice()
    assertFalse(again.reused)
    assertEquals("gcode", entry(again.file, "Metadata/plate_1.gcode"))
    assertEquals(2, studio.commands.size)
  }

  @Test
  fun `a retuned preset, a lost file, or being told to, slices again`() {
    val studio = FakeStudio()
    val api = FakeApi()
    Dispatcher(api, slicer(studio), root).prepare(RunRequest("Pocket Case", jobs = listOf("Case / lid")))
    fun again(reuse: Boolean = true) = Dispatcher(api, slicer(studio), root, reuse).prepare(RunRequest("Pocket Case", jobs = listOf("Case / lid"))).single()

    // The server gives a changed preset a new version.
    api.case = casePackage.copy(process = casePackage.process.copy(version = 3))
    assertFalse(again().reused)
    assertEquals(2, studio.commands.size)
    assertTrue(again().reused)

    // A warning is not part of what is sliced.
    api.case = api.case.copy(warnings = emptyList())
    assertTrue(again().reused)

    again().file.delete()
    assertFalse(again().reused)
    assertEquals(3, studio.commands.size)

    assertFalse(again(reuse = false).reused)
    assertEquals(4, studio.commands.size)
  }

  private fun adjusted(outcome: AdjustmentOutcome, vararg settings: Pair<String, String>) =
    casePackage.copy(adjustments = listOf(PackageAdjustment("some-adjustment", outcome, JsonObject(settings.associate { (key, value) -> key to JsonPrimitive(value) }))))

  @Test
  fun `what an adjustment sets is laid over the printer's preset, and over nothing else`() {
    slicer(FakeStudio()).slice(adjusted(AdjustmentOutcome.APPLIED, "version" to "9", "extra" to "1"), FakeApi(), File(root, "work"))

    assertEquals("""{"name":"P2S 0.4","version":"9","extra":"1"}""", File(root, "work/machine.json").readText())
    assertEquals("""{"name":"Case 0.20","version":2}""", File(root, "work/process.json").readText())
  }

  @Test
  fun `an adjustment that changes something slices again, and one that does not leaves the earlier slice good`() {
    val api = FakeApi()
    fun again() = Dispatcher(api, slicer(FakeStudio()), root).prepare(RunRequest("Pocket Case", jobs = listOf("Case / lid"))).single()
    assertFalse(again().reused)
    api.case = adjusted(AdjustmentOutcome.NOT_APPLICABLE)
    assertTrue(again().reused)
    api.case = adjusted(AdjustmentOutcome.APPLIED, "extra" to "1")
    assertFalse(again().reused)
    assertTrue(again().reused)
    api.case = adjusted(AdjustmentOutcome.APPLIED, "extra" to "2")
    assertFalse(again().reused)
    api.case = adjusted(AdjustmentOutcome.OFF)
    assertFalse(again().reused)
  }

  @Test
  fun `a slice far lighter than an earlier one with the same presets is refused, and not kept`() {
    val api = FakeApi()
    val studio = FakeStudio()
    fun slice() = Dispatcher(api, slicer(studio), root).prepare(RunRequest("Pocket Case", jobs = listOf("Case / lid"))).single()
    slice()
    // Other colors make another job file; the presets are the same.
    api.case = casePackage.copy(file = "c".repeat(64))
    studio.slice = FakeSlice(grams = 30.0)

    val refused = assertFailsWith<SliceFailed> { slice() }

    assertEquals(
      "Case / lid was sliced for P2S at 33 g, where an earlier slice with the same presets took 143 g. Something is probably missing from it. " +
        "If it is right, clear the old slices and slice it again.",
      refused.message,
    )
    assertFailsWith<SliceFailed> { slice() }
    // With a retuned preset a slice may well be this much lighter.
    api.case = api.case.copy(process = casePackage.process.copy(version = 3))
    assertEquals(33.06, slice().grams.sum(), 0.001)
  }

  @Test
  fun `a package for a slicer this app does not have says so`() {
    val api = FakeApi()
    api.case = casePackage.copy(engine = SlicerId("other"))

    val refused = assertFailsWith<SliceFailed> { Dispatcher(api, slicer(FakeStudio()), root).prepare(RunRequest("Pocket Case", jobs = listOf("Case / lid"))) }

    assertEquals("This version of Printdesk cannot slice with other. Update it, or choose another slicer.", refused.message)
  }

  @Test
  fun `a slice that fails leaves nothing to reuse`() {
    val api = FakeApi()
    Dispatcher(api, slicer(FakeStudio()), root).prepare(RunRequest("Pocket Case", jobs = listOf("Inserts")))
    api.case = casePackage
    assertFailsWith<SliceFailed> { Dispatcher(api, slicer(FakeStudio(alwaysFail = true)), root, reuse = false).prepare(RunRequest("Pocket Case", jobs = listOf("Inserts"))) }
    val studio = FakeStudio()

    val sliced = Dispatcher(api, slicer(studio), root).prepare(RunRequest("Pocket Case", jobs = listOf("Inserts"))).single()

    assertFalse(sliced.reused)
    assertEquals(1, studio.commands.size)
  }

  @Test
  fun `an unknown project, colorway or job is named along with what there is`() {
    val dispatcher = Dispatcher(FakeApi(), slicer(FakeStudio()), root)

    assertEquals("there is no project named 'Nope'; there are: Pocket Case", assertFailsWith<NoSuch> { dispatcher.prepare(RunRequest("Nope")) }.message)
    assertEquals("Pocket Case has no colorway named 'Neon'; it has: Royal", assertFailsWith<NoSuch> { dispatcher.prepare(RunRequest("Pocket Case", "Neon")) }.message)
    assertEquals("these choices print no plate named 'Lid'; they print: Case / lid, Inserts", assertFailsWith<NoSuch> { dispatcher.prepare(RunRequest("Pocket Case", jobs = listOf("Lid"))) }.message)
  }

  @Test
  fun `a name two projects share is refused rather than guessed`() {
    val twice = object : PrintdeskApi by FakeApi() {
      override fun projects() = listOf(Project("p1", "Pocket Case", 0, emptyList()), Project("p2", "pocket case", 0, emptyList()))
    }

    val refused = assertFailsWith<NoSuch> { Dispatcher(twice, slicer(FakeStudio()), root).prepare(RunRequest("Pocket Case")) }

    assertEquals("2 projects are named 'Pocket Case'", refused.message)
  }

  /** A Mac with a clock that only moves when the code pauses, where Bambu Connect takes a second to appear, or never does. */
  private class FakeMac(var running: Boolean, val everStarts: Boolean = true) : BambuConnectHandoff.Mac {
    val did = mutableListOf<String>()
    var clock = 0L
    private var startedAt: Long? = null
    override fun isRunning(): Boolean {
      if (everStarts && startedAt?.let { clock - it >= 1_000 } == true) running = true
      return running
    }
    override fun start() { did += "start"; startedAt = clock }
    override fun open(url: String) { did += "open at $clock" ; opened += url }
    override fun pause(millis: Long) { clock += millis }
    override fun now() = clock
    val opened = mutableListOf<String>()
  }

  private val handedOver = SlicedJob(casePackage, File("/tmp/Printdesk jobs/Case & lid.gcode.3mf"), 1, listOf(1.0, 1.0), false)
  private val link = "bambu-connect://import-file?path=%2Ftmp%2FPrintdesk%20jobs%2FCase%20%26%20lid.gcode.3mf&name=Case%20%26%20lid.gcode.3mf&version=1.0.0"

  @Test
  fun `when Bambu Connect is already open, the file's link is opened at once, path and name encoded`() {
    val mac = FakeMac(running = true)

    BambuConnectHandoff(mac).send(handedOver)

    assertEquals(listOf("open at 0"), mac.did)
    assertEquals(listOf(link), mac.opened)
  }

  @Test
  fun `when Bambu Connect is closed, it is started and the link waits until it can take a file`() {
    val mac = FakeMac(running = false)

    BambuConnectHandoff(mac).send(handedOver)

    assertEquals(listOf("start", "open at 8000"), mac.did)
  }

  @Test
  fun `started early while slicing, only what is left of the wait is spent at send, and later sends do not wait`() {
    val mac = FakeMac(running = false)
    val handoff = BambuConnectHandoff(mac)

    handoff.prepare()
    mac.clock += 6_000 // the slicer ran
    handoff.send(handedOver)
    handoff.send(handedOver)

    assertEquals(listOf("start", "open at 8000", "open at 8000"), mac.did)
  }

  @Test
  fun `a slice that leaves one of the plate's filaments unused is not handed over`() {
    fun slice(vararg used: Int) = File(root, "slice${used.size}.gcode.3mf").apply {
      writeBytes(zip("Metadata/slice_info.config" to "<config><plate><metadata key=\"index\" value=\"1\"/><metadata key=\"prediction\" value=\"60\"/>" + used.joinToString("") { "<filament id=\"$it\" used_g=\"1\"/>" } + "</plate></config>"))
    }
    val mac = FakeMac(running = true)
    val failure = assertFailsWith<SliceChanged> { BambuConnectHandoff(mac).send(handedOver.copy(file = slice(1))) }
    assertEquals("This slice of ${casePackage.jobName} uses 1 filament, but the plate has parts in 2, so some would come out in the wrong color. Slice it again before sending it.", failure.message)
    assertEquals(emptyList(), mac.did)
    BambuConnectHandoff(mac).send(handedOver.copy(file = slice(1, 2)))
    assertEquals(1, mac.did.size)
  }

  @Test
  fun `preparing does nothing when Bambu Connect is open`() {
    val mac = FakeMac(running = true)

    BambuConnectHandoff(mac).prepare()

    assertEquals(emptyList(), mac.did)
  }

  @Test
  fun `when Bambu Connect never starts, sending fails with what to check and no link is opened`() {
    val mac = FakeMac(running = false, everStarts = false)

    val failure = assertFailsWith<IllegalStateException> { BambuConnectHandoff(mac).send(handedOver) }

    assertEquals("Bambu Connect did not start. Is it installed in Applications?", failure.message)
    assertEquals(listOf("start"), mac.did)
    assertEquals(20_000, mac.clock)
  }

  /** Runs only when given a real sliced file: starts or reuses the real Bambu Connect on this Mac. */
  @Test
  fun `a real hand-off, when asked for`() {
    val file = System.getenv("PRINTDESK_REAL_HANDOFF")?.let(::File)?.takeIf { it.isFile } ?: return
    BambuConnectHandoff().send(SlicedJob(casePackage, file, 1, listOf(1.0, 1.0), false))
  }
}

/** A zip with these files in it, by path. */
private fun zip(vararg files: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
  ZipOutputStream(out).use { zip -> files.forEach { (path, text) -> zip.putNextEntry(ZipEntry(path)); zip.write(text.encodeToByteArray()); zip.closeEntry() } }
}.toByteArray()
