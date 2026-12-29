package app.printdesk.server

import app.printdesk.model.ApiError
import app.printdesk.model.ImportDraft
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.ThreeMfReader
import app.printdesk.threemf.ZipIo
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

class ImportApiTest {

  private val modelSettings = """
    <config>
      <object id="11">
        <metadata key="name" value="Lid"/>
        <metadata key="extruder" value="1"/>
        <part id="7" subtype="normal_part"><metadata key="name" value="Lid"/></part>
        <part id="8" subtype="normal_part"><metadata key="name" value="Logo"/><metadata key="extruder" value="2"/></part>
      </object>
      <plate>
        <metadata key="plater_id" value="1"/>
        <metadata key="plater_name" value="Case"/>
        <model_instance><metadata key="object_id" value="11"/></model_instance>
      </plate>
    </config>
  """.trimIndent()

  private val projectSettings = """
    {"printer_settings_id":"Bambu Lab P2S 0.4 nozzle","print_settings_id":"0.20mm Standard @BBL P2S",
     "filament_settings_id":["PLA A","PLA B","TPU"],"filament_colour":["#000000","#8E9089","#F930F3"],
     "filament_type":["PLA","PLA","TPU"],"wipe_tower_x":["165"],"wipe_tower_y":["203.5"]}
  """.trimIndent()

  private fun slicerFile(): ByteArray = ZipIo.write(
    ThreeMfArchive(
      linkedMapOf(
        "3D/3dmodel.model" to "<model/>".encodeToByteArray(),
        ThreeMfArchive.PROJECT_SETTINGS to projectSettings.encodeToByteArray(),
        ThreeMfArchive.MODEL_SETTINGS to modelSettings.encodeToByteArray(),
        "Metadata/plate_1.gcode" to "G28".encodeToByteArray(),
      ),
    ),
  )

  private fun withServer(block: suspend ApplicationTestBuilder.(ServerGraph) -> Unit) {
    val dir: File = Files.createTempDirectory("printdesk-test").toFile()
    val graph = ServerGraph(Config(dir, 0), clock = { 1_700_000_000_000 })
    try {
      testApplication {
        application { printdesk(graph) }
        block(graph)
      }
    } finally {
      graph.close()
      dir.deleteRecursively()
    }
  }

  private suspend fun HttpResponse.draft() = Json.decodeFromString(ImportDraft.serializer(), bodyAsText())

  @Test
  fun `uploading a slicer file returns a draft describing its plates, parts and filaments`() = withServer {
    val response = client.post("/api/v1/imports?name=case.3mf") { setBody(slicerFile()) }

    assertEquals(HttpStatusCode.Created, response.status)
    val draft = response.draft()
    assertEquals("case.3mf", draft.sourceName)
    assertEquals(listOf("Case"), draft.plates.map { it.name })
    assertEquals(listOf("Lid" to 1, "Logo" to 2), draft.plates.single().objects.single().parts.map { it.name to it.slot })
    assertEquals(listOf(true, true, false), draft.filaments.map { it.used })
    assertEquals("Bambu Lab P2S 0.4 nozzle", draft.printerPreset)
  }

  @Test
  fun `the stored template has no settings or gcode, and the original is kept byte for byte`() = withServer {
    val upload = slicerFile()
    val draft = client.post("/api/v1/imports?name=case.3mf") { setBody(upload) }.draft()

    val template = ZipIo.read(client.get("/api/v1/files/${draft.templateFile}").readRawBytes())
    val original = client.get("/api/v1/files/${draft.originalFile}").readRawBytes()

    assertNull(template[ThreeMfArchive.PROJECT_SETTINGS])
    assertNull(template["Metadata/plate_1.gcode"])
    assertNotNull(template[ThreeMfArchive.MODEL_SETTINGS])
    assertEquals(listOf("Case"), ThreeMfReader.read(template).plates.map { it.name })
    assertContentEquals(upload, original)
  }

  @Test
  fun `plate layout settings are kept beside the draft when the settings document is stripped`() = withServer { graph ->
    val draft = client.post("/api/v1/imports?name=case.3mf") { setBody(slicerFile()) }.draft()

    val layout = graph.db.importDraftQueries.byId(draft.id).executeAsOne().layout_json

    assertTrue("wipe_tower_x" in layout && "203.5" in layout, layout)
  }

  @Test
  fun `a draft can be fetched again and appears in the list`() = withServer {
    val created = client.post("/api/v1/imports?name=case.3mf") { setBody(slicerFile()) }.draft()

    val fetched = client.get("/api/v1/imports/${created.id}").draft()
    val listed = Json.decodeFromString(ListSerializer(ImportDraft.serializer()), client.get("/api/v1/imports").bodyAsText())

    assertEquals(created, fetched)
    assertEquals(listOf(created), listed)
  }

  @Test
  fun `uploading the same file twice stores its bytes once`() = withServer { graph ->
    val upload = slicerFile()
    val first = client.post("/api/v1/imports?name=a.3mf") { setBody(upload) }.draft()
    val second = client.post("/api/v1/imports?name=b.3mf") { setBody(upload) }.draft()

    assertEquals(first.originalFile, second.originalFile)
    assertEquals(first.templateFile, second.templateFile)
    assertEquals(2L, graph.db.storedFileQueries.count().executeAsOne())
  }

  @Test
  fun `a file that is not a 3mf is refused with a reason and nothing is stored`() = withServer { graph ->
    val response = client.post("/api/v1/imports?name=notes.txt") { setBody("hello".encodeToByteArray()) }

    assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
    assertEquals("the upload is not a 3mf (zip) file", Json.decodeFromString(ApiError.serializer(), response.bodyAsText()).error)
    assertEquals(0L, graph.db.storedFileQueries.count().executeAsOne())
  }

  @Test
  fun `a bare-mesh 3mf is refused for now`() = withServer {
    val bare = ZipIo.write(ThreeMfArchive(linkedMapOf("3D/3dmodel.model" to "<model/>".encodeToByteArray())))

    val response = client.post("/api/v1/imports?name=mesh.3mf") { setBody(bare) }

    assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
  }

  @Test
  fun `an upload without a name is a bad request`() = withServer {
    assertEquals(HttpStatusCode.BadRequest, client.post("/api/v1/imports") { setBody(slicerFile()) }.status)
  }

  @Test
  fun `unknown imports and files are not found, and a path-like hash cannot escape the store`() = withServer {
    assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/imports/nope").status)
    assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/files/${"0".repeat(64)}").status)
    assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/files/..%2F..%2Fdb%2Fprintdesk.db").status)
  }

  @Test
  fun `health check answers`() = withServer {
    assertEquals("ok", client.get("/healthz").bodyAsText())
  }
}
