package app.printdesk.server

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import app.printdesk.live.LiveMessage
import app.printdesk.model.ApiError
import app.printdesk.model.CopiesOn
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.JobPrint
import app.printdesk.model.PlateCopies
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintSlice
import app.printdesk.model.PrintStatus
import app.printdesk.model.ReportSlice
import app.printdesk.model.SaveColor
import app.printdesk.model.SavePrintMachine
import app.printdesk.model.SavePrintStatus
import app.printdesk.model.SavePrinter
import app.printdesk.model.StatusSource
import app.printdesk.status.FilamentTray
import app.printdesk.status.LanReadiness
import app.printdesk.status.LanSendPlan
import app.printdesk.status.LanSending
import app.printdesk.status.Machine
import app.printdesk.status.SaveLanSending
import app.printdesk.status.SaveMachine
import app.printdesk.status.SendOverLan
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.ZipIo
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.utils.io.ByteReadChannel
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory

private const val HOST = "192.0.2.10"

/** Sending prints straight to a machine (D116), to a printer that only pretends. */
class LanSendTest {
  private val now = AtomicLong(TEST_NOW)

  private inner class Scene(val server: TestServer, val printer: SimulatedPrinter, val machine: Machine) {
    val graph get() = server.graph
    private val project = graph.plainProject()
    private val printerId = machine.printerId
    val listener = graph.live.join(null) {}

    suspend fun job(copies: Int = 1, content: ByteArray = slicedFile(), grams: List<Double> = listOf(12.5)): PrintJob {
      val made = graph.printJobs.create(CreatePrintJob(project, "For the shop", copies, listOf(PlateCopies("Case", listOf(CopiesOn(copies, machine.id))))))
      val fingerprint = MessageDigest.getInstance("SHA-256").digest(content).joinToString("") { "%02x".format(it) }
      for (print in made.prints) graph.printJobs.reportSlice(made.id, print.id, ReportSlice(printerId, PrintSlice(3600, 12.5, grams, fingerprint, "desk")))
      graph.slicedFiles.receive(fingerprint, ByteReadChannel(content))
      return graph.printJobs.get(made.id)!!
    }

    suspend fun <T> post(path: String, serializer: KSerializer<T>, body: T) = server.client.post("/api/v1$path") { contentType(ContentType.Application.Json); setBody(Json.encodeToString(serializer, body)) }
    private fun PrintJob.path(at: Int) = "/jobs/$id/prints/${prints[at].id}"
    suspend fun PrintJob.send(at: Int = 0, how: SendOverLan = SendOverLan()): HttpResponse = post(path(at) + "/send-lan", SendOverLan.serializer(), how)
    suspend fun PrintJob.check(how: SendOverLan = SendOverLan()): LanSendPlan =
      Json.decodeFromString(LanSendPlan.serializer(), post(path(0) + "/send-lan/check", SendOverLan.serializer(), how).bodyAsText())

    fun PrintJob.now(at: Int = 0): JobPrint = graph.printJobs.get(id)!!.prints[at]
    suspend fun PrintJob.once(at: Int = 0, what: (JobPrint) -> Boolean): JobPrint = eventually { now(at).takeIf(what) }

    /** Sends it, and answers what the print says once that has failed. */
    suspend fun PrintJob.failsToSend(): String {
      assertEquals(HttpStatusCode.Accepted, send().status)
      val print = once { it.lanSend == null && it.message != null }
      assertEquals(PrintStatus.READY to false, print.status to print.sentOverLan)
      assertNull(print.sentAtEpochMillis)
      return print.message!!
    }

    suspend fun refusal(response: HttpResponse): String {
      assertEquals(HttpStatusCode.Conflict, response.status)
      return Json.decodeFromString(ApiError.serializer(), response.bodyAsText()).error
    }

    suspend fun sending(): LanSending = Json.decodeFromString(LanSending.serializer(), server.client.get("/api/v1/machines/${machine.id}/lan-send").bodyAsText())

    suspend fun switch(on: Boolean): LanSending = Json.decodeFromString(
      LanSending.serializer(),
      server.client.put("/api/v1/machines/${machine.id}/lan-send") { contentType(ContentType.Application.Json); setBody(Json.encodeToString(SaveLanSending.serializer(), SaveLanSending(on))) }.bodyAsText(),
    )

    /** Has the printer say something, and waits until the server knows. */
    suspend fun printerSays(change: SimulatedPrinter.() -> Unit) {
      printer.change()
      printer.mqtt.say(printer.status(""","layer_num":${++said}"""))
      eventually { graph.machines.status(machine.id)?.state?.takeIf { it.layer == said } }
    }

    private var said = 1000

    fun told(): List<LiveMessage> = generateSequence { listener.queue.tryReceive().getOrNull() }.map(LiveMessage::decode).toList().filterNotNull()
  }

