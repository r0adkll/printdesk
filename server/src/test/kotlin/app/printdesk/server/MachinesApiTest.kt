package app.printdesk.server

import app.printdesk.model.ApiError
import app.printdesk.model.SavePrinter
import app.printdesk.status.Machine
import app.printdesk.status.MachineNotRead
import app.printdesk.status.MachineStatus
import app.printdesk.status.MachineTest
import app.printdesk.status.Machines as MachineList
import app.printdesk.status.PrinterActivity
import app.printdesk.status.SaveMachine
import app.printdesk.status.StatusProblem.Kind
import app.printdesk.status.TestMachine
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.slf4j.LoggerFactory

private const val HOST = "192.0.2.10"
private const val OTHER_HOST = "192.0.2.11"
private const val OTHER_SERIAL = "01P00A000000001"

class MachinesApiTest {
  private val opened = mutableListOf<AutoCloseable>()

  @AfterTest
  fun closeAll() = opened.forEach { it.close() }

  private fun printer(serial: String = TEST_SERIAL, certificate: String = "first", reports: List<String> = listOf(FULL_REPORT), issued: Issued = Issued.BY_ROOT) =
    FakePrinter(certificateSerial = serial, certificate = certificate, issued = issued, onRequest = reports).also { opened += it }

  /** A server with a key and one printer, "P1S", to have machines of. Every answer is kept, to look for the code in. */
  private inner class Scene(private val server: TestServer) {
    val graph get() = server.graph
    val printerId = graph.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!.id
    val answers: MutableList<String> = Collections.synchronizedList(mutableListOf())

    suspend fun get(path: String) = server.client.get("/api/v1$path").kept()
    suspend fun delete(path: String) = server.client.delete("/api/v1$path").kept()

    suspend fun <T> post(path: String, serializer: KSerializer<T>, body: T) = server.client.post("/api/v1$path") {
      contentType(ContentType.Application.Json)
      setBody(Json.encodeToString(serializer, body))
    }.kept()

    suspend fun save(
      id: String? = null, name: String = "Left", printerId: String = this.printerId, host: String = HOST,
      serial: String = TEST_SERIAL, code: String? = TEST_CODE, accept: String? = null,
    ): HttpResponse {
      val body = SaveMachine(name, printerId, host, serial, code, accept)
      if (id == null) return post("/machines", SaveMachine.serializer(), body)
      return server.client.put("/api/v1/machines/$id") {
        contentType(ContentType.Application.Json)
        setBody(Json.encodeToString(SaveMachine.serializer(), body))
      }.kept()
    }

    suspend fun added(name: String = "Left", host: String = HOST, serial: String = TEST_SERIAL): Machine =
      save(name = name, host = host, serial = serial).also { assertEquals(HttpStatusCode.Created, it.status, it.bodyAsText()) }.read(Machine.serializer())

    suspend fun test(host: String = HOST, serial: String = TEST_SERIAL, code: String = TEST_CODE, accept: String? = null) =
      post("/machines/test", TestMachine.serializer(), TestMachine(host, serial, code, accept)).read(MachineTest.serializer())

    suspend fun list() = get("/machines").read(MachineList.serializer())
    suspend fun status(id: String) = get("/machines/$id/status").read(MachineStatus.serializer())

    /** The status once it is as [expected], which takes the watch a moment. */
    suspend fun statusOnce(id: String, expected: (MachineStatus) -> Boolean): MachineStatus = eventually { status(id).takeIf(expected) }

    fun sql(statement: String) = DriverManager.getConnection("jdbc:sqlite:${File(graph.config.dataDir, "db/printdesk.db").path}").use { connection ->
      connection.createStatement().use { it.executeUpdate(statement) }
    }

    private suspend fun HttpResponse.kept() = also { answers += it.bodyAsText() }
  }

