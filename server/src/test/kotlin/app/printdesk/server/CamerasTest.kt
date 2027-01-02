package app.printdesk.server

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterIsInstance
import io.ktor.server.engine.embeddedServer
import io.ktor.server.cio.CIO
import app.printdesk.live.liveHttpClient
import app.printdesk.live.CameraEvent
import app.printdesk.live.CameraClient
import app.printdesk.live.CameraMessage
import app.printdesk.model.SavePrinter
import app.printdesk.status.Camera
import app.printdesk.status.CameraKind
import app.printdesk.status.CameraState
import app.printdesk.status.Machine
import app.printdesk.status.SaveMachine
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.websocket.Frame
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json

private const val HOST = "192.0.2.10"
private val HURRIED = CameraTiming(
  linger = 150.milliseconds, held = 50.milliseconds, retrySoon = 10.milliseconds, retryFirst = 50.milliseconds, retryAtMost = 200.milliseconds,
  retryBusy = 100.milliseconds, answerWithin = 5.seconds,
)

class CamerasTest {
  private val key = Secrets.fromText(Secrets.newKey())

  private fun withCamera(
    camera: FakeFrameCamera = FakeFrameCamera(),
    timing: CameraTiming = HURRIED,
    limits: CameraLimits = CameraLimits(),
    clock: () -> Long = { TEST_NOW },
    patience: CameraPatience = CameraPatience(),
    block: suspend TestServer.(FakeFrameCamera) -> Unit,
  ) = camera.use { withServer(secrets = key, clock = clock, cameras = it.source(patience), cameraTiming = timing, cameraLimits = limits) { block(it) } }

  /** Put in place directly, as saving one through the API reads its status first. */
  private fun TestServer.machine(name: String = "Left", model: String = "Bambu Lab P1S", serial: String = TEST_SERIAL, code: String = TEST_CODE, on: Boolean = true): Machine {
    val printer = graph.settings.savePrinter(null, SavePrinter(name, model))!!
    val id = name.lowercase()
    graph.db.machineQueries.insertMachine(id, name, printer.id, HOST, serial, TestCertificates.fingerprint(serial), key.seal(code, id), TEST_NOW, 1)
    graph.cameras.machinesChanged()
    if (on) graph.cameras.switch(id, true)
    return graph.machines.list().machines.single { it.id == id }
  }

  private fun TestServer.saveAgain(machine: Machine, serial: String = TEST_SERIAL) {
    graph.db.machineQueries.updateMachine(machine.name, machine.printerId, HOST, serial, TestCertificates.fingerprint(serial), key.seal(TEST_CODE, machine.id), 1, machine.id)
    graph.cameras.machinesChanged()
  }

  /** Waits until nothing is connected to it. */
  private suspend fun FakeFrameCamera.isLeft() {
    eventually { true.takeIf { open.get() == 0 } }
  }

  private suspend fun FakeVideoCamera.isLeft() {
    eventually { true.takeIf { open.get() == 0 } }
  }

  private fun path(id: String, rest: String = "") = "/api/v1/machines/$id/camera$rest"
  /** Whether there is a connection at all. The test's own client does not say how it was refused. */
  private suspend fun HttpClient.isLetIn(id: String): Boolean = try {
    webSocket(path(id, "/live")) {}
    true
  } catch (_: IllegalStateException) {
    false
  }

  private suspend fun HttpResponse.camera() = Json.decodeFromString<Camera>(bodyAsText())
  private suspend fun HttpClient.switch(id: String, on: Boolean) = put(path(id)) { contentType(ContentType.Application.Json); setBody("""{"enabled":$on}""") }.camera()

  private suspend fun DefaultClientWebSocketSession.said(): CameraState = withTimeout(10.seconds) {
    assertIs<CameraMessage.State>(CameraMessage.decode(assertIs<Frame.Text>(incoming.receive()).readText())).camera.state
  }

  /** Passes over anything but that state. */
  private suspend fun DefaultClientWebSocketSession.until(state: CameraState): Camera = withTimeout(10.seconds) {
    for (frame in incoming) {
      val camera = (frame as? Frame.Text)?.let { CameraMessage.decode(it.readText()) as? CameraMessage.State }?.camera ?: continue
      if (camera.state == state) return@withTimeout camera
    }
    error("it ended before $state")
  }