  private fun scene(
    switchedOn: Boolean = true, model: String = "Bambu Lab P1S", confirmWithin: Duration = 5.seconds, serial: String = TEST_SERIAL,
    prepare: SimulatedPrinter.() -> Unit = {}, block: suspend Scene.() -> Unit,
  ) = SimulatedPrinter(serial).use { printer ->
    printer.prepare()
    withServer(
      clock = now::get, secrets = Secrets.fromText(Secrets.newKey()), printers = FakeNetwork(HOST to printer.mqtt), watch = QUICK,
      printerFiles = printer.files, lanTiming = LanTiming(confirmWithin = confirmWithin, tellEvery = Duration.ZERO),
    ) {
      val p1s = graph.settings.savePrinter(null, SavePrinter(model, model))!!
      val machine = graph.machines.save(null, SaveMachine("Left", p1s.id, HOST, serial, TEST_CODE))!!
      assertFalse(machine.lanSend)
      if (switchedOn) graph.lanSends.switch(machine.id, true)
      eventually { graph.machines.status(machine.id)?.state }
      Scene(this, printer, machine).block()
      // Whatever a test does: nothing but the two messages there are, to the one topic.
      assertEquals(emptyList(), printer.mqtt.strayTopics)
      assertEquals(emptyList(), printer.mqtt.requests.filterNot { "pushall" in it || "\"project_file\"" in it })
      assertTrue(printer.ftp.commands.all { it.substringBefore(' ') in setOf("USER", "PBSZ", "PROT", "TYPE", "PASV", "STOR", "SIZE", "DELE", "QUIT") })
    }
  }

  @Test
  fun `it is off until switched on, and then off again for another certificate`() = scene(switchedOn = false) {
    val job = job()
    assertEquals(false to LanReadiness.ACCEPTS, sending().let { it.enabled to it.readiness })
    assertTrue("switched off for Left" in refusal(job.send()))
    told()
    assertTrue(switch(true).enabled)
    eventually { told().firstOrNull { it is LiveMessage.MachinesChanged } }
    assertEquals(listOf(true), graph.machines.list().machines.map { it.lanSend })
    // A new name changes nothing about that; being another printer does.
    graph.machines.save(machine.id, SaveMachine("Port", machine.printerId, HOST, TEST_SERIAL))
    assertTrue(sending().enabled)
    val row = graph.db.machineQueries.machineById(machine.id).executeAsOne()
    graph.db.machineQueries.updateMachine(row.name, row.printer_id, row.host, row.serial, "another", row.sealed_code, row.issuer_verified, row.id)
    assertEquals(false to true, sending().let { it.enabled to it.offSinceMachineChanged })
    // Which is said until a person has switched it, either way.
    assertEquals(false to false, switch(false).let { it.enabled to it.offSinceMachineChanged })
    assertEquals(emptyList(), printer.commands)
    assertEquals(emptyList(), printer.ftp.commands)
    assertEquals(HttpStatusCode.NotFound, server.client.get("/api/v1/machines/none/lan-send").status)
  }

