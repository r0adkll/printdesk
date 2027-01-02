package app.printdesk.server

import app.printdesk.live.LiveMessage
import app.printdesk.live.NotificationKind
import app.printdesk.model.ConfirmImport
import app.printdesk.model.CopiesOn
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.JobChoice
import app.printdesk.model.JobPrint
import app.printdesk.model.PlateCopies
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintSlice
import app.printdesk.model.PrintStatus
import app.printdesk.model.ReportSlice
import app.printdesk.model.SavePrintStatus
import app.printdesk.model.SavePrinter
import app.printdesk.model.OptionKind
import app.printdesk.model.ProjectOption
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SaveOptions
import app.printdesk.model.SlotChoice
import app.printdesk.model.StatusSource
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.ZipIo
import app.printdesk.status.PrinterActivity
import app.printdesk.status.PrinterState
import app.printdesk.status.SaveMachine
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory

private const val HOST = "192.0.2.10"

/** A project of one plate without any slot, so that a job of it needs nothing else. */
internal fun ServerGraph.plainProject(name: String = "Pocket Case"): String {
  val settings = """{"filament_settings_id":["a"],"filament_colour":["#000000"]}"""
  val model = """<config><object id="1"><metadata key="name" value="Case"/><metadata key="extruder" value="1"/>""" +
    """<part id="10" subtype="normal_part"><metadata key="name" value="Case"/></part></object>""" +
    """<plate><metadata key="plater_id" value="1"/><model_instance><metadata key="object_id" value="1"/></model_instance></plate></config>"""
  val file = ZipIo.write(
    ThreeMfArchive(
      linkedMapOf(ThreeMfArchive.PROJECT_SETTINGS to settings.encodeToByteArray(), ThreeMfArchive.MODEL_SETTINGS to model.encodeToByteArray()),
    ),
  )
  val pla = this.settings.saveMaterial(null, SaveMaterial("PLA $name", "PLA"))!!
  val black = options.createColor(SaveColor("Black", "#101010", pla.id))
  val made = projects.confirm(imports.create("a.3mf", file).id, ConfirmImport(name, listOf(SlotChoice(1, "Body")), listOf(JobChoice(1, "Case"))))!!
  options.saveOptions(
    made,
    SaveOptions(
      listOf(ProjectOption("Color", OptionKind.COLOR, slot = "Body", allowedColors = listOf(black.id), defaultColor = black.id)),
    ),
  )
  return made.id
}

class PrintFollowingTest {
  private val now = AtomicLong(TEST_NOW)

  /** A job of some copies, and machines that say what the test has them say. */
  private inner class Scene(val graph: ServerGraph, private val listener: LiveHub.Listener) {
    val p1s = graph.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
    private val follower = PrintFollower(graph.printJobs, now::get)
    private val project = graph.plainProject()
    private val rows = listOf("left" to "01P00A000000000", "right" to "01P00A000000001").associate { (id, serial) ->
      graph.db.machineQueries.insertMachine(id, id.replaceFirstChar(Char::uppercase), p1s.id, HOST, serial, "", "", TEST_NOW, null)
      id to graph.db.machineQueries.machineById(id).executeAsOne()
    }

    fun job(copies: Int = 1, sent: Boolean = true): PrintJob {
      val made = graph.printJobs.create(CreatePrintJob(project, "For the shop", copies, listOf(PlateCopies("Case", listOf(CopiesOn(copies, "left"))))))
      for (print in made.prints) {
        graph.printJobs.reportSlice(made.id, print.id, ReportSlice(p1s.id, PrintSlice(3600, 12.5, listOf(12.5), "a".repeat(64), "desk")))
        if (sent) graph.printJobs.markSent(made.id, print.id)
      }
      notifications()
      return graph.printJobs.get(made.id)!!
    }

    suspend fun says(activity: PrinterActivity, name: String?, percent: Int? = null, machine: String = "left", first: Boolean = false, file: String? = null) =
      follower.reported(rows.getValue(machine), Heard.State(state(activity, name, percent, file), first))

    fun PrintJob.now() = graph.printJobs.get(id)!!
    fun PrintJob.print(at: Int = 0) = now().prints[at]
    fun PrintJob.file(at: Int = 0) = "Pocket Case ${prints[at].code}"
    fun PrintJob.set(status: PrintStatus, at: Int = 0) = graph.printJobs.saveStatus(id, prints[at].id, SavePrintStatus(status))!!

    /** Everything told since the last time this was asked. */
    fun told() = generateSequence { listener.queue.tryReceive().getOrNull() }.map { LiveMessage.decode(it)!! }.toList()
    fun notifications() = told().filterIsInstance<LiveMessage.Notification>()
  }

