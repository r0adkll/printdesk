package app.printdesk.server

import app.printdesk.live.LiveClient
import app.printdesk.live.LiveEvent
import app.printdesk.live.LiveMessage
import app.printdesk.live.liveHttpClient
import app.printdesk.model.CopiesOn
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.PlateCopies
import app.printdesk.model.SavePrinter
import app.printdesk.status.SaveMachine
import app.printdesk.status.StatusProblem
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

private const val HOST = "192.0.2.10"
private const val LIVE = "/api/v1/live"

class LiveTest {

  private suspend fun DefaultClientWebSocketSession.next(): LiveMessage = withTimeout(10.seconds) {
    LiveMessage.decode(assertIs<Frame.Text>(incoming.receive()).readText())!!
  }

  /** Whether a connection was made, hello and all. */
  private suspend fun HttpClient.canListen(origin: String? = null, token: String? = null): Boolean {
    var said = false
    try {
      webSocket(LIVE, request = {
        origin?.let { header(HttpHeaders.Origin, it) }
        token?.let { bearerAuth(it) }
      }) { said = next() is LiveMessage.Hello }
    } catch (_: Exception) {
      return false
    }
    return said
  }

  @Test
  fun `only a caller with a token or a session can listen`() = withServer {
    assertTrue(listening.canListen())
    assertTrue(listening.canListen(origin = "https://elsewhere.example.com"), "a token is never sent by a browser on its own")
    assertTrue(!anonymous.canListen())
    assertTrue(!anonymous.canListen(token = "pd_wrong"))
  }

  @Test
  fun `a browser session can listen from this server's own pages only`() = withServer(AuthTest.oidcConfig, AuthTest.provider()) {
    with(AuthTest) { signIn() }
    assertTrue(anonymous.canListen())
    assertTrue(anonymous.canListen(origin = "http://localhost"))
    assertTrue(!anonymous.canListen(origin = "https://elsewhere.example.com"))
    assertTrue(!anonymous.canListen(origin = "null"))
  }