  private fun scene(
    network: FakeNetwork,
    secrets: Secrets = Secrets.fromText(Secrets.newKey()),
    clock: () -> Long = { TEST_NOW },
    block: suspend Scene.() -> Unit,
  ) = withServer(secrets = secrets, printers = network, clock = clock, watch = QUICK) {
    val scene = Scene(this)
    scene.block()
    assertTrue(scene.answers.none { TEST_CODE in it }, "an answer held the access code")
  }

  private suspend fun <T> HttpResponse.read(serializer: KSerializer<T>): T = Json.decodeFromString(serializer, bodyAsText())
  private suspend fun HttpResponse.error() = read(ApiError.serializer()).error

  /** Every column of every machine, as SQLite has it. */
  private fun rawRows(dataDir: File): List<Map<String, String>> =
    DriverManager.getConnection("jdbc:sqlite:${File(dataDir, "db/printdesk.db").path}").use { connection ->
      connection.createStatement().executeQuery("SELECT * FROM machine ORDER BY name").use { rows ->
        buildList {
          while (rows.next()) add((1..rows.metaData.columnCount).associate { rows.metaData.getColumnName(it) to rows.getString(it) })
        }
      }
    }

  @Test
  fun `testing says how far it got and stores nothing`() {
    val printer = printer()
    scene(FakeNetwork(HOST to printer)) {
      val good = test()
      assertNull(good.problem)
      assertTrue(good.reachable && good.secure && good.signedIn && good.fullReport)
      assertEquals(true, good.certificateMatches)
      assertEquals(listOf("CN=Test Root", true, 1), listOf(good.issuer, good.issuerVerified, good.certificateCount))
      assertTrue(Regex("[0-9a-f]{64}").matches(good.fingerprint.orEmpty()))
      assertEquals(PrinterActivity.PRINTING, good.state?.activity)
      assertEquals("PLA", good.state?.amsUnits?.first()?.trays?.first()?.materialType)

      val wrongCode = test(code = "87654321")
      assertEquals(Kind.NOT_AUTHORIZED, wrongCode.problem?.kind)
      assertTrue(wrongCode.reachable && wrongCode.secure && !wrongCode.signedIn && !wrongCode.fullReport)

      val wrongSerial = test(serial = OTHER_SERIAL)
      assertEquals(Kind.WRONG_PRINTER, wrongSerial.problem?.kind)
      assertEquals(false, wrongSerial.certificateMatches)
      assertFalse(wrongSerial.secure)

      val nothingThere = test(host = OTHER_HOST)
      assertEquals(Kind.PORT_CLOSED, nothingThere.problem?.kind)
      assertFalse(nothingThere.reachable)
      assertNull(nothingThere.certificateMatches)
      assertNull(nothingThere.issuerVerified)

      assertEquals(emptyList(), list().machines)
      assertEquals(listOf(TEST_CODE, "87654321"), printer.passwords)
    }
  }

  @Test
  fun `a machine is added, listed, renamed and deleted`() {
    val printer = printer()
    val network = FakeNetwork(HOST to printer)
    scene(network) {
      val machine = added(name = " Left ")
      assertEquals(Machine(machine.id, "Left", printerId, HOST, TEST_SERIAL, machine.fingerprint, hasCode = true, issuerVerified = true), machine)
      assertEquals(MachineList(listOf(machine), null), list())

      val renamed = save(machine.id, name = "Right", code = null).read(Machine.serializer())
      assertEquals(machine.copy(name = "Right"), renamed)
      assertEquals(1, network.readings.get(), "a new name is no reason to connect")

      assertEquals(HttpStatusCode.NoContent, delete("/machines/${machine.id}").status)
      assertEquals(emptyList(), list().machines)
      assertEquals(HttpStatusCode.NotFound, delete("/machines/${machine.id}").status)
      assertEquals(HttpStatusCode.NotFound, get("/machines/${machine.id}/status").status)
      assertEquals(HttpStatusCode.NotFound, save(machine.id).status)
    }
  }

