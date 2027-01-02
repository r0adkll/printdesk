package app.printdesk.desktop

import app.printdesk.model.EstimateRequest
import app.printdesk.model.PlateEstimate
import app.printdesk.model.PlateOnPrinter
import app.printdesk.model.AdjustmentOutcome
import app.printdesk.model.PackageAdjustment
import app.printdesk.model.CopiesOn
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.PlateCopies
import app.printdesk.model.PrintSlice
import app.printdesk.model.PrintStatus
import app.printdesk.model.ReportSlice
import app.printdesk.model.ReportSliceFailure
import app.printdesk.model.SavePrintJob
import app.printdesk.model.SavePrintMachine
import app.printdesk.model.SliceOn
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The job calls over HTTP, against a server that says what it is told to. */
class JobServerTest {
  private var status = 200
  private var answer = ""
  private val asked = mutableListOf<String>()
  private val bodies = mutableListOf<String>()
  private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
    createContext("/") { exchange ->
      asked += "${exchange.requestMethod} ${exchange.requestURI}".replace("/api/v1", "")
      bodies += exchange.requestBody.readBytes().decodeToString()
      val body = answer.encodeToByteArray()
      exchange.sendResponseHeaders(status, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }
    start()
  }
  private val api: JobServer = HttpPrintdeskApi("http://127.0.0.1:${http.address.port}", "pd_test")

  @AfterTest fun stop() { http.stop(0) }

  private val job = """{"id":"j","code":"PD-7K3F2A","projectId":"p","projectName":"Case","versionId":"v","versionNumber":1,"name":"Job","note":null,"orderRef":null,"quantity":1,"colorwayId":null,"colorwayName":null,
    "choices":{},"slots":[],"prints":[{"id":"x","code":"PD-7K3F2A-1","plateId":"a","plateName":"Lid","copy":1,"printerId":"r","printerName":"P2S","machineId":null,"machineName":null,"status":"READY","statusSource":"DESKTOP",
    "progress":null,"message":null,"slice":null,"sentAtEpochMillis":null,"startedAtEpochMillis":null,"finishedAtEpochMillis":null}],"createdAtEpochMillis":1,"updatedAtEpochMillis":2,"status":"READY","counts":{"READY":1}}"""

  @Test
  fun `each call goes to its own address`() {
    answer = "[$job]"
    api.printJobs()
    api.printJobs("p", active = true, limit = 200, before = "j")
    answer = job
    assertEquals(PrintStatus.READY, api.printJob("j")?.status)
    api.createPrintJob(CreatePrintJob("p", "Job", 1, listOf(PlateCopies("Lid", listOf(CopiesOn(1, "m"))))))
    api.savePrintJob("j", SavePrintJob("Job", "note", null))
    api.savePrintMachine("j", "x", SavePrintMachine("m", "r"))
    api.reportSlice("j", "x", ReportSlice("r", PrintSlice(1, 2.0, listOf(2.0), "ab", "here")))
    api.reportSliceFailure("j", "x", ReportSliceFailure("r", "does not fit"))
    api.reslicePrint("j", "x")
    api.markPrintSent("j", "x")
    api.savePrintStatus("j", "x", PrintStatus.DONE)
    assertEquals(
      listOf(
        "GET /jobs?limit=50", "GET /jobs?projectId=p&active=true&limit=200&before=j", "GET /jobs/j", "POST /jobs", "PUT /jobs/j", "PUT /jobs/j/prints/x/machine", "PUT /jobs/j/prints/x/slice",
        "PUT /jobs/j/prints/x/slice-failure", "POST /jobs/j/prints/x/reslice", "POST /jobs/j/prints/x/sent", "PUT /jobs/j/prints/x/status",
      ),
      asked,
    )
    assertTrue("\"fingerprint\":\"ab\"" in bodies[6] && "\"slicedOn\":\"here\"" in bodies[6])
    assertTrue("\"status\":\"DONE\"" in bodies.last())
  }

  @Test
  fun `a server from before estimates has none`() {
    val request = EstimateRequest(listOf(PlateOnPrinter("Lid", "r")))
    answer = """[{"plate":"Lid","printerId":"r","seconds":60,"grams":1.5,"slicedAtEpochMillis":5}]"""
    assertEquals(listOf(PlateEstimate("Lid", "r", 60, 1.5, 5)), api.estimates("p", request))
    assertEquals(listOf("POST /projects/p/estimates"), asked)
    status = 404
    answer = ""
    assertEquals(emptyList(), api.estimates("p", request))
  }

  @Test
  fun `a server that does not know what was adjusted is told the rest`() {
    status = 400
    answer = """{"error":"Encountered an unknown key 'adjustments'"}"""
    val slice = PrintSlice(1, 2.0, listOf(2.0), "ab", "here", adjustments = listOf(PackageAdjustment("route-layer-starts", AdjustmentOutcome.APPLIED)))
    assertFailsWith<ServerRefusal> { api.reportSlice("j", "x", ReportSlice("r", slice)) }
    assertEquals(listOf(true, false), bodies.map { "adjustments" in it })
    // Without it there is nothing to leave out.
    assertFailsWith<ServerRefusal> { api.reportSlice("j", "x", ReportSlice("r", slice.copy(adjustments = null))) }
    assertEquals(3, bodies.size)
  }

  @Test
  fun `sliced files come and go as they are, and a refusal is never taken for one`() {
    val file = java.io.File.createTempFile("printdesk", ".gcode.3mf")
    try {
      answer = "not really gcode"
      api.downloadSliced("j", "x", file)
      assertEquals("not really gcode", file.readText())
      api.uploadSliced("j", "x", file)
      assertEquals("not really gcode", bodies.last())
      answer = job
      api.reslicePrint("j", "x", SliceOn.SERVER, anyWeight = true)
      assertEquals(listOf("GET /jobs/j/prints/x/sliced", "PUT /jobs/j/prints/x/sliced", "POST /jobs/j/prints/x/reslice?on=server&anyWeight=true"), asked)

      status = 404
      answer = """{"error":"the server has no sliced file of print PD-7K3F2A-1"}"""
      assertEquals("the server has no sliced file of print PD-7K3F2A-1", assertFailsWith<ServerRefusal> { api.downloadSliced("j", "x", file) }.message)
      assertEquals("not really gcode", file.readText())
      // A server from before it could slice.
      assertNull(api.slicing())
    } finally {
      file.delete()
    }
  }

  @Test
  fun `a job that is gone is null, and a refusal keeps its words`() {
    status = 404
    answer = """{"error":"no such job"}"""
    assertNull(api.printJob("j"))
    status = 409
    answer = """{"error":"it was already sent"}"""
    val refusal = assertFailsWith<ServerRefusal> { api.reslicePrint("j", "x") }
    assertEquals(409 to "it was already sent", refusal.status to refusal.message)
  }
}