  @Test
  fun `a print is uploaded, started and followed`() = scene {
    val job = job()
    told()
    val answer = job.send()
    assertEquals(HttpStatusCode.Accepted, answer.status)
    assertNotNull(Json.decodeFromString(PrintJob.serializer(), answer.bodyAsText()).prints.single().lanSend)
    val print = job.once { it.sentOverLan && it.lanSend == null }
    assertEquals(PrintStatus.PRINTING to StatusSource.MACHINE, print.status to print.statusSource)
    assertEquals(TEST_NOW, print.sentAtEpochMillis)
    assertNull(print.message)
    assertTrue(told().any { it is LiveMessage.JobChanged && it.jobId == job.id })

    val name = "Pocket Case - Case ${print.code}"
    val file = name.replace(' ', '_') + ".gcode.3mf"
    assertEquals(listOf(name), printer.begun)
    assertEquals(setOf(file), printer.ftp.files.keys.toSet())
    assertEquals(listOf(true), printer.ftp.reused)
    val command = printer.commands.single()
    fun said(key: String) = command.getValue(key).jsonPrimitive
    assertEquals("ftp://$file", said("url").content)
    assertEquals("Metadata/plate_1.gcode", said("param").content)
    assertEquals(MessageDigest.getInstance("MD5").digest(slicedFile()).joinToString("") { "%02x".format(it) }, said("md5").content)
    assertEquals(JsonArray(listOf(JsonPrimitive(-1), JsonPrimitive(0))), command["ams_mapping"])
    assertEquals("[{\"ams_id\":255,\"slot_id\":255},{\"ams_id\":0,\"slot_id\":0}]", command["ams_mapping2"].toString())
    assertEquals(listOf("true", "1", "true", "false"), listOf("bed_leveling", "auto_bed_leveling", "vibration_cali", "timelapse").map { said(it).content })

    printer.goTo("FINISH")
    assertEquals(true, job.once { it.status == PrintStatus.DONE }.sentOverLan)
    // Once it is on its way it is not sent again, however often someone asks.
    assertTrue("not ready" in refusal(job.send()))
    assertEquals(1, printer.commands.size)
    assertEquals(0, graph.db.lanStartQueries.all().executeAsList().size)
  }

  @Test
  fun `looking first says what would happen and does nothing`() = scene {
    val job = job()
    val plan = job.check()
    assertEquals(true to emptyList<String>(), plan.canSend to plan.problems)
    assertEquals(listOf(2 to "A1"), plan.filaments.map { it.number to it.trayName })
    assertEquals(slicedFile().size.toLong(), plan.sizeBytes)
    assertEquals(listOf("A1" to true, "A2" to false), plan.filaments.single().options.map { it.name to it.canUse }.take(2))
    // What a picture of it takes, with what the job calls its colors.
    assertEquals(12.5, plan.filaments.single().grams)
    val units = plan.loaded.associate { it.name to it.slots.map { slot -> slot.name } }
    assertEquals(listOf("A1", "A2"), units.getValue("AMS 1").take(2))
    assertEquals("A2 holds PETG, not PLA.", plan.filaments.single().options[1].reason)
    assertEquals("Black", plan.filaments.single().colorName)
    assertEquals(listOf("Black", null), plan.loaded.first().slots.take(2).map { it.colorName })
    graph.options.saveColor(null, SaveColor("Chalk", "#FFFFFF"))
    assertEquals("Chalk", job.check().loaded.first().slots[1].colorName)
    val other = job.check(SendOverLan(listOf(FilamentTray(2, 0, 1))))
    assertEquals(other.problems, other.filaments.map { it.problem })
    assertEquals(listOf("Filament 2 (PLA #101010) is to come from A2, which holds PETG."), other.problems)
    assertEquals(listOf("A tray was chosen for filament 1, which the print does not use."), job.check(SendOverLan(listOf(FilamentTray(1, 0, 0)))).problems)
    printerSays { trays = listOf(SimulatedPrinter.tray(0, "PLA", "FF0000FF", "GFA00")) }
    assertEquals(listOf("Filament 2 (PLA #101010) is in another color: #FF0000 in A1."), job.check().problems)
    assertTrue("another color" in refusal(job.send()))
    // Which a person can want all the same.
    job.check(SendOverLan(listOf(FilamentTray(2, 0, 0)))).let { assertEquals(true to listOf("A1 is another color: #FF0000."), it.canSend to it.warnings) }
    assertEquals(emptyList(), printer.ftp.commands)
    assertEquals(emptyList(), printer.commands)
    assertNull(job.now().message)
  }