  @Test
  fun `nothing is saved when the status cannot be read, and the answer says why`() = scene(FakeNetwork(HOST to printer())) {
    val refused = save(code = "87654321")
    assertEquals(HttpStatusCode.BadGateway, refused.status)
    val answer = refused.read(MachineNotRead.serializer())
    assertEquals("The printer refused the access code.", answer.error)
    assertEquals(Kind.NOT_AUTHORIZED, answer.test.problem?.kind)
    assertTrue(answer.test.secure)

    assertEquals(HttpStatusCode.BadGateway, save(host = OTHER_HOST).status)
    assertEquals(HttpStatusCode.BadGateway, save(serial = OTHER_SERIAL).status)
    assertEquals(emptyList(), rawRows(graph.config.dataDir))
  }

  @Test
  fun `what makes no sense is refused before connecting`() {
    val network = FakeNetwork(HOST to printer())
    scene(network) {
      added()
      val before = network.readings.get()

      suspend fun refusal(response: HttpResponse): String {
        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        return response.error()
      }
      assertEquals("a machine needs a name", refusal(save(name = " ")))
      assertEquals("a machine needs its access code", refusal(save(name = "Two", serial = OTHER_SERIAL, code = null)))
      assertEquals("there is already a machine named 'left'", refusal(save(name = "left", serial = OTHER_SERIAL)))
      assertEquals("the machine with that serial is already here, as 'Left'", refusal(save(name = "Two", serial = TEST_SERIAL.lowercase())))
      assertContains(refusal(save(name = "Two", serial = OTHER_SERIAL, printerId = "nope")), "a printer that does not exist")
      assertContains(refusal(save(name = "Two", serial = "a/#")), "only letters and digits")
      for (host in listOf("", "192.0.2.10:8883", "http://192.0.2.10", "two words")) {
        assertContains(refusal(save(name = "Two", serial = OTHER_SERIAL, host = host)), "an address or a name")
      }
      assertEquals(before, network.readings.get())
    }
  }

  @Test
  fun `a new address or code is tried before it is kept`() {
    val printer = printer()
    val network = FakeNetwork(HOST to printer)
    scene(network) {
      val machine = added()

      assertEquals(HttpStatusCode.BadGateway, save(machine.id, host = OTHER_HOST, code = null).status)
      assertEquals(HttpStatusCode.BadGateway, save(machine.id, code = "87654321").status)
      assertEquals(listOf(machine), list().machines)

      network.move(printer, OTHER_HOST)
      val moved = save(machine.id, host = OTHER_HOST, code = null).read(Machine.serializer())
      assertEquals(machine.copy(host = OTHER_HOST), moved)
      assertNull(status(machine.id).problem)
    }
  }

  @Test
  fun `the stored code is not given to another certificate at a new address, but a typed one is`() {
    val impostor = printer(certificate = "another")
    scene(FakeNetwork(HOST to printer(), OTHER_HOST to impostor)) {
      val machine = added()

      val refused = save(machine.id, host = OTHER_HOST, code = null)
      assertEquals(Kind.CERTIFICATE_CHANGED, refused.read(MachineNotRead.serializer()).test.problem?.kind)
      assertEquals(emptyList(), impostor.passwords)

      val trusted = save(machine.id, host = OTHER_HOST).read(Machine.serializer())
      assertNotEquals(machine.fingerprint, trusted.fingerprint)
      assertNull(status(machine.id).problem)
    }
  }