  private fun state(activity: PrinterActivity, name: String?, percent: Int?, file: String? = null) =
    PrinterState(activity, activity.name, percent, null, null, null, name, emptyList(), emptyList(), emptyList(), 0, file)

  private fun scene(block: suspend Scene.() -> Unit) {
    val dir = Files.createTempDirectory("printdesk-test").toFile()
    val live = LiveHub(now::get, queueSize = 1000)
    val graph = ServerGraph(Config(dir, 0), now::get, printerStatus = NoPrinters, live = live)
    try {
      val listener = live.join(null) {}
      runBlocking { Scene(graph, listener).block() }
    } finally {
      graph.close()
      dir.deleteRecursively()
    }
  }

  private fun JobPrint.brief() = listOf(status, statusSource, progress, message)

  @Test
  fun `the last prints that ended are known for each machine, newest first`() = scene {
    val job = job(4)
    for (at in 0..2) {
      now.addAndGet(1000)
      says(PrinterActivity.PRINTING, job.file(at), percent = 50)
      says(if (at == 1) PrinterActivity.FAILED else PrinterActivity.FINISHED, job.file(at), percent = 60)
    }
    now.addAndGet(1000)
    says(PrinterActivity.PRINTING, job.file(3), machine = "right")
    fun ended(limit: Int) = graph.printJobs.lastEnded(limit).map { Triple(it.print.machineId, it.print.copy, it.print.status) }
    val all = listOf(Triple("left", 3, PrintStatus.DONE), Triple("left", 2, PrintStatus.ATTENTION), Triple("left", 1, PrintStatus.DONE))
    assertEquals(all, ended(3))
    assertEquals(all.take(2), ended(2))
    assertEquals(listOf(job.id, "For the shop", "Pocket Case", 4), graph.printJobs.lastEnded(1).single().let { listOf(it.jobId, it.jobName, it.projectName, it.quantity) })

    // Not printed after all, and printed on another machine.
    job.set(PrintStatus.CANCELLED, 2)
    says(PrinterActivity.FINISHED, job.file(3), machine = "right")
    assertEquals(all.drop(1) + Triple("right", 4, PrintStatus.DONE), ended(3))
    assertFailsWith<InvalidException> { ended(0) }
  }

  @Test
  fun `a print goes from sent to printing to done as the machine says, and each is told once`() = scene {
    val job = job()
    told()
    now.addAndGet(1000)
    says(PrinterActivity.PREPARING, job.file(), percent = 100)
    assertEquals(listOf(PrintStatus.PRINTING, StatusSource.MACHINE, 0, null), job.print().brief(), "the 100% is from the print before")
    assertEquals(TEST_NOW + 1000, job.print().startedAtEpochMillis)
    assertEquals(listOf<LiveMessage>(LiveMessage.JobChanged(job.id, job.projectId)), told())

    now.addAndGet(60_000)
    says(PrinterActivity.PRINTING, job.file(), percent = 61)
    assertEquals(61, job.print().progress)
    says(PrinterActivity.PAUSED, job.file(), percent = 61)
    assertEquals("Paused on the printer", job.print().message)
    says(PrinterActivity.PRINTING, job.file(), percent = 61)
    assertNull(job.print().message)
    assertEquals(emptyList(), notifications())

    says(PrinterActivity.FINISHED, job.file(), percent = 100)
    val done = job.print()
    assertEquals(listOf(PrintStatus.DONE, StatusSource.MACHINE, 100, null), done.brief())
    assertEquals(now.get(), done.finishedAtEpochMillis)
    val (print, whole) = notifications().also { assertEquals(2, it.size) }
    assertEquals(
      LiveMessage.Notification(print.id, NotificationKind.PRINT_FINISHED, job.id, "For the shop", job.projectId, done.id, "Case", 1, "Left", "Finished printing", now.get()),
      print,
    )
    assertEquals(NotificationKind.JOB_FINISHED to null, whole.kind to whole.printId)
    assertTrue(print.id != whole.id)

    repeat(3) { says(PrinterActivity.FINISHED, job.file(), percent = 100) }
    says(PrinterActivity.FINISHED, job.file(), percent = 100, first = true)
    assertEquals(emptyList(), told())
  }

