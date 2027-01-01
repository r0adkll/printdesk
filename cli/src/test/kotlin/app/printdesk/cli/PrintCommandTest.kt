package app.printdesk.cli

import app.printdesk.desktop.DispatchDriver
import app.printdesk.desktop.PrintdeskApi
import app.printdesk.desktop.ServerRefusal
import app.printdesk.engine.SliceFailed
import app.printdesk.engine.SlicedJob
import app.printdesk.engine.SlicerEngine
import app.printdesk.engine.SlicerEngines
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
import app.printdesk.model.SlicerId
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

class PrintCommandTest {
  private val p2s = Printer("p", "P2S", "Bambu Lab P2S", "m")
  private val pkg = JobPackage(
    "job-case", "Case and lid", "a".repeat(64), 1, p2s, PresetRef("m", "P2S 0.4", 1), PresetRef("pr", "Case 0.20", 1),
    listOf(
      PackageFilament(1, "Body", Color("c1", "Volt Yellow", "#FEC600", "mat"), "Bambu PLA Basic", PresetRef("f", "PLA", 1)),
      PackageFilament(2, "Stripe", Color("c2", "White", "#FFFFFF", "mat"), "Bambu PLA Matte", PresetRef("f2", "PLA Matte", 1)),
    ),
    listOf("this is a made-up note from the server"),
  )

  private inner class Api(val ready: Boolean = true, val refuse: Boolean = false) : PrintdeskApi {
    override fun projects(): List<Project> {
      if (refuse) throw ServerRefusal(401, "the server did not accept the token")
      return listOf(Project("p1", "Chromatic", 0, listOf(ProjectVersion("v", 1, "t", 0, emptyList(), listOf(Job("job-case", 1, "Case and lid", emptyMap(), emptyList())))), colorways = listOf(Colorway("cw", "Volt", emptyMap()))))
    }
    override fun resolve(projectId: String, request: ResolveRequest) =
      Resolution("v", listOf(ResolvedJob("job-case", "Case and lid", p2s)), emptyList(), emptyList(), if (ready) emptyList() else listOf("there are no printers yet"), ready)
    override fun jobPackage(projectId: String, jobId: String, request: ResolveRequest) = pkg
    override fun file(hash: String) = ByteArray(0)
    override fun flattenedPreset(ref: PresetRef) = JsonObject(emptyMap())
  }

  private class Sent : DispatchDriver {
    val files = mutableListOf<File>()
    override val name = "Bambu Connect"
    override fun send(job: SlicedJob) { files += job.file }
  }

  private fun print(vararg args: String, api: PrintdeskApi = Api(), rearranged: Boolean = false, fail: Boolean = false, sent: Sent = Sent()): Pair<Int, List<String>> {
    val lines = mutableListOf<String>()
    var slicerPath: File? = null
    var slicerHome: File? = null
    var workRoot: File? = null
    val slicers = { home: File, programs: Map<SlicerId, File> ->
      slicerHome = home
      slicerPath = programs[SlicerId.BAMBU]
      SlicerEngines(SlicerEngine { job, _, workDir ->
        workRoot = workDir.parentFile
        if (fail) throw SliceFailed("${job.jobName} could not be sliced for ${job.printer.name}: it does not fit")
        SlicedJob(job, File(workDir, "Case and lid.gcode.3mf"), 13985, listOf(140.19, 3.06), rearranged)
      })
    }
    val code = run(
      listOf("print", "--server", "https://printdesk.test") + args, mapOf("HOME" to "/Users/someone", "PRINTDESK_TOKEN" to "pd_x"), { lines += it },
      printing = Printing(api = { server, token -> assertEquals("https://printdesk.test" to "pd_x", server to token); api }, slicers = slicers, driver = sent),
    )
    if (code == 0) {
      assertEquals(args.toList().zipWithNext().firstOrNull { it.first == "--slicer" }?.let { File(it.second) }, slicerPath)
      assertEquals(File("/Users/someone"), slicerHome)
      assertEquals(File("/Users/someone/Library/Caches/Printdesk"), workRoot)
    }
    return code to lines
  }

  @Test
  fun `print slices and reports time, filaments in loading order, notes and the file, and sends nothing by itself`() {
    val sent = Sent()

    val (code, lines) = print("--project", "Chromatic", "--colorway", "Volt", sent = sent)

    assertEquals(0, code)
    assertEquals(
      listOf(
        "Slicing Case and lid for P2S…",
        "",
        "Case and lid on P2S: 3h 53m",
        "  1. Body: Volt Yellow (Bambu PLA Basic), 140.2 g",
        "  2. Stripe: White (Bambu PLA Matte), 3.1 g",
        "  note: this is a made-up note from the server",
        "  /Users/someone/Library/Caches/Printdesk/${"a".repeat(16)}-p/Case and lid.gcode.3mf",
        "",
        "Nothing was sent. Run again with --send to open it in Bambu Connect.",
      ),
      lines,
    )
    assertTrue(sent.files.isEmpty())
  }

  @Test
  fun `with --slicer another copy of Bambu Studio is run`() {
    assertEquals(0, print("--project", "Chromatic", "--slicer", "/opt/studio").first)
  }

  @Test
  fun `with --send each sliced file is opened in Bambu Connect and the next steps are spelled out`() {
    val sent = Sent()

    val (code, lines) = print("--project", "Chromatic", "--send", rearranged = true, sent = sent)

    assertEquals(0, code)
    assertEquals(listOf("Case and lid.gcode.3mf"), sent.files.map { it.name })
    assertEquals("Case and lid on P2S: 3h 53m (parts were placed again to fit this printer)", lines[2])
    assertEquals("Opened Case and lid in Bambu Connect. Load the filaments in the order above, choose P2S, and start it there.", lines.last())
  }

  @Test
  fun `a project that is not ready lists what is missing and exits with 1`() {
    val sent = Sent()

    val (code, lines) = print("--project", "Chromatic", "--send", api = Api(ready = false), sent = sent)

    assertEquals(1, code)
    assertEquals(listOf("Not ready to print. Still to set up:", "  - there are no printers yet"), lines)
    assertTrue(sent.files.isEmpty())
  }

  @Test
  fun `unknown names, a failed slice and a refused token each say what happened`() {
    assertEquals(1 to listOf("there is no project named 'Nope'; there are: Chromatic"), print("--project", "Nope"))
    assertEquals(1 to listOf("Chromatic has no colorway named 'Neon'; it has: Volt"), print("--project", "Chromatic", "--colorway", "Neon"))
    assertEquals(listOf("Slicing Case and lid for P2S…", "Case and lid could not be sliced for P2S: it does not fit"), print("--project", "Chromatic", fail = true).second)
    assertEquals(1 to listOf("The server refused: the server did not accept the token"), print("--project", "Chromatic", api = Api(refuse = true)))
  }

  @Test
  fun `print needs a project, a server and a token`() {
    assertEquals("print needs --project, the project's name", assertFailsWith<UsageException> { print() }.message)
    assertEquals("print needs --server, such as --server https://printdesk.example.com", assertFailsWith<UsageException> { run(listOf("print", "--project", "x"), emptyMap(), {}) }.message)
    assertEquals("set PRINTDESK_TOKEN to an API token for https://s", assertFailsWith<UsageException> { run(listOf("print", "--server", "https://s", "--project", "x"), emptyMap(), {}) }.message)
  }
}
