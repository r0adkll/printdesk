package app.printdesk.desktop

import app.printdesk.engine.printFileName
import app.printdesk.engine.SliceChanged
import app.printdesk.engine.SlicedJob
import app.printdesk.engine.SlicerEngine
import app.printdesk.engine.requireIntact
import app.printdesk.model.Color
import app.printdesk.model.JobPackage
import app.printdesk.model.JobPrint
import app.printdesk.model.PackageFilament
import app.printdesk.model.PresetRef
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintSlice
import app.printdesk.model.PrintStatus
import app.printdesk.model.Printer
import app.printdesk.model.printCodeIn
import app.printdesk.model.StatusSource
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrintFilesTest {
  private val root: File = Files.createTempDirectory("printdesk-prints").toFile()
  @AfterTest fun cleanUp() { root.deleteRecursively() }

  private val p2s = Printer("printer-p2s", "P2S", "Bambu Lab P2S", "m")
  private val body = Color("c1", "Black", "#000000", "mat")
  private val pkg = JobPackage("plate", "Case", "a".repeat(64), 1, p2s, PresetRef("m", "P2S", 1), PresetRef("p", "Case", 1), listOf(PackageFilament(1, "Body", body, "PLA", PresetRef("f", "PLA", 1))))

  private var runs = 0
  private val slicer = SlicerEngine { job, _, dir ->
    runs++
    SlicedJob(job, File(dir, "case.gcode.3mf").apply { parentFile.mkdirs(); delete(); writeText("gcode $runs") }, 600, listOf(12.5), false)
  }
  /** The stand-in slicer asks the server for nothing. */
  private val api = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PrintdeskApi::class.java)) { _, method, _ -> error("asked for ${method.name}") } as PrintdeskApi
  private fun slice() = Dispatcher(api, slicer, root).slice(pkg, inputs)
  private val inputs = sliceInputs("plate", p2s.id, pkg.machine, pkg.process, listOf(InputFilament("Body", "#000000", PresetRef("f", "PLA", 1))), emptyList(), slicer)

  private fun print(n: Int, slice: SlicedJob? = null) = JobPrint(
    "id-$n", "PD-7K3F2A-$n", "plate", "Case", n, p2s.id, p2s.name, null, null, PrintStatus.READY, StatusSource.DESKTOP, null, null,
    slice?.let { PrintSlice(it.printSeconds, it.grams.sum(), it.grams, it.fingerprint, "here") }, null, null, null,
  )
  private fun job(id: String, vararg prints: JobPrint) = PrintJob(id, "PD-7K3F2A", "p1", "Pocket: Case", "v1", 1, "Job", null, null, prints.size, null, null, emptyMap(), emptyList(), prints.toList(), 0, 0)

  @Test
  fun `a print's file is named for its project and plate, with its code whole at the end`() {
    assertEquals("Pocket Case - Lid PD-7K3F2A-3.gcode.3mf", printFileName("Pocket Case", "Lid", "PD-7K3F2A-3"))
    for (name in listOf(printFileName("A/B:C", "Lid\\top", "PD-7K3F2A-3"), printFileName("", "///", "PD-7K3F2A-3"), printFileName("x".repeat(300), "y".repeat(300), "PD-7K3F2A-3"))) {
      assertTrue(name.endsWith(" PD-7K3F2A-3.gcode.3mf"), name)
      assertTrue(name.none { it in "/\\:" } && name.length < 200, name)
    }
  }

  @Test
  fun `the server finds a print by the name of its file, whatever the project and plate are called`() {
    for ((project, plate) in listOf("Pocket Case" to "Lid", "PD-AAAAAA-1" to "x".repeat(90), "a_b" to "Lid 2.0")) {
      assertEquals("PD-7KX2MQ-3", printCodeIn(printFileName(project, plate, "PD-7KX2MQ-3")))
    }
  }

  @Test
  fun `each copy has a file of its own from one slice, found again after a restart, and by the slice's fingerprint only`() {
    val files = PrintFiles(root, "https://a.test")
    val sliced = slice()
    val job = job("j1", print(1, sliced), print(2, sliced))
    val made = job.prints.map { files.add(job, it, slice()) }

    assertEquals(1, runs)
    assertEquals(job.prints.map { printFileName(job.projectName, "Case", it.code) }, made.map { it.file.name })
    made.forEach { it.requireIntact() }
    assertFalse(made[0].file.canWrite())

    val again = PrintFiles(root, "https://a.test")
    assertEquals(made[1].file, again.of(job.prints[1])?.file)
    assertEquals(listOf(12.5), again.of(job.prints[1])?.grams)
    assertNull(PrintFiles(root, "https://b.test").of(job.prints[1]))
    // Another computer's slice of the same print is not this file.
    assertNull(again.of(job.prints[1].copy(slice = job.prints[1].slice!!.copy(fingerprint = "other"))))

    // Written over, it is not sent, and the other copy is as it was.
    made[0].file.setWritable(true)
    made[0].file.appendText("spoiled")
    assertFailsWith<SliceChanged> { assertNotNull(again.of(job.prints[0])).requireIntact() }
    assertNotNull(again.of(job.prints[1])).requireIntact()
    made[0].file.delete()
    assertNull(again.of(job.prints[0]))
    assertTrue(again.knew(job.prints[0]))
  }

  @Test
  fun `a print is sliced here once claimed, also after a restart, until its job goes`() {
    val files = PrintFiles(root, "https://a.test")
    files.claim("j1", listOf(print(1)))
    assertTrue(PrintFiles(root, "https://a.test").isClaimed(print(1)))
    assertFalse(files.isClaimed(print(2)))
    val sliced = slice()
    val named = files.add(job("j1", print(1, sliced)), print(1, sliced), sliced).file

    files.forgetJob("j1")
    assertFalse(files.isClaimed(print(1)))
    assertFalse(named.exists())
    // What it was sliced into stays for the next job of the same.
    slice()
    assertEquals(1, runs)
  }

  @Test
  fun `slicing anew forgets the shared slice, and clearing keeps what jobs still going use`() {
    val files = PrintFiles(root, "https://a.test")
    val sliced = slice()
    files.add(job("j1", print(1, sliced)), print(1, sliced), sliced)
    assertEquals(SliceUsage(0, 0), files.old(setOf("j1")))
    assertEquals(mapOf(inputs to SliceNumbers(600, 12.5)), earlierSlices(root, setOf(inputs, "another")))

    files.forgetSlices(listOf(print(1, sliced)))
    assertEquals(emptyMap(), earlierSlices(root, setOf(inputs)))
    slice()
    assertEquals(2, runs)

    // Once the job is over both its own file and the shared slice are old.
    assertEquals(2, files.old(emptySet()).folders)
    assertEquals(2, files.clearOld(emptySet()).folders)
    assertNull(files.of(print(1, sliced)))
    assertEquals(SliceUsage(0, 0), files.old(emptySet()))
  }
}