  @Test
  fun `progress is saved and told only now and then`() = scene {
    val job = job()
    says(PrinterActivity.PRINTING, job.file(), percent = 1)
    told()
    for (percent in 2..5) {
      now.addAndGet(1000)
      says(PrinterActivity.PRINTING, job.file(), percent = percent)
    }
    assertEquals(1 to emptyList<LiveMessage>(), job.print().progress to told())
    now.addAndGet(6000)
    says(PrinterActivity.PRINTING, job.file(), percent = 6)
    assertEquals(6 to 1, job.print().progress to told().size)
  }

  @Test
  fun `a print that stops at the printer needs attention, and goes on when it is started again there`() = scene {
    val job = job()
    says(PrinterActivity.PRINTING, job.file(), percent = 61)
    says(PrinterActivity.FAILED, job.file(), percent = 61)
    assertEquals(listOf(PrintStatus.ATTENTION, StatusSource.MACHINE, 61, "Stopped on the printer at 61%"), job.print().brief())
    val told = notifications().single()
    assertEquals(listOf(NotificationKind.PRINT_NEEDS_ATTENTION, "Stopped on the printer at 61%"), listOf(told.kind, told.message))

    says(PrinterActivity.FAILED, job.file(), percent = 61)
    // Another print is getting ready, and its name has not come yet.
    says(PrinterActivity.PREPARING, job.file(), percent = 0)
    assertEquals(PrintStatus.ATTENTION, job.print().status)
    says(PrinterActivity.PRINTING, job.file(), percent = 2)
    assertEquals(listOf(PrintStatus.PRINTING, StatusSource.MACHINE, 2, null), job.print().brief())
    assertNull(job.print().finishedAtEpochMillis)
    assertEquals(emptyList(), notifications())
  }

  @Test
  fun `the code is trusted over the machine the print was meant for`() = scene {
    val job = job()
    says(PrinterActivity.PRINTING, job.file(), percent = 5, machine = "right")
    assertEquals("right" to "Right", job.print().machineId to job.print().machineName)

    // The same file on the other machine too: it stays with the one it was first seen on.
    says(PrinterActivity.PRINTING, job.file(), percent = 50, machine = "left")
    says(PrinterActivity.FINISHED, job.file(), machine = "left")
    assertEquals("right" to PrintStatus.PRINTING, job.print().machineId to job.print().status)
    says(PrinterActivity.FINISHED, job.file(), machine = "right")
    assertEquals(PrintStatus.DONE, job.print().status)
  }

  @Test
  fun `only the very print that is named changes`() = scene {
    val job = job(copies = 12)
    says(PrinterActivity.PRINTING, job.file(11), percent = 5)
    assertEquals(listOf(12), job.now().prints.filter { it.status == PrintStatus.PRINTING }.map { it.copy })
    // From the file, when the name does not say; and sent without the desktop having said so.
    val other = job(copies = 2, sent = false)
    says(PrinterActivity.PRINTING, "plate_1", percent = 5, machine = "right", file = "/cache/${other.file(1)}.gcode.3mf")
    assertEquals(listOf(PrintStatus.READY, PrintStatus.PRINTING), other.now().prints.map { it.status })
    says(PrinterActivity.PRINTING, "Something else", percent = 5, machine = "right")
    says(PrinterActivity.PRINTING, null, percent = 5, machine = "right")
    says(PrinterActivity.PRINTING, "PD-222222-1", percent = 5, machine = "right")
  }

  @Test
  fun `what a person said is done or cancelled stays so`() = scene {
    for (status in listOf(PrintStatus.DONE, PrintStatus.CANCELLED)) {
      val job = job()
      says(PrinterActivity.PRINTING, job.file(), percent = 90)
      job.set(status)
      told()
      says(PrinterActivity.PRINTING, job.file(), percent = 95)
      says(PrinterActivity.FINISHED, job.file(), percent = 100)
      says(PrinterActivity.FAILED, job.file(), percent = 100, first = true)
      assertEquals(status to StatusSource.MANUAL, job.print().status to job.print().statusSource)
      assertEquals(emptyList(), told())
    }
  }

  @Test
  fun `a print sent again is not done because the machine still names it from before`() = scene {
    val job = job()
    says(PrinterActivity.PRINTING, job.file(), percent = 90)
    says(PrinterActivity.FAILED, job.file(), percent = 90)
    job.set(PrintStatus.READY)
    graph.printJobs.markSent(job.id, job.print().id)

    says(PrinterActivity.FAILED, job.file(), percent = 90)
    says(PrinterActivity.FAILED, job.file(), percent = 90, first = true) // connected again
    assertEquals(PrintStatus.SENT, job.print().status)

    says(PrinterActivity.PREPARING, job.file(), percent = 0)
    says(PrinterActivity.FINISHED, job.file(), percent = 100)
    assertEquals(PrintStatus.DONE, job.print().status)
  }