  @Test
  fun `a certificate from an unknown issuer is refused before the code is sent, unless that one is accepted`() {
    val printer = printer(issued = Issued.BY_ITSELF)
    val network = FakeNetwork(HOST to printer)
    scene(network) {
      val tested = test()
      assertEquals(Kind.UNKNOWN_ISSUER, tested.problem?.kind)
      assertTrue(tested.reachable && !tested.secure && !tested.signedIn)
      assertEquals(listOf(true, "CN=$TEST_SERIAL", false, 1), listOf(tested.certificateMatches, tested.issuer, tested.issuerVerified, tested.certificateCount))
      val shown = assertNotNull(tested.fingerprint)

      val refused = save()
      assertEquals(HttpStatusCode.BadGateway, refused.status)
      assertEquals(tested, refused.read(MachineNotRead.serializer()).test)
      assertEquals(HttpStatusCode.BadGateway, save(accept = "0".repeat(64)).status)
      assertEquals(HttpStatusCode.UnprocessableEntity, save(accept = "yes").status)
      assertEquals(HttpStatusCode.UnprocessableEntity, save(code = null, accept = shown).status)
      assertEquals(emptyList(), printer.passwords)
      assertEquals(emptyList(), list().machines)

      val accepted = test(accept = shown)
      assertNull(accepted.problem)
      assertEquals(false, accepted.issuerVerified)
      val machine = save(accept = shown).read(Machine.serializer())
      assertEquals(shown to false, machine.fingerprint to machine.issuerVerified)
      assertEquals(listOf(machine), list().machines)
      assertNull(status(machine.id).problem)
      // Neither a new name nor a new address looks at the issuer again.
      network.move(printer, OTHER_HOST)
      assertEquals(false, save(machine.id, name = "Right", host = OTHER_HOST, code = null).read(Machine.serializer()).issuerVerified)

      // A code typed again is a first contact again.
      val again = save(machine.id, host = OTHER_HOST).read(MachineNotRead.serializer()).test
      assertEquals(Kind.UNKNOWN_ISSUER to false, again.problem?.kind to again.signedIn)
      // The watch goes on with the certificate that was accepted before.
      assertNull(status(machine.id).problem)
      network.move(printer(), OTHER_HOST)
      printer.hangUp()
      assertEquals(Kind.CERTIFICATE_CHANGED, statusOnce(machine.id) { it.problem != null }.problem?.kind)
      assertEquals(true, save(machine.id, host = OTHER_HOST).read(Machine.serializer()).issuerVerified)
    }
  }

  @Test
  fun `another serial needs its own code`() {
    val other = printer(serial = OTHER_SERIAL)
    scene(FakeNetwork(HOST to printer(), OTHER_HOST to other)) {
      val machine = added()

      val refused = save(machine.id, host = OTHER_HOST, serial = OTHER_SERIAL, code = null)
      assertEquals(HttpStatusCode.UnprocessableEntity, refused.status)
      assertEquals(emptyList(), other.passwords)

      val replaced = save(machine.id, host = OTHER_HOST, serial = OTHER_SERIAL).read(Machine.serializer())
      assertEquals(OTHER_SERIAL, replaced.serial)
      assertNotEquals(machine.fingerprint, replaced.fingerprint)
    }
  }

  @Test
  fun `status comes from the one connection that is kept, however often it is asked for`() {
    val printer = printer()
    val network = FakeNetwork(HOST to printer)
    scene(network) {
      val machine = added()
      val first = status(machine.id)
      assertNull(first.problem)
      assertEquals(listOf(machine.id, "Left", TEST_NOW, 42), listOf(first.machineId, first.machineName, first.readAtEpochMillis, first.state?.progressPercent))

      printer.say("""{"print":{"mc_percent":43}}""")
      assertEquals(PrinterActivity.PRINTING, statusOnce(machine.id) { it.state?.progressPercent == 43 }.state?.activity)
      assertNull(status(machine.id).printCode, "what it prints is not from here")
      printer.say("""{"print":{"subtask_name":"Pocket Case PD-7K3F2A-3"}}""")
      val named = statusOnce(machine.id) { it.printCode != null }
      assertEquals("PD-7K3F2A-3" to null, named.printCode to named.lastHeardAtEpochMillis)
      repeat(5) { status(machine.id) }
      save(machine.id, name = "Right", code = null)
      assertEquals("Right", status(machine.id).machineName)

      assertEquals(1 to 1, network.readings.get() to network.follows.get(), "one to add it, and one that stays")
      assertEquals(1, printer.listenerCount)
      assertEquals(2, printer.requests.size, "the full state is asked for once for each connection")
    }
  }