  private suspend fun DefaultClientWebSocketSession.picture(): ByteArray = withTimeout(10.seconds) {
    while (true) (incoming.receive() as? Frame.Binary)?.let { return@withTimeout it.readBytes() }
    @Suppress("UNREACHABLE_CODE") error("never")
  }

  @Test
  fun `a camera is off until it is switched on, and nothing connects to it`() = withCamera { camera ->
    val machine = machine(on = false)
    val off = client.get(path(machine.id)).camera()
    assertEquals(CameraState.OFF to false, off.state to off.enabled)
    assertEquals(CameraKind.FRAMES, off.kind)
    assertTrue("6000" in off.needs)
    val still = client.get(path(machine.id, "/still"))
    assertEquals(HttpStatusCode.Conflict, still.status)
    assertTrue("switched off" in still.bodyAsText())
    assertEquals(CameraState.OFF, client.post(path(machine.id, "/test")).camera().state)
    listening.webSocket(path(machine.id, "/live")) { assertEquals(CameraState.OFF, said()) }
    assertEquals(0, camera.connections.get())
    assertEquals(CameraState.READY, client.switch(machine.id, true).state)
    assertTrue(graph.machines.list().machines.single().camera)
    assertEquals(0, camera.connections.get(), "switching it on is not a reason to connect yet")
  }

  @Test
  fun `a machine that does not exist has no camera`() = withCamera {
    for (rest in listOf("", "/still")) assertEquals(HttpStatusCode.NotFound, client.get(path("nope", rest)).status, rest)
    assertTrue(!listening.isLetIn("nope"))
    assertEquals(HttpStatusCode.NotFound, client.post(path("nope", "/test")).status)
  }

  @Test
  fun `only who may read the rest may see the camera, and only from this server's pages`() = FakeFrameCamera().use { camera ->
    withServer(AuthTest.oidcConfig, AuthTest.provider(), secrets = key, cameras = camera.source(), cameraTiming = HURRIED) {
      val machine = machine()
      suspend fun canWatch(origin: String?): Boolean {
        var did = false
        try {
          anonymous.webSocket(path(machine.id, "/live"), request = { origin?.let { header(HttpHeaders.Origin, it) } }) { did = said() == CameraState.CONNECTING }
        } catch (_: Exception) {
          return false
        }
        return did
      }
      for (rest in listOf("", "/still")) assertEquals(HttpStatusCode.Unauthorized, anonymous.get(path(machine.id, rest)).status, rest)
      assertTrue(!anonymous.isLetIn(machine.id))
      assertTrue(!canWatch(null))
      with(AuthTest) { signIn() }
      assertTrue(!canWatch("https://elsewhere.example.com"))
      assertTrue(canWatch("http://localhost"))
    }
  }