  @Test
  fun `a file for another printer or nozzle, or that is no plate, is refused`() {
    scene {
      assertTrue("sliced for 'Bambu Lab P2S', and Left is another kind" in refusal(job(content = slicedFile(model = "Bambu Lab P2S")).send()))
      assertTrue("only for the P1S and the P2S" in refusal(job(content = slicedFile(model = "Bambu Lab X1 Carbon")).send()))
      assertTrue("0.6 mm nozzle" in refusal(job(content = slicedFile(nozzle = "0.6")).send()))
      assertTrue("exactly one sliced plate" in refusal(job(content = "no zip".encodeToByteArray()).send()))
      assertTrue("exactly one sliced plate" in refusal(job(content = slicedFile(plates = 2)).send()))
      val gone = job()
      graph.config.dataDir.resolve("sliced").deleteRecursively()
      assertTrue("does not have the sliced file" in refusal(gone.send()))
      assertEquals(emptyList(), printer.ftp.commands)
    }
    // Entered as a P2S, but its serial is a P1S's.
    scene(model = "Bambu Lab P2S") { assertTrue("another kind" in refusal(job(content = slicedFile(model = "Bambu Lab P2S")).send())) }
  }

  @Test
  fun `a file that prints with fewer filaments than the plate has colors is refused`() = scene {
    // As the first real one was: four colors, and all of it sliced in the first (D123).
    val job = job(grams = listOf(2.03, 0.0, 0.0, 0.0))
    assertEquals("This slice uses 1 filament, but the plate has parts in 4, so some would come out in the wrong color. Slice it again before sending it.", refusal(job.send()))
    assertEquals(emptyList(), printer.ftp.commands)
  }

  @Test
  fun `a print in four colors is told of a tray for each, in the order of the file`() =
    scene(
      prepare = { trays = listOf("000000FF", "6C47B2FF", "5E43B7FF", "FFFFFFFF").mapIndexed { at, color -> SimulatedPrinter.tray(at, "PLA", color, "GFA00") } },
    ) {
      val job = job(content = slicedFile(used = listOf("#5E43B7", "#FFFFFF", "#000000", "#6C47B2")), grams = List(4) { 1.0 })
      assertEquals(listOf("A3", "A4", "A1", "A2"), job.check().filaments.map { it.trayName })
      job.send()
      job.once { it.sentOverLan }
      val command = printer.commands.single()
      assertEquals(listOf("true", "[2,3,0,1]"), listOf("use_ams", "ams_mapping").map { command[it].toString() })
      assertEquals(listOf(2, 3, 0, 1).joinToString(",", "[", "]") { """{"ams_id":0,"slot_id":$it}""" }, command["ams_mapping2"].toString())
    }

  @Test
  fun `a machine that is busy, away or without a card is sent nothing`() = scene {
    val job = job()
    for (busy in listOf("PREPARE", "RUNNING", "PAUSE")) {
      printerSays { activity = busy }
      assertTrue("busy" in refusal(job.send()))
    }
    printerSays { activity = "SOMETHING" }
    assertTrue("does not say that it is idle" in refusal(job.send()))
    printerSays { activity = "FAILED"; hasCard = false }
    assertEquals("There is no SD card in Left.", refusal(job.send()))
    printer.mqtt.close()
    printer.mqtt.hangUp()
    eventually { job.check().problems.takeIf { it == listOf("Left is not connected right now.") } }
    assertEquals(LanReadiness.UNKNOWN, sending().readiness)
    assertEquals(emptyList(), printer.ftp.commands)
  }