  @Test
  fun `a broken connection is made again, and a short break is not a problem`() {
    val printer = printer()
    val network = FakeNetwork(HOST to printer)
    scene(network) {
      val machine = added()
      status(machine.id)

      printer.hangUp()
      assertNull(status(machine.id).problem)
      eventually { true.takeIf { network.follows.get() == 2 && printer.listenerCount == 1 } }
      // Said until it is heard: the full state, which has just been asked for, can still come after it.
      val heard = eventually {
        printer.say("""{"print":{"mc_percent":50}}""")
        status(machine.id).takeIf { it.state?.progressPercent == 50 }
      }
      assertNull(heard.problem)

      // Gone for longer, and then back.
      val closed = printer(serial = OTHER_SERIAL)
      network.move(closed, HOST)
      printer.hangUp()
      assertEquals(Kind.WRONG_PRINTER, statusOnce(machine.id) { it.problem != null }.problem?.kind)
      assertEquals(emptyList(), closed.passwords)
      network.move(printer, HOST)
      assertEquals(42, statusOnce(machine.id) { it.problem == null }.state?.progressPercent)
    }
  }

  @Test
  fun `a machine is let go of when it is deleted, and connected to again when it is changed`() {
    val printer = printer()
    val network = FakeNetwork(HOST to printer)
    scene(network) {
      val machine = added()
      status(machine.id)
      save(machine.id, name = "Right", code = null)
      assertEquals(1, network.follows.get())

      network.move(printer, OTHER_HOST)
      save(machine.id, host = OTHER_HOST, code = null)
      assertNull(status(machine.id).problem)
      assertEquals(2, network.follows.get())
      assertEquals(1, printer.listenerCount)

      delete("/machines/${machine.id}")
      eventually { true.takeIf { printer.listenerCount == 0 } }
      assertEquals(emptyList(), graph.live.machineStatuses())
      assertEquals(2, network.follows.get())
    }
  }

  @Test
  fun `a machine that cannot be read says so in its status`() {
    val talking = printer()
    val network = FakeNetwork(HOST to talking)
    scene(network) {
      val machine = added()
      status(machine.id)
      network.move(printer(reports = emptyList()), HOST)
      talking.hangUp()

      val status = statusOnce(machine.id) { it.problem != null }
      assertNull(status.state)
      assertEquals(Kind.NO_REPORT, status.problem?.kind)
      assertEquals(TEST_NOW, status.lastHeardAtEpochMillis, "it was heard before it went quiet")
      assertEquals(HttpStatusCode.OK, get("/machines/${machine.id}/status").status)
    }
  }

  @Test
  fun `one printer never has two connections at once`() {
    val network = FakeNetwork(HOST to printer())
    scene(network) {
      val machine = added()

      coroutineScope {
        val statuses = List(5) { async { status(machine.id) } }
        val tests = List(3) { async { test() } }
        assertTrue(statuses.awaitAll().all { it.problem == null })
        assertTrue(tests.awaitAll().all { it.problem == null })
      }
      save(machine.id)
      assertNull(status(machine.id).problem)

      assertEquals(1, network.mostAtOnce.get())
      assertEquals(1 + 3 + 1, network.readings.get())
    }
  }

  @Test
  fun `a changed certificate is refused before the code is sent`() {
    val real = printer()
    val impostor = printer(certificate = "another")
    val network = FakeNetwork(HOST to real)
    scene(network) {
      val machine = added()
      status(machine.id)
      network.move(impostor, HOST)
      real.hangUp()

      val problem = assertNotNull(statusOnce(machine.id) { it.problem != null }.problem)
      assertEquals(Kind.CERTIFICATE_CHANGED, problem.kind)
      assertContains(problem.message, "This is not the printer that was added (its certificate changed)")
      assertEquals(emptyList(), impostor.passwords)
      assertEquals(emptyList(), impostor.signIns)
    }
  }