  @Test
  fun `however many watch, the printer has one connection, which ends after them`() = withCamera { camera ->
    val machine = machine()
    coroutineScope {
      List(3) {
        async {
          listening.webSocket(path(machine.id, "/live")) {
            assertEquals(CameraKind.FRAMES, until(CameraState.LIVE).kind)
            repeat(3) { assertContentEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), picture().copyOf(2)) }
          }
        }
      }.awaitAll()
    }
    assertEquals(1, camera.connections.get())
    camera.isLeft()
    eventually { true.takeIf { graph.cameras.camera(machine.id)?.state == CameraState.READY } }
    assertEquals(0, graph.cameras.connectedCount)
  }

  @Test
  fun `someone who comes right back finds the same connection`() = withCamera(timing = CameraTiming(linger = 5.seconds)) { camera ->
    val machine = machine()
    repeat(3) { listening.webSocket(path(machine.id, "/live")) { picture() } }
    assertEquals(1, camera.connections.get())
  }

  @Test
  fun `a wrong code is sent once, and again only when a person asks`() = withCamera { camera ->
    val machine = machine(code = "87654321")
    listening.webSocket(path(machine.id, "/live")) {
      val refused = until(CameraState.REFUSED)
      assertTrue("access code" in refused.message)
      assertEquals(TEST_NOW, refused.lastTriedAtEpochMillis)
      delay(500.milliseconds)
      assertEquals(1, camera.connections.get())
    }
    listening.webSocket(path(machine.id, "/live")) { until(CameraState.REFUSED) }
    assertEquals(HttpStatusCode.Conflict, client.get(path(machine.id, "/still")).status)
    assertEquals(1, camera.connections.get(), "neither watching again nor a still is a reason to send it again")
    assertEquals(CameraState.REFUSED, client.post(path(machine.id, "/test")).camera().state)
    assertEquals(2, camera.connections.get())

    saveAgain(machine)
    assertEquals(CameraState.LIVE, client.post(path(machine.id, "/test")).camera().state)
  }

  @Test
  fun `a machine that is saved again is watched with what was saved`() = withCamera { camera ->
    val machine = machine(code = "87654321")
    listening.webSocket(path(machine.id, "/live")) {
      until(CameraState.REFUSED)
      saveAgain(machine)
      assertNull(withTimeout(5.seconds) { incoming.receiveCatching().getOrNull() }, "the client is to connect again")
    }
    listening.webSocket(path(machine.id, "/live")) { picture() }
    assertEquals(2, camera.signIns.size)
  }

  @Test
  fun `a code the status takes is not what is wrong when the camera turns away`() {
    FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
      FakeFrameCamera().use { camera ->
        camera.isTaken = true
        withServer(secrets = key, printers = FakeNetwork(HOST to printer), watch = QUICK, cameras = camera.source(), cameraTiming = HURRIED) {
          // Through the real thing, which also keeps the certificate it saw.
          val printerId = graph.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!.id
          val machine = graph.machines.save(null, SaveMachine("Left", printerId, HOST, TEST_SERIAL, TEST_CODE))!!
          graph.cameras.switch(machine.id, true)
          eventually { graph.machines.status(machine.id)?.state }
          listening.webSocket(path(machine.id, "/live")) {
            assertTrue("Another program" in until(CameraState.BUSY).message)
            camera.isTaken = false
            until(CameraState.LIVE)
          }
        }
      }
    }
  }

  /** The states a viewer is told of until [last]. */
  private suspend fun DefaultClientWebSocketSession.statesUntil(last: CameraState): List<CameraState> = withTimeout(15.seconds) {
    buildList {
      while (lastOrNull() != last) ((incoming.receive() as? Frame.Text)?.let { CameraMessage.decode(it.readText()) } as? CameraMessage.State)?.let { add(it.camera.state) }
    }
  }

  @Test
  fun `a camera that turns away while the status connects again is not taken for a refused code`() = LogOf(MachineWatch::class.java).use { log ->
    FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
      FakeFrameCamera().use { camera ->
        camera.isTaken = true
        val slowly = WatchTiming(fullWithin = 700.milliseconds, retryFirst = 3.seconds)
        withServer(secrets = key, printers = FakeNetwork(HOST to printer), watch = slowly, cameras = camera.source(), cameraTiming = HURRIED) {
          val machine = machine()
          graph.machines.startWatching()
          eventually { true.takeIf { printer.listenerCount == 1 && log.lines.any { "being read" in it } } }
          printer.hangUp()
          eventually { true.takeIf { log.lines.any { "broke" in it } } }
          listening.webSocket(path(machine.id, "/live")) { assertTrue(CameraState.REFUSED !in statesUntil(CameraState.BUSY)) }
        }
      }
    }
  }

  @Test
  fun `a code that only seemed to be refused is tried again once the status shows that it is fine`() {
    FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
      FakeFrameCamera().use { camera ->
        camera.isTaken = true
        val network = FakeNetwork()
        withServer(secrets = key, printers = network, watch = QUICK, cameras = camera.source(), cameraTiming = HURRIED) {
          val machine = machine()
          graph.machines.startWatching()
          eventually { graph.machines.status(machine.id)?.problem }
          listening.webSocket(path(machine.id, "/live")) {
            until(CameraState.REFUSED)
            delay(300.milliseconds)
            assertEquals(1, camera.signIns.size, "it is not sent again on a guess")
            camera.isTaken = false
            network.move(printer, HOST)
            until(CameraState.LIVE)
          }
        }
      }
    }
  }

  @Test
  fun `a code the status was refused with is not tried on the camera`() {
    FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
      FakeFrameCamera().use { camera ->
        withServer(secrets = key, printers = FakeNetwork(HOST to printer), watch = QUICK, cameras = camera.source(), cameraTiming = HURRIED) {
          val machine = machine(code = "87654321")
          graph.machines.startWatching()
          eventually { graph.machines.status(machine.id)?.problem }
          listening.webSocket(path(machine.id, "/live")) { until(CameraState.REFUSED) }
          assertEquals(0, camera.connections.get())
        }
      }
    }
  }

  @Test
  fun `a camera that breaks off is connected again, one connection at a time`() = withCamera { camera ->
    camera.endsAfter = 5
    val machine = machine()
    listening.webSocket(path(machine.id, "/live")) { repeat(20) { picture() } }
    assertTrue(camera.connections.get() >= 4)
    assertEquals(1, camera.mostOpen.get())
  }

  @Test
  fun `a camera that goes quiet is said to have`() = withCamera(patience = CameraPatience(picture = 400.milliseconds)) { camera ->
    camera.behaviour = FakeFrameCamera.Behaviour.SAYS_NOTHING
    val machine = machine()
    listening.webSocket(path(machine.id, "/live")) {
      assertTrue("stopped" in until(CameraState.INTERRUPTED).message)
      camera.behaviour = FakeFrameCamera.Behaviour.SHOWS
      until(CameraState.LIVE)
    }
  }

  @Test
  fun `a still is kept for a while, and a failed one not tried again at once`() {
    val now = AtomicLong(TEST_NOW)
    withCamera(clock = now::get) { camera ->
      val machine = machine()
      suspend fun still() = client.get(path(machine.id, "/still"))
      val first = still()
      assertEquals(HttpStatusCode.OK, first.status)
      assertEquals(ContentType.Image.JPEG, first.contentType())
      assertEquals("no-store", first.headers[HttpHeaders.CacheControl])
      assertEquals("$TEST_NOW", first.headers[TAKEN_AT])
      camera.isLeft()
      now.addAndGet(60_000)
      still()
      assertEquals(1, camera.connections.get(), "a minute later it is still good")
      now.addAndGet(120_000)
      assertEquals("${now.get()}", still().headers[TAKEN_AT])
      assertEquals(2, camera.connections.get())

      camera.isLeft()
      val newest = now.get()
      now.addAndGet(600_000)
      camera.behaviour = FakeFrameCamera.Behaviour.NO_TLS
      repeat(3) { assertEquals("$newest", still().headers[TAKEN_AT], "an old one says how old it is") }
      assertEquals(3, camera.connections.get())
    }
  }

  @Test
  fun `switching a camera off ends what is watched and forgets the picture`() = withCamera { camera ->
    val machine = machine()
    listening.webSocket(path(machine.id, "/live")) {
      picture()
      client.switch(machine.id, false)
      until(CameraState.OFF)
      assertNull(withTimeout(5.seconds) { incoming.receiveCatching().getOrNull() })
    }
    camera.isLeft()
    client.switch(machine.id, true)
    assertNull(client.get(path(machine.id)).camera().pictureAtEpochMillis)
  }

  @Test
  fun `deleting a machine, and revoking a token, end what is watched`() = withCamera { camera ->
    val machine = machine()
    listening.webSocket(path(machine.id, "/live")) {
      picture()
      graph.cameras.tokenRevoked(graph.tokens.list().single().id)
      withTimeout(5.seconds) { incoming.consumeEach {} }
    }
    val viewer = assertNotNull(graph.cameras.join(machine.id, null))
    graph.machines.delete(machine.id)
    withTimeout(5.seconds) { while (viewer.next() != null) continue }
    camera.isLeft()
  }

  @Test
  fun `there is an end to how many watch, and to how many cameras`() = withCamera(limits = CameraLimits(machines = 1, viewers = 2)) {
    val left = machine()
    val right = machine("Right", serial = "01P00A000000001")
    val viewers = List(2) { graph.cameras.join(left.id, null)!! }
    listening.webSocket(path(left.id, "/live")) { assertTrue("2 people" in until(CameraState.TOO_MANY).message) }
    listening.webSocket(path(right.id, "/live")) { assertTrue("1 cameras" in until(CameraState.TOO_MANY).message) }
    viewers.forEach(graph.cameras::leave)
    listening.webSocket(path(left.id, "/live")) { picture() }
  }

  @Test
  fun `a viewer who takes nothing holds up neither the others nor the memory`() = withCamera(FakeFrameCamera(every = 1)) { camera ->
    val machine = machine()
    val asleep = graph.cameras.join(machine.id, null)!!
    listening.webSocket(path(machine.id, "/live")) { repeat(50) { picture() } }
    assertTrue(camera.shown.get() >= 50)
    val waiting = withTimeout(5.seconds) { List(2) { asleep.next() } }
    assertIs<Cameras.Viewer.Next.State>(waiting[0])
    val picture = assertIs<Cameras.Viewer.Next.Part>(waiting[1]).part.bytes
    assertTrue((1..40).none { DrawnScene.jpeg(it).contentEquals(picture) }, "only the newest is kept")
  }

  @Test
  fun `a forgotten window is paused`() = withCamera(timing = CameraTiming(watchFor = 400.milliseconds, linger = 50.milliseconds)) { camera ->
    val machine = machine()
    listening.webSocket(path(machine.id, "/live")) { until(CameraState.PAUSED) }
    camera.isLeft()
  }

  @Test
  fun `another printer at the same entry does not get the camera switched on with it`() = withCamera {
    val machine = machine()
    saveAgain(machine, serial = "01P00A000000001")
    val camera = graph.cameras.camera(machine.id)!!
    assertEquals(CameraState.OFF, camera.state)
    assertTrue(camera.offSinceMachineChanged)
    assertTrue(!graph.cameras.switch(machine.id, false)!!.offSinceMachineChanged)
  }

  @Test
  fun `the apps' client gets pictures over a real connection, and comes back after a break`() = withCamera { camera ->
    val machine = machine()
    val token = graph.tokens.create("app").secret
    val server = embeddedServer(CIO, port = 0, host = "127.0.0.1") { printdesk(graph) }.start(wait = false)
    try {
      liveHttpClient().use { http ->
        val client = CameraClient("http://127.0.0.1:${server.engine.resolvedConnectors().single().port}", token, http, retryFirst = 50.milliseconds)
        val seen = withTimeout(20.seconds) { client.watch(machine.id).filterIsInstance<CameraEvent.Part>().take(5).toList() }
        assertEquals(5, seen.map { it.bytes.toList() }.distinct().size)
        // One with a wrong token is never let in, and one of a camera that is off ends by itself.
        assertEquals(CameraEvent.Cut, withTimeout(20.seconds) { CameraClient("http://127.0.0.1:${server.engine.resolvedConnectors().single().port}", "pd_wrong", http).watch(machine.id).first() })
        graph.cameras.switch(machine.id, false)
        assertEquals(CameraState.OFF, assertIs<CameraEvent.Said>(withTimeout(20.seconds) { client.watch(machine.id).toList() }.single()).camera.state)
      }
    } finally {
      server.stop(0, 0)
    }
  }

  // ---- Video ----

  private fun withVideo(
    camera: FakeVideoCamera = FakeVideoCamera(), framesPort: Int = 1, timing: CameraTiming = HURRIED, printers: PrinterStatusSource = NoPrinters, watch: WatchTiming? = null, block: suspend TestServer.(FakeVideoCamera) -> Unit,
  ) = camera.use { withServer(secrets = key, clock = { TEST_NOW }, printers = printers, watch = watch, cameras = it.source(framesPort = framesPort), cameraTiming = timing) { block(it) } }

  /** What a viewer is sent once the video begins: what it starts with, and the pictures that follow. */
  private suspend fun DefaultClientWebSocketSession.video(pictures: Int): List<ByteArray> = withTimeout(10.seconds) {
    var said: CameraMessage? = null
    while (said !is CameraMessage.Video) said = (incoming.receive() as? Frame.Text)?.let { CameraMessage.decode(it.readText()) }
    assertEquals(CameraMessage.Video("avc1.4D4016", 640, 360), said)
    List(1 + pictures) { assertIs<Frame.Binary>(incoming.receive()).readBytes() }
  }

  private fun ByteArray.isKey() = box("mdat")[4].toInt() and 0x1F == NAL_IDR

  @Test
  fun `a video goes to all who watch over one connection, and who joins later begins with a whole picture`() = withVideo { camera ->
    val machine = machine(model = "Bambu Lab P2S")
    listening.webSocket(path(machine.id, "/live")) {
      val first = video(5)
      assertEquals("ftyp", first[0].copyOfRange(4, 8).decodeToString())
      assertTrue(first[1].isKey())
      assertTrue(first.drop(2).none { it.isKey() })
      val live = client.get(path(machine.id)).camera()
      assertEquals(CameraState.LIVE to CameraKind.VIDEO, live.state to live.kind)
      listening.webSocket(path(machine.id, "/live")) {
        val later = video(3)
        assertContentEquals(first[0], later[0])
        assertTrue(later[1].isKey())
      }
    }
    assertEquals(1, camera.connections.get())
    camera.isLeft()
  }

  @Test
  fun `a video's still is one whole picture`() = withVideo { _ ->
    val machine = machine(model = "Bambu Lab X1 Carbon")
    val still = client.get(path(machine.id, "/still"))
    assertEquals(HttpStatusCode.OK, still.status)
    assertEquals("video/mp4", still.headers[HttpHeaders.ContentType])
    assertEquals("no-store", still.headers[HttpHeaders.CacheControl])
    val sample = still.bodyAsBytes().box("mdat")
    assertTrue(DrawnVideo.pictures.any { it.any { nal -> nal.nalType == NAL_IDR } && Mp4.sample(it).contentEquals(sample) })
  }

  @Test
  fun `a video that breaks off goes on with a new start, and its clock runs on`() = withVideo(FakeVideoCamera(every = 5).also { it.endsAfter = 20 }) { camera ->
    val machine = machine(model = "Bambu Lab P2S")
    listening.webSocket(path(machine.id, "/live")) {
      fun ByteArray.at() = java.nio.ByteBuffer.wrap(box("tfdt"), 4, 8).getLong()
      val before = video(3)[1].at()
      assertTrue(video(3)[1].at() > before)
    }
    assertEquals(1, camera.mostOpen.get())
  }

  @Test
  fun `a model that is not known is tried both ways`() = FakeFrameCamera().use { frames ->
    withVideo(FakeVideoCamera().also { it.behaviour = FakeVideoCamera.Behaviour.CLOSES_AT_ONCE }, framesPort = frames.port) { video ->
      val machine = machine(model = "Something new")
      assertNull(client.get(path(machine.id)).camera().kind)
      val tried = client.post(path(machine.id, "/test")).camera()
      assertEquals(CameraState.LIVE to CameraKind.FRAMES, tried.state to tried.kind)
      frames.isLeft()
      client.post(path(machine.id, "/test"))
      assertEquals(1, video.connections.get(), "what worked is remembered")
    }
  }

  @Test
  fun `a printer that says its video is off is not asked, unless a person insists`() {
    FakePrinter(onRequest = listOf(LIVEVIEW_OFF_REPORT)).use { printer ->
      withVideo(printers = FakeNetwork(HOST to printer), watch = QUICK) { camera ->
        val machine = machine(model = "Bambu Lab P2S")
        graph.machines.startWatching()
        eventually { graph.machines.status(machine.id)?.state }
        listening.webSocket(path(machine.id, "/live")) { assertTrue("LAN Mode Liveview" in until(CameraState.OFF_ON_PRINTER).message) }
        assertEquals(0, camera.connections.get())
        assertEquals(CameraState.LIVE, client.post(path(machine.id, "/test")).camera().state)
      }
    }
  }

  @Test
  fun `how a model sends its picture goes by its name`() {
    for (name in listOf("Bambu Lab P1S", "Bambu Lab P1P", "Bambu Lab A1", "Bambu Lab A1 mini", "P1S")) assertEquals(listOf(CameraKind.FRAMES), cameraKinds(name), name)
    for (name in listOf("Bambu Lab P2S", "Bambu Lab X1 Carbon", "Bambu Lab X1E", "Bambu Lab H2D", "Bambu Lab H2S")) assertEquals(listOf(CameraKind.VIDEO), cameraKinds(name), name)
    assertEquals(2, cameraKinds("Something else").size)
  }
}