  @Test
  fun `a P2S without a USB drive is warned of beforehand, and its refusal says what it needs`() =
    // As the first real one did (D122): 553 to the file, and with a drive in it the same print went well.
    scene(model = "Bambu Lab P2S", serial = P2S_SERIAL, prepare = { hasCard = false; ftp.storage = FakeFtps.Storage.MISSING }) {
      val job = job(content = slicedFile(model = "Bambu Lab P2S"))
      assertEquals(true to listOf("Left says that no USB drive is plugged in. It needs one to receive files over the network."), job.check().let { it.canSend to it.warnings })
      val message = job.failsToSend()
      assertTrue(message.startsWith("Left could not write the file (553 \"Could not create file.\"). It needs a USB drive plugged in"), message)
      assertEquals(emptyList(), printer.commands)
      // One that goes on saying so with a drive in it can still be sent to.
      printer.ftp.storage = FakeFtps.Storage.FINE
      job.send()
      assertNull(job.once { it.sentOverLan }.message)
    }

  @Test
  fun `a failed upload is one line in the log, with the step and the answer`() {
    val lines = CopyOnWriteArrayList<String>()
    val logger = LoggerFactory.getLogger(PrinterFiles::class.java) as Logger
    val appender = object : AppenderBase<ILoggingEvent>() { override fun append(event: ILoggingEvent) { lines += event.formattedMessage } }
    appender.start()
    logger.addAppender(appender)
    try {
      scene(prepare = { ftp.storage = FakeFtps.Storage.MISSING; ftp.cannotWrite = "550 Permission denied." }) {
        val job = job()
        assertTrue("Check that its SD card is in" in job.failsToSend())
        assertEquals("uploading print ${job.now().code} to machine 'Left' failed at STOR: 550 \"Permission denied.\"; the machine says it has a card or drive: true", lines.single { job.now().code in it })
      }
    } finally {
      logger.detachAppender(appender)
    }
  }

  @Test
  fun `a machine that says it is not in Developer Mode is sent nothing`() = scene(prepare = { saysDeveloperMode = false }) {
    assertEquals(LanReadiness.REFUSES, sending().readiness)
    assertTrue("Developer Mode" in refusal(job().send()))
    assertEquals(emptyList(), printer.ftp.commands)
  }

  @Test
  fun `a machine that does not say so and refuses is given its storage back`() {
    for (way in listOf(SimulatedPrinter.Unsigned.REFUSES, SimulatedPrinter.Unsigned.WARNS)) {
      scene(prepare = { saysDeveloperMode = null; onUnsigned = way }) {
        assertEquals(LanReadiness.UNKNOWN, sending().readiness)
        val job = job()
        assertTrue("whether Developer Mode is on" in job.check().warnings.single())
        assertTrue("only takes prints from Bambu Lab's own software" in job.failsToSend())
        assertEquals(emptySet(), printer.ftp.files.keys.toSet())
        assertEquals(emptyList(), printer.begun)
      }
    }
  }

  @Test
  fun `a machine that says nothing is not told twice, and is believed when it begins after all`() =
    scene(confirmWithin = 300.milliseconds, prepare = { saysDeveloperMode = null; onUnsigned = SimulatedPrinter.Unsigned.IGNORES }) {
      val (job, other) = job() to job()
      assertTrue("did not show" in job.failsToSend())
      // The file stays, as it may yet be printed.
      assertEquals(1, printer.ftp.files.size)
      for (again in listOf(job, other)) assertTrue("has not answered" in refusal(again.send()))
      assertEquals(1, printer.commands.size)

      printer.name = "Pocket Case - Case ${job.now().code}"
      printer.goTo("RUNNING")
      assertEquals(PrintStatus.PRINTING, job.once { it.sentOverLan }.status)
      val left = eventually { graph.db.lanStartQueries.all().executeAsList().takeIf { it.isEmpty() } }
      assertEquals(0, left.size)
    }