  @Test
  fun `all machines of a printer are read in one call`() {
    scene(FakeNetwork(HOST to printer())) {
      assertEquals("[]", get("/printers/$printerId/status").bodyAsText())
      val left = added()
      assertEquals(listOf(left.id), get("/printers/$printerId/status").read(ListSerializer(MachineStatus.serializer())).map { it.machineId })
      assertEquals(HttpStatusCode.NotFound, get("/printers/nope/status").status)
    }
    val second = printer(serial = OTHER_SERIAL)
    val network = FakeNetwork(HOST to printer(), OTHER_HOST to second)
    scene(network) {
      added("Left")
      status(added("Right", OTHER_HOST, OTHER_SERIAL).id)
      network.move(printer(serial = OTHER_SERIAL, certificate = "another"), OTHER_HOST)
      second.hangUp()

      val (left, right) = eventually {
        get("/printers/$printerId/status").read(ListSerializer(MachineStatus.serializer())).takeIf { it[1].problem != null }
      }
      assertEquals("Left" to "Right", left.machineName to right.machineName)
      assertNotNull(left.state)
      assertEquals(Kind.CERTIFICATE_CHANGED, right.problem?.kind)
    }
  }

  @Test
  fun `a printer with machines is not deleted`() = scene(FakeNetwork(HOST to printer())) {
    val machine = added()

    val refused = delete("/printers/$printerId")
    assertEquals(HttpStatusCode.Conflict, refused.status)
    assertEquals("machine 'Left' is of printer 'P1S'; delete it or give it another printer first", refused.error())
    assertEquals(1, graph.settings.printers().size)

    delete("/machines/${machine.id}")
    assertEquals(HttpStatusCode.NoContent, delete("/printers/$printerId").status)
  }

  @Test
  fun `the code is encrypted in the database, for its own row only`() {
    scene(FakeNetwork(HOST to printer(), OTHER_HOST to printer(serial = OTHER_SERIAL))) {
      val left = added("Left")
      val right = added("Right", OTHER_HOST, OTHER_SERIAL)
      val (leftRow, rightRow) = rawRows(graph.config.dataDir)
      assertTrue(leftRow.values.none { TEST_CODE in it })
      assertNotEquals(leftRow["sealed_code"], rightRow["sealed_code"])
      val snapshot = graph.snapshots.take()
      assertFalse(TEST_CODE in snapshot.readBytes().toString(Charsets.ISO_8859_1))

      sql("UPDATE machine SET sealed_code = '${leftRow["sealed_code"]}' WHERE id = '${right.id}'")

      graph.machines.startWatching() // looks at the rows again
      assertEquals(listOf(left.id to true, right.id to false), list().machines.map { it.id to it.hasCode })
      assertEquals(Kind.CODE_NEEDED, status(right.id).problem?.kind)
      assertNull(status(left.id).problem)
    }
  }

  @Test
  fun `without a key everything but saving and reading works`() {
    val network = FakeNetwork(HOST to printer())
    for (key in listOf(null, "not a key")) {
      scene(network, secrets = Secrets.fromText(key)) {
        assertContains(assertNotNull(list().statusUnavailable), "PRINTDESK_SECRET_KEY")
        val refused = save()
        assertEquals(HttpStatusCode.ServiceUnavailable, refused.status)
        assertContains(refused.error(), "PRINTDESK_SECRET_KEY")
        assertNull(test().problem)
        assertEquals(HttpStatusCode.OK, get("/printers").status)
        assertEquals("[]", get("/printers/$printerId/status").bodyAsText())
      }
    }
  }

