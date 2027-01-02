package app.printdesk.desktop

import app.printdesk.status.CameraKind
import app.printdesk.status.SaveMachine
import app.printdesk.status.StatusProblem
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The machine calls over HTTP, against a server that says what it is told to. */
class MachineServerTest {
  private var status = 200
  private var answer = ""
  private val asked = mutableListOf<Pair<String, String>>()
  private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
    createContext("/") { exchange ->
      asked += "${exchange.requestMethod} ${exchange.requestURI}" to exchange.requestBody.readBytes().decodeToString()
      val body = answer.encodeToByteArray()
      exchange.sendResponseHeaders(status, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }
    start()
  }
  private val api: MachineServer = HttpPrintdeskApi("http://127.0.0.1:${http.address.port}", "pd_test")

  @AfterTest fun stop() { http.stop(0) }

  private val saved = """{"id":"m1","name":"Left","printerId":"p","host":"192.0.2.10","serial":"01P00A000000000","fingerprint":"ab","hasCode":true}"""

  @Test
  fun `machines are listed, and a server from before them has none`() {
    answer = """{"machines":[$saved],"statusUnavailable":null}"""
    assertEquals(listOf("Left"), api.machines()?.machines?.map { it.name })
    // Nor does a server from before issuers were checked say whether it was.
    assertNull(api.machines()?.machines?.single()?.issuerVerified)
    status = 404
    answer = """{"error":"no such thing"}"""
    assertNull(api.machines())
  }

  @Test
  fun `a save sends the access code only when there is one`() {
    answer = saved
    api.saveMachine(null, SaveMachine("Left", "p", "192.0.2.10", "01P00A000000000", "12345678"))
    api.saveMachine("m1", SaveMachine("Left", "p", "192.0.2.10", "01P00A000000000"))
    assertEquals(listOf("POST /api/v1/machines", "PUT /api/v1/machines/m1"), asked.map { it.first })
    assertEquals(listOf(true, false), asked.map { "\"code\"" in it.second })
    assertEquals(listOf(false, false), asked.map { "acceptFingerprint" in it.second })
    api.saveMachine(null, SaveMachine("Left", "p", "192.0.2.10", "01P00A000000000", "12345678", "ab"))
    assertTrue("\"acceptFingerprint\":\"ab\"" in asked.last().second)
  }

  @Test
  fun `a machine that was not read comes with how far the test got`() {
    status = 502
    answer = """{"error":"The access code was not accepted.","test":{"reachable":true,"secure":true,"certificateMatches":true,"fingerprint":"ab","signedIn":false,"fullReport":false,"state":null,"problem":{"kind":"NOT_AUTHORIZED","message":"The access code was not accepted."}}}"""
    val refusal = assertFailsWith<MachineUnread> { api.saveMachine(null, SaveMachine("Left", "p", "192.0.2.10", "01P00A000000000", "12345678")) }
    assertEquals("The access code was not accepted.", refusal.message)
    assertEquals(StatusProblem.Kind.NOT_AUTHORIZED, refusal.test.problem?.kind)

    // A proxy's 502 has none, and is said as any other refusal.
    answer = "<html>Bad gateway</html>"
    val other = assertFailsWith<ServerRefusal> { api.saveMachine(null, SaveMachine("Left", "p", "192.0.2.10", "01P00A000000000", "12345678")) }
    assertEquals("the server answered 502", other.message)
  }

  @Test
  fun `a refusal keeps its status, and a delete names its machine`() {
    status = 409
    answer = """{"error":"The access code must be entered again."}"""
    assertEquals(409, assertFailsWith<ServerRefusal> { api.saveMachine("m1", SaveMachine("Left", "p", "192.0.2.11", "01P00A000000000")) }.status)
    status = 200
    answer = ""
    api.deleteMachine("m1")
    assertEquals("DELETE /api/v1/machines/m1", asked.last().first)
  }

  @Test
  fun `a camera is asked for, switched and tried, and a picture or why there is none comes back`() {
    answer = """{"machineId":"m1","enabled":true,"kind":"FRAMES","state":"READY","message":"Ready.","needs":"Port 6000."}"""
    assertEquals(CameraKind.FRAMES, api.camera("m1")?.kind)
    api.switchCamera("m1", true)
    api.testCamera("m1")
    assertEquals(listOf("GET /api/v1/machines/m1/camera", "PUT /api/v1/machines/m1/camera", "POST /api/v1/machines/m1/camera/test"), asked.map { it.first })
    assertEquals("""{"enabled":true}""", asked[1].second)
    answer = "a picture"
    assertEquals("a picture", api.cameraStill("m1").bytes?.decodeToString())
    status = 409
    answer = """{"error":"The camera is switched off in Printdesk."}"""
    assertEquals("The camera is switched off in Printdesk.", api.cameraStill("m1").why)
    // A server from before cameras.
    status = 404
    assertNull(api.camera("m1"))
    assertFailsWith<ServerRefusal> { api.cameraStill("m1") }
  }
}