  @Test
  fun `an end that came while the server was not listening is still found`() = scene {
    val sent = job()
    says(PrinterActivity.FINISHED, sent.file(), percent = 100)
    assertEquals(PrintStatus.SENT, sent.print().status, "while listening, a name can come before the activity does")
    val other = job()
    says(PrinterActivity.FINISHED, other.file(), percent = 100, machine = "right", first = true)
    assertEquals(PrintStatus.DONE, other.print().status)
  }

  @Test
  fun `a print its machine no longer mentions needs attention after a while`() = scene {
    val job = job()
    says(PrinterActivity.PRINTING, job.file(), percent = 30)
    says(PrinterActivity.PRINTING, "Something else", percent = 1)
    now.addAndGet(59_000)
    says(PrinterActivity.PRINTING, job.file(), percent = 31)
    says(PrinterActivity.PRINTING, "Something else", percent = 1)
    now.addAndGet(59_000)
    says(PrinterActivity.IDLE, job.file())
    assertEquals(PrintStatus.PRINTING, job.print().status)
    now.addAndGet(1_000)
    says(PrinterActivity.IDLE, job.file())
    assertEquals(PrintStatus.ATTENTION to "No longer printing, last seen at 31%. How it ended was not seen.", job.print().status to job.print().message)
    assertEquals(listOf(NotificationKind.PRINT_NEEDS_ATTENTION), notifications().map { it.kind })
  }

  @Test
  fun `a job is finished with its last print, however that one ends, if any was done`() = scene {
    val job = job(copies = 3)
    says(PrinterActivity.PRINTING, job.file(0))
    says(PrinterActivity.FINISHED, job.file(0))
    job.set(PrintStatus.DONE, 1)
    assertEquals(listOf(NotificationKind.PRINT_FINISHED), notifications().map { it.kind }, "nobody has to be told what they did themselves")
    job.set(PrintStatus.CANCELLED, 2)
    assertEquals(listOf(NotificationKind.JOB_FINISHED), notifications().map { it.kind })

    val dropped = job()
    dropped.set(PrintStatus.CANCELLED)
    assertEquals(emptyList(), notifications())
  }

  @Test
  fun `the name of each new print is logged once, without what identifies the printer`() {
    val logger = LoggerFactory.getLogger(PrintFollower::class.java) as Logger
    val lines = ListAppender<ILoggingEvent>().apply { start() }
    logger.addAppender(lines)
    try {
      scene {
        val job = job()
        repeat(3) { says(PrinterActivity.PRINTING, job.file(), percent = it, file = "/01P00A000000000/$HOST\u001b/a.gcode") }
        says(PrinterActivity.FINISHED, job.file())
        says(PrinterActivity.PRINTING, "Else 01p00a000000000")
      }
    } finally {
      logger.detachAppender(lines)
    }
    val said = lines.list.map { it.formattedMessage }
    assertEquals(2, said.size, said.toString())
    assertTrue("name 'Pocket Case PD-" in said[0] && "print code PD-" in said[0], said[0])
    assertFalse('\u001b' in said[0])
    assertTrue("print code none" in said[1])
  }

  @Test
  fun `a real connection moves a print along, end to end`() {
    FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
      withServer(secrets = Secrets.fromText(Secrets.newKey()), printers = FakeNetwork(HOST to printer), watch = QUICK) {
        val p1s = graph.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
        val machine = assertNotNull(graph.machines.save(null, SaveMachine("Left", p1s.id, HOST, TEST_SERIAL, TEST_CODE)))
        val jobs = graph.printJobs
        val job = jobs.create(CreatePrintJob(graph.plainProject(), "For the shop", 1, listOf(PlateCopies("Case", listOf(CopiesOn(1, machine.id))))))
        val print = job.prints.single()
        jobs.reportSlice(job.id, print.id, ReportSlice(p1s.id, PrintSlice(3600, 12.5, listOf(12.5), "a".repeat(64), "desk")))
        jobs.markSent(job.id, print.id)
        graph.machines.status(machine.id)
        suspend fun once(status: PrintStatus) = eventually { jobs.get(job.id)!!.prints.single().takeIf { it.status == status } }

        printer.say("""{"print":{"gcode_state":"PREPARE","mc_percent":0,"subtask_name":"Case ${print.code}"}}""")
        once(PrintStatus.PRINTING)
        printer.say("""{"print":{"gcode_state":"FINISH","mc_percent":100}}""")
        assertEquals(StatusSource.MACHINE, once(PrintStatus.DONE).statusSource)
      }
    }
  }
}