  @Test
  fun `after a while without an answer it can be sent again`() = scene(confirmWithin = 300.milliseconds, prepare = { onUnsigned = SimulatedPrinter.Unsigned.IGNORES }) {
    val job = job()
    job.failsToSend()
    now.addAndGet(4 * 60_000)
    printer.onUnsigned = SimulatedPrinter.Unsigned.TAKES
    job.send()
    job.once { it.status == PrintStatus.PRINTING && it.sentOverLan }
    assertEquals(2, printer.commands.map { it["task_id"] }.toSet().size)
    assertEquals(1, printer.begun.size)
  }

  @Test
  fun `a file that arrives changed or is lost is not printed`() {
    scene(prepare = { ftp.garbles = true }) {
      assertTrue("md5 check failed" in job().failsToSend())
      assertEquals(emptySet(), printer.ftp.files.keys.toSet())
    }
    scene(prepare = { losesFiles = true }) {
      assertTrue("did not find the file under the address" in job().failsToSend())
      assertEquals(emptyList(), printer.begun)
    }
  }

  @Test
  fun `a failed upload starts nothing and leaves nothing`() = scene {
    val job = job()
    printer.ftp.storage = FakeFtps.Storage.FULL
    assertEquals("The printer's storage is full (452 \"Insufficient storage space.\").", job.failsToSend())
    printer.ftp.storage = FakeFtps.Storage.FINE
    printer.ftp.breaksAfter = 1000
    graph.printJobs.saveStatus(job.id, job.prints[0].id, SavePrintStatus(PrintStatus.READY))
    assertTrue("broke while the file was being sent" in job.failsToSend())
    assertEquals(emptySet(), printer.ftp.files.keys.toSet())
    assertEquals(emptyList(), printer.commands)
    // And then it works, with the old reason gone.
    printer.ftp.breaksAfter = null
    job.send()
    assertNull(job.once { it.sentOverLan }.message)
  }

  @Test
  fun `each step of sending is one line in the log, which names no more than the machine and the print`() = LogOf(LanSends::class.java).use { log ->
    scene {
      val job = job(copies = 2)
      val (first, second) = job.prints.map { it.code }
      printer.ftp.breaksAfter = 1000
      job.failsToSend()
      log.says("sending print $first to machine 'Left'", "print $first was not sent to machine 'Left': the connection broke during the upload")
      printer.ftp.breaksAfter = null
      job.send(1)
      job.once(1) { it.sentOverLan }
      log.says("sending print $second to machine 'Left'", "the file of print $second is on machine 'Left'", "machine 'Left' began print $second")
    }
  }

  @Test
  fun `a machine that gets busy during the upload is left alone`() = scene {
    val job = job()
    printer.ftp.hold = CountDownLatch(1)
    job.send()
    eventually { printer.ftp.files.keys.firstOrNull() }
    printerSays { activity = "RUNNING"; name = "Something else" }
    printer.ftp.hold!!.countDown()
    assertEquals("Left is busy with another print.", job.once { it.message != null }.message)
    eventually { printer.ftp.files.isEmpty().takeIf { it } }
    assertEquals(emptyList(), printer.commands)
  }

  @Test
  fun `asking many times at once starts one print`() = scene {
    val job = job(copies = 2)
    printer.ftp.hold = CountDownLatch(1)
    val answers = coroutineScope { List(8) { async { job.send() } }.awaitAll() }
    assertEquals(setOf(HttpStatusCode.Accepted), answers.map { it.status }.toSet())
    assertTrue("is being sent to Left right now" in refusal(job.send(at = 1)))
    printer.ftp.hold!!.countDown()
    job.once { it.sentOverLan }
    delay(100)
    assertEquals(1, printer.commands.size)
    assertEquals(PrintStatus.READY, job.now(1).status)
  }