  @Test
  fun `after a restart with another key or none, machines are kept and say what they need`() = runBlocking {
    val dir = Files.createTempDirectory("printdesk-test").toFile()
    try {
      val network = FakeNetwork(HOST to printer(), OTHER_HOST to printer(certificate = "another"))
      fun <T> started(secrets: Secrets, block: suspend (ServerGraph) -> T): T {
        val graph = ServerGraph(Config(dir, 0, secrets = secrets), { TEST_NOW }, printerStatus = network)
        return try {
          graph.machines.startWatching()
          runBlocking { block(graph) }
        } finally {
          graph.close()
        }
      }
      val key = Secrets.newKey()
      val machine = started(Secrets.fromText(key)) {
        val printer = it.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
        it.machines.save(null, SaveMachine("Left", printer.id, HOST, TEST_SERIAL, TEST_CODE))!!
      }
      started(Secrets.fromText(key)) { assertNull(it.machines.status(machine.id)?.problem) }

      started(Secrets.fromText(null)) {
        assertEquals(listOf(machine), it.machines.list().machines)
        assertTrue(runCatching { it.machines.status(machine.id) }.exceptionOrNull() is SecretKeyException)
        assertTrue(runCatching { it.machines.statusOfPrinter(machine.printerId) }.exceptionOrNull() is SecretKeyException)
      }

      val readings = network.readings.get()
      started(Secrets.fromText(Secrets.newKey())) {
        assertEquals(listOf(machine.copy(hasCode = false)), it.machines.list().machines)
        val problem = assertNotNull(it.machines.status(machine.id)?.problem)
        assertEquals(Kind.CODE_NEEDED, problem.kind)
        assertContains(problem.message, "The access code must be entered again")
        val moved = SaveMachine("Left", machine.printerId, OTHER_HOST, TEST_SERIAL)
        assertTrue(runCatching { it.machines.save(machine.id, moved) }.exceptionOrNull() is CodeNeededException)
        assertEquals(readings, network.readings.get(), "there was no code to connect with")

        assertEquals(true, it.machines.save(machine.id, SaveMachine("Left", machine.printerId, HOST, TEST_SERIAL, TEST_CODE))?.hasCode)
        assertNull(it.machines.status(machine.id)?.problem)
      }
    } finally {
      dir.deleteRecursively()
    }
    Unit
  }

  @Test
  fun `the code is in no log line, even at the most talkative level`() {
    val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
    val lines = ListAppender<ILoggingEvent>().apply { start() }
    val level = root.level
    val console = root.getAppender("STDOUT")
    root.detachAppender(console)
    root.addAppender(lines)
    root.level = Level.TRACE
    try {
      scene(FakeNetwork(HOST to printer())) {
        val machine = added()
        status(machine.id)
        test()
        save(machine.id, host = OTHER_HOST)
        // A body that cannot be read, with a code in it.
        val broken = post("/machines", JsonElement.serializer(), Json.parseToJsonElement("""{"name":1,"code":"$TEST_CODE"}"""))
        assertEquals(HttpStatusCode.BadRequest, broken.status)
      }
    } finally {
      root.level = level
      root.detachAppender(lines)
      root.addAppender(console)
    }
    assertTrue(lines.list.isNotEmpty())
    val told = lines.list.toList().filter { event ->
      TEST_CODE in event.formattedMessage || generateSequence(event.throwableProxy) { it.cause }.any { TEST_CODE in it.message.orEmpty() }
    }
    assertEquals(emptyList(), told.map { it.loggerName + ": " + it.formattedMessage })
  }

  @Test
  fun `what carries a code does not show it as text`() {
    assertFalse(TEST_CODE in SaveMachine("Left", "p", HOST, TEST_SERIAL, TEST_CODE).toString())
    assertFalse(TEST_CODE in TestMachine(HOST, TEST_SERIAL, TEST_CODE).toString())
  }
}