  @Test
  fun `a listener is greeted, told how the machines are, and then what changes`() {
    FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
      withServer(secrets = Secrets.fromText(Secrets.newKey()), printers = FakeNetwork(HOST to printer), watch = QUICK) {
        val p1s = graph.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
        val machine = graph.machines.save(null, SaveMachine("Left", p1s.id, HOST, TEST_SERIAL, TEST_CODE))!!
        val status = graph.machines.status(machine.id)
        eventually { true.takeIf { printer.listenerCount == 1 } }
        delay(200.milliseconds) // for the first status to have been told to nobody

        listening.webSocket(LIVE) {
          assertEquals(LiveMessage.Hello(TEST_NOW), next())
          assertEquals<LiveMessage?>(LiveMessage.MachineStatusChanged(status!!), next())
          printer.say("""{"print":{"mc_percent":42}}""") // nothing new
          printer.say("""{"print":{"gcode_state":"PAUSE"}}""")
          assertEquals("PAUSE", assertIs<LiveMessage.MachineStatusChanged>(next()).status.state?.activityName)
          printer.say("""{"print":{"mc_percent":77}}""")
          assertEquals(77, assertIs<LiveMessage.MachineStatusChanged>(next()).status.state?.progressPercent)
        }
      }
    }
  }

  @Test
  fun `without a key every machine says so, and nothing is contacted`() {
    FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
      val network = FakeNetwork(HOST to printer)
      withServer(printers = network) {
        val p1s = graph.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
        graph.db.machineQueries.insertMachine("left", "Left", p1s.id, HOST, TEST_SERIAL, "", "", TEST_NOW, null)
        graph.machines.startWatching()
        val status = eventually { graph.live.machineStatuses().singleOrNull() }
        assertEquals(StatusProblem.Kind.CODE_NEEDED, status.problem?.kind)
        assertTrue("PRINTDESK_SECRET_KEY" in status.problem!!.message)
        assertEquals(0, network.follows.get())
      }
    }
  }

  @Test
  fun `a fault in reading a machine does not end the watch`() = withServer(secrets = Secrets.fromText(Secrets.newKey()), watch = QUICK) {
    val p1s = graph.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
    graph.db.machineQueries.insertMachine("left", "Left", p1s.id, HOST, TEST_SERIAL, "", graph.config.secrets.seal(TEST_CODE, "left"), TEST_NOW, null)
    graph.machines.startWatching()
    assertEquals(StatusProblem.Kind.UNREACHABLE, graph.machines.status("left")?.problem?.kind)
  }

  @Test
  fun `every route that changes something says what it tells, or is known to tell nothing`() {
    val silent = setOf(
      "POST /tokens", "DELETE /tokens/{id}", "POST /imports", "POST /catalog/refresh", "POST /machines/test", "POST /machines/{id}/camera/test",
      // These only work something out.
      "POST /projects/{id}/resolve", "POST /projects/{id}/estimates", "POST /projects/{id}/preview", "POST /projects/{id}/jobs/{job}/preview", "POST /projects/{id}/jobs/{job}/package",
    )
    val changing = OpenApi.operations.filter { it.method != "GET" && it.path.startsWith("/api/v1") }.map { it.method to it.path.removePrefix("/api/v1") }
    for ((method, path) in changing) {
      val told = Notices.of(HttpMethod(method), path.replace(Regex("\\{\\w+}"), "x1"))
      val route = "$method $path"
      when {
        // Told by PrintJobs, which the machines change too.
        path.startsWith("/jobs") -> assertEquals(emptyList(), told, route)
        route in silent -> assertEquals(emptyList(), told, route)
        else -> assertTrue(told.isNotEmpty(), "$route tells nobody")
      }
      if (path.startsWith("/projects/{id}") && told.isNotEmpty()) assertEquals("x1", told.filterIsInstance<LiveMessage.ProjectChanged>().single().projectId, route)
    }
  }

  @Test
  fun `changes made through the API are told, and refused ones are not`() = withServer {
    val project = graph.plainProject()
    val p1s = graph.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!
    suspend fun put(path: String, body: String) = client.put("/api/v1$path") { contentType(ContentType.Application.Json); setBody(body) }
    suspend fun post(path: String, body: String) = client.post("/api/v1$path") { contentType(ContentType.Application.Json); setBody(body) }

    listening.webSocket(LIVE) {
      assertIs<LiveMessage.Hello>(next())
      put("/projects/$project/name", """{"name":" "}""")
      put("/projects/$project/name", """{"name":"Another"}""")
      assertEquals(listOf(LiveMessage.ProjectsChanged, LiveMessage.ProjectChanged(project)), listOf(next(), next()))
      post("/colors", """{"name":"Red","hex":"#FF0000"}""")
      assertEquals(LiveMessage.SettingsChanged, next())

      val jobs = graph.printJobs
      val job = jobs.create(CreatePrintJob(project, "One", 1, listOf(PlateCopies("Case", listOf(CopiesOn(1, printerId = p1s.id))))))
      val changed = LiveMessage.JobChanged(job.id, project)
      assertEquals(changed, next())
      val print = "/jobs/${job.id}/prints/${job.prints.single().id}"
      val slice = """{"seconds":1,"grams":1.0,"filamentGrams":[1.0],"fingerprint":"${"a".repeat(64)}","slicedOn":"desk"}"""
      put("/jobs/${job.id}", """{"name":"Two"}""")
      put("$print/slice-failure", """{"printerId":"${p1s.id}","message":"No."}""")
      post("$print/reslice", "")
      put("$print/slice", """{"printerId":"${p1s.id}","slice":$slice}""")
      put("$print/slice", """{"printerId":"${p1s.id}","slice":$slice}""") // refused: it is ready by now
      put("$print/machine", """{"printerId":"${p1s.id}"}""")
      post("$print/sent", "")
      put("$print/status", """{"status":"PRINTING"}""")
      repeat(7) { assertEquals(changed, next()) }
      client.delete("/api/v1/jobs/${job.id}")
      assertEquals(changed.copy(deleted = true), next())
      client.delete("/api/v1/projects/$project")
      assertEquals(listOf(LiveMessage.ProjectsChanged, LiveMessage.ProjectChanged(project, deleted = true)), listOf(next(), next()))
      assertNull(withTimeoutOrNull(200.milliseconds) { incoming.receive() })
    }
  }

  // ---- Over a real socket -----------------------------------------------------

  private class Running(val graph: ServerGraph, val token: String, val tokenId: String, val start: (Int) -> Pair<EmbeddedServer<*, *>, Int>)

  private fun running(live: LiveHub, block: suspend Running.() -> Unit) {
    val dir = Files.createTempDirectory("printdesk-test").toFile()
    val graph = ServerGraph(Config(dir, 0), { TEST_NOW }, printerStatus = NoPrinters, live = live)
    val started = mutableListOf<EmbeddedServer<*, *>>()
    try {
      val made = graph.tokens.create("test")
      runBlocking {
        Running(graph, made.secret, made.token.id) { port -> serve(graph, port).also { started += it.first } }.block()
      }
    } finally {
      started.forEach { it.stop(0, 1000) }
      graph.close()
      dir.deleteRecursively()
    }
  }

  /** On its own, as inside a coroutine the server would belong to that one, which would then never end. */
  private fun serve(graph: ServerGraph, port: Int): Pair<EmbeddedServer<*, *>, Int> {
    val server = embeddedServer(CIO, port = port, host = "127.0.0.1") { printdesk(graph) }.start(wait = false)
    return server to runBlocking { server.engine.resolvedConnectors().single().port }
  }

  @Test
  fun `a listener that takes nothing is dropped, and the others miss nothing`() = running(LiveHub({ TEST_NOW }, queueSize = 20)) {
    val (_, port) = start(0)
    liveHttpClient().use { http ->
      val got = Channel<LiveEvent>(Channel.UNLIMITED)
      val good = launchIn { LiveClient("http://127.0.0.1:$port", token, http).events.collect(got::send) }
      assertIs<LiveEvent.Connected>(withTimeout(10.seconds) { got.receive() })

      Socket(InetAddress.getLoopbackAddress(), port).use { slow ->
        slow.getOutputStream().write(
          ("GET $LIVE HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer $token\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n" +
            "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n").encodeToByteArray(),
        )
        eventually { true.takeIf { graph.live.listenerCount == 2 } }

        // Long enough that what the system itself holds for a connection fills up too.
        val long = "x".repeat(50_000)
        var sent = 0
        while (graph.live.listenerCount == 2 && sent < 2000) {
          graph.live.publish(LiveMessage.JobChanged("$sent", long))
          sent++
          val event = withTimeout(5.seconds) { got.receive() }
          assertEquals("$sent", "${(assertIs<LiveMessage.JobChanged>(assertIs<LiveEvent.Received>(event).message)).jobId.toInt() + 1}")
        }
        assertEquals(1, graph.live.listenerCount, "the slow one was still there after $sent messages")
        graph.live.publish(LiveMessage.ProjectsChanged)
        assertEquals(LiveEvent.Received(LiveMessage.ProjectsChanged), withTimeout(5.seconds) { got.receive() })
        // And its socket is closed, not left hanging.
        slow.soTimeout = 10_000
        val buffer = ByteArray(1 shl 16)
        try {
          do { val read = slow.getInputStream().read(buffer) } while (read >= 0)
        } catch (e: SocketTimeoutException) {
          throw AssertionError("the dropped connection was left open", e)
        } catch (_: IOException) {
          // Cut off, which is as good.
        }
      }
      good.cancel()
    }
  }

  @Test
  fun `the client comes back by itself and says so, and stops when its token is revoked`() = running(LiveHub({ TEST_NOW })) {
    val (first, port) = start(0)
    liveHttpClient().use { http ->
      val got = Channel<LiveEvent>(Channel.UNLIMITED)
      suspend fun next() = withTimeout(15.seconds) { got.receive() }
      val listening = launchIn { LiveClient("http://127.0.0.1:$port/", token, http, retryFirst = 50.milliseconds, retryAtMost = 200.milliseconds).events.collect(got::send) }
      assertEquals(LiveEvent.Connected(again = false, LiveMessage.Hello(TEST_NOW)), next())
      graph.live.publish(LiveMessage.MachinesChanged)
      assertEquals(LiveEvent.Received(LiveMessage.MachinesChanged), next())

      first.stop(0, 1000)
      assertEquals(LiveEvent.Disconnected, next())
      delay(500.milliseconds)
      start(port)
      assertEquals(LiveEvent.Connected(again = true, LiveMessage.Hello(TEST_NOW)), next())

      graph.tokens.revoke(tokenId)
      graph.live.tokenRevoked(tokenId)
      assertEquals(listOf(LiveEvent.Disconnected, LiveEvent.Refused), listOf(next(), next()))
      withTimeout(5.seconds) { listening.join() }
    }
  }

  @Test
  fun `a client that starts before its server waits for it`() = running(LiveHub({ TEST_NOW }, listenFor = 300.milliseconds)) {
    val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
    liveHttpClient().use { http ->
      val got = Channel<LiveEvent>(Channel.UNLIMITED)
      suspend fun next() = withTimeout(15.seconds) { got.receive() }
      val listening = launchIn { LiveClient("http://127.0.0.1:$port", token, http, 50.milliseconds, 200.milliseconds).events.collect(got::send) }
      assertEquals(LiveEvent.Disconnected, next())
      start(port)
      assertEquals(false, assertIs<LiveEvent.Connected>(next()).again)
      // The server ends a long connection now and then, so that who may listen is looked at again.
      assertEquals(LiveEvent.Disconnected, next())
      assertEquals(true, assertIs<LiveEvent.Connected>(next()).again)
      listening.cancel()
    }
  }

  private val scope = CoroutineScope(Dispatchers.Default)
  private fun launchIn(block: suspend () -> Unit) = scope.launch { block() }
}