  @Test
  fun `changing a print calls off its upload, and only that is allowed`() = scene {
    val job = job()
    printer.ftp.hold = CountDownLatch(1)
    job.send()
    eventually { printer.ftp.files.keys.firstOrNull() }
    val id = job.prints[0].id
    assertTrue("is being sent to Left" in refusal(server.client.post("/api/v1/jobs/${job.id}/prints/$id/sent")))
    assertTrue("is being sent to Left" in refusal(server.client.post("/api/v1/jobs/${job.id}/prints/$id/reslice")))
    val moved = runCatching { graph.printJobs.saveMachine(job.id, id, SavePrintMachine(printerId = machine.printerId)) }
    assertTrue(moved.exceptionOrNull() is PrintNotReadyException)
    graph.printJobs.saveStatus(job.id, id, SavePrintStatus(PrintStatus.CANCELLED))
    eventually { printer.ftp.files.isEmpty().takeIf { it } }
    assertEquals(PrintStatus.CANCELLED, job.once { it.lanSend == null }.status)
    printer.ftp.hold!!.countDown()

    val second = job()
    printer.ftp.hold = CountDownLatch(1)
    second.send()
    eventually { printer.ftp.files.keys.firstOrNull() }
    graph.printJobs.delete(second.id)
    eventually { printer.ftp.files.isEmpty().takeIf { it } }
    printer.ftp.hold!!.countDown()
    assertEquals(emptyList(), printer.commands)
  }

  @Test
  fun `switching it off during the upload keeps the print from starting`() = scene {
    val job = job()
    printer.ftp.hold = CountDownLatch(1)
    job.send()
    eventually { printer.ftp.files.keys.firstOrNull() }
    switch(false)
    printer.ftp.hold!!.countDown()
    assertTrue("switched off" in job.once { it.message != null }.message!!)
    // For a printer without a machine that says nothing any more.
    assertNull(graph.printJobs.saveMachine(job.id, job.prints[0].id, SavePrintMachine(printerId = machine.printerId))!!.prints[0].message)
    assertEquals(emptyList(), printer.commands)
  }

  @Test
  fun `a server that stopped while starting a print says so, and does not start it again by itself`() = scene {
    val job = job()
    graph.db.lanStartQueries.insert(job.prints[0].id, machine.id, TEST_NOW)
    graph.db.lanStartQueries.insert("gone", "gone", TEST_NOW)
    graph.lanSends.afterRestart()
    assertTrue("Look at the machine" in job.now().message!!)
    assertTrue("has not answered" in refusal(job.send()))
    assertEquals(listOf(job.prints[0].id), graph.db.lanStartQueries.all().executeAsList().map { it.print_id })
    assertEquals(emptyList(), printer.commands)
  }

  @Test
  fun `a print marked as sent by hand is not one the server sent`() = scene {
    val job = job()
    graph.printJobs.markSent(job.id, job.prints[0].id)
    assertEquals(PrintStatus.SENT to false, job.now().let { it.status to it.sentOverLan })
  }

  companion object {
    private const val P2S_SERIAL = "22E00A000000001"

    /** A sliced file with two filaments listed and the second used, or all of [used], as far as sending reads it. */
    fun slicedFile(model: String = "Bambu Lab P1S", nozzle: String = "0.4", plates: Int = 1, used: List<String>? = null): ByteArray {
      val settings = """{"printer_model":"$model","nozzle_diameter":["$nozzle"],"filament_colour":${Json.encodeToString(used ?: listOf("#FFFFFF", "#101010"))}}"""
      val filaments = used?.mapIndexed { at, color -> at + 1 to color } ?: listOf(2 to "#101010")
      val info = (1..plates).joinToString("", "<config>", "</config>") {
        """<plate><metadata key="index" value="$it"/>""" +
          filaments.joinToString("") { (id, color) -> """<filament id="$id" tray_info_idx="GFA00" type="PLA" color="$color" used_m="4" used_g="12.5"/>""" } + "</plate>"
      }
      val entries = linkedMapOf(ThreeMfArchive.PROJECT_SETTINGS to settings.encodeToByteArray(), ThreeMfArchive.SLICE_INFO to info.encodeToByteArray())
      for (plate in 1..plates) entries["Metadata/plate_$plate.gcode"] = ByteArray(50_000) { (it * 31 % 251).toByte() }
      return ZipIo.write(ThreeMfArchive(entries))
    }
  }
}
