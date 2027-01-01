package app.printdesk.desktop

import app.printdesk.model.Color
import app.printdesk.model.JobPackage
import app.printdesk.model.Material
import app.printdesk.model.PackageFilament
import app.printdesk.model.PresetRef
import app.printdesk.model.Printer
import app.printdesk.model.Project
import app.printdesk.model.Resolution
import app.printdesk.model.ResolveRequest
import app.printdesk.status.AmsUnit
import app.printdesk.status.FilamentFit
import app.printdesk.status.MachineStatus
import app.printdesk.status.PrinterActivity
import app.printdesk.status.PrinterState
import app.printdesk.status.StatusProblem
import app.printdesk.status.Tray
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class MachineLookTest {
  private val white = Color("c1", "White", "#FFFFFF", "mat")
  private val job = JobPackage(
    "j", "Lid", "0", 1, Printer("p", "P1S", "Bambu Lab P1S"), PresetRef("m", "P1S", 1), PresetRef("s", "Case", 1),
    listOf(PackageFilament(1, "Body", white, "Bambu PLA Basic", PresetRef("f", "PLA tuned", 1))),
  )
  private val material = Material("mat", "Bambu PLA Basic", "PLA")

  private class Api(val statuses: List<MachineStatus>?, val preset: () -> JsonObject = { JsonObject(emptyMap()) }) : PrintdeskApi {
    override fun projects(): List<Project> = error("not asked for")
    override fun resolve(projectId: String, request: ResolveRequest): Resolution = error("not asked for")
    override fun jobPackage(projectId: String, jobId: String, request: ResolveRequest): JobPackage = error("not asked for")
    override fun file(hash: String): ByteArray = error("not asked for")
    override fun flattenedPreset(ref: PresetRef) = preset()
    override fun machineStatuses(printerId: String) = statuses
  }

  private fun tray(position: Int, type: String, hex: String, id: String? = null) = Tray(0, position, isEmpty = false, materialType = type, colorHex = hex, filamentId = id)
  private fun read(id: String, vararg trays: Tray, activity: PrinterActivity = PrinterActivity.IDLE) = MachineStatus(
    id, id, 1, PrinterState(activity, null, null, null, null, null, null, emptyList(), listOf(AmsUnit(0, null, null, trays.toList())), emptyList(), 1), null,
  )
  private fun unread(id: String) = MachineStatus(id, id, 1, null, StatusProblem(StatusProblem.Kind.UNREACHABLE, "off"))
  private fun fit(api: Api, materials: () -> List<Material>) = lookAtMachines(job, api, materials)!!.machines.single().fits.getValue(1)

  @Test
  fun `the type of plastic comes from the material, not from its name`() {
    val api = Api(listOf(read("a", tray(0, "PLA", "#FFFFFF"))))
    assertIs<FilamentFit.Match>(fit(api) { listOf(material) })
    // The name starts with the maker, so taken for a type it would be found nowhere.
    assertEquals(FilamentFit.Unknown, fit(api) { emptyList() })
    assertEquals(FilamentFit.Unknown, fit(api) { error("no answer") })
  }

  @Test
  fun `without the material the preset gives the type, and its id picks among alike spools`() {
    val preset = Json.parseToJsonElement("""{"filament_type":["PLA"],"filament_id":"GFA00"}""").jsonObject
    val api = Api(listOf(read("a", tray(0, "PLA", "#FFFFFF", "GFA01"), tray(1, "PLA", "#FEFEFE", "GFA00"))), { preset })
    val match = assertIs<FilamentFit.Match>(fit(api) { emptyList() })
    assertEquals(1, match.tray.position)
    assertEquals(true, match.isSameFilament)
    // A preset that cannot be fetched costs only the id.
    val without = Api(api.statuses, { error("no answer") })
    assertEquals(0, assertIs<FilamentFit.Match>(fit(without) { listOf(material) }).tray.position)
  }

  @Test
  fun `the machine shown first can be read, then has the most loaded, then is not printing, then is listed first`() {
    fun best(vararg statuses: MachineStatus) = lookAtMachines(job, Api(statuses.toList())) { listOf(material) }!!.machines.best()?.status?.machineId
    val loaded = tray(0, "PLA", "#FFFFFF")
    assertEquals("b", best(unread("a"), read("b")))
    assertEquals("b", best(read("a"), read("b", loaded, activity = PrinterActivity.PRINTING)))
    assertEquals("b", best(read("a", loaded, activity = PrinterActivity.PAUSED), read("b", loaded)))
    assertEquals("a", best(read("a", loaded), read("b", loaded)))
    assertEquals("a", best(unread("a"), unread("b")))
    assertNull(best())
  }

  @Test
  fun `a server is asked for the printer's machines, and one from before machines has none to give`() {
    val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    server.createContext("/api/v1/printers/") { exchange ->
      val (status, body) = when (exchange.requestURI.path.split("/")[4]) {
        "p" -> 200 to """[{"machineId":"a","machineName":"Left","readAtEpochMillis":5,"state":null,"problem":{"kind":"UNREACHABLE","message":"off"}}]"""
        "locked" -> 503 to """{"error":"no key is set"}"""
        else -> 404 to """{"error":"no such API route"}"""
      }
      exchange.sendResponseHeaders(status, body.length.toLong())
      exchange.responseBody.use { it.write(body.encodeToByteArray()) }
    }
    server.start()
    try {
      val api = HttpPrintdeskApi("http://127.0.0.1:${server.address.port}", "t")
      assertEquals(listOf(MachineStatus("a", "Left", 5, null, StatusProblem(StatusProblem.Kind.UNREACHABLE, "off"))), api.machineStatuses("p"))
      assertNull(api.machineStatuses("old"))
      assertEquals("no key is set", assertFailsWith<ServerRefusal> { api.machineStatuses("locked") }.message)
    } finally {
      server.stop(0)
    }
  }
}
