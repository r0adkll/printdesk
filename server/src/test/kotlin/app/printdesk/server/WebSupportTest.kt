package app.printdesk.server

import app.printdesk.model.ApiError
import app.printdesk.model.ConfirmImport
import app.printdesk.model.ImportDraft
import app.printdesk.model.JobChoice
import app.printdesk.model.Project
import app.printdesk.model.SignInOptions
import app.printdesk.model.SlotChoice
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.ZipIo
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json

/** What the web app needs from the server beyond the data API. */
class WebSupportTest {

  private val picture1 = byteArrayOf(1, 2, 3)
  private val picture2 = byteArrayOf(4, 5, 6, 7)
  private val upload = ZipIo.write(
    ThreeMfArchive(
      linkedMapOf(
        ThreeMfArchive.PROJECT_SETTINGS to """{"filament_settings_id":["a"],"filament_colour":["#000000"]}""".encodeToByteArray(),
        ThreeMfArchive.MODEL_SETTINGS to """
          <config>
            <object id="1"><metadata key="name" value="Case"/><metadata key="extruder" value="1"/><part id="10" subtype="normal_part"><metadata key="name" value="Body"/></part></object>
            <plate><metadata key="plater_id" value="1"/><model_instance><metadata key="object_id" value="1"/></model_instance></plate>
            <plate><metadata key="plater_id" value="2"/><model_instance><metadata key="object_id" value="1"/></model_instance></plate>
            <plate><metadata key="plater_id" value="3"/><model_instance><metadata key="object_id" value="1"/></model_instance></plate>
          </config>
        """.trimIndent().encodeToByteArray(),
        "Metadata/plate_1.png" to picture1,
        "Metadata/plate_2.png" to picture2,
      ),
    ),
  )

  @Test
  fun `anyone can ask how to sign in, and the answer follows the configuration`() {
    withServer { assertEquals(SignInOptions(provider = false), Json.decodeFromString(SignInOptions.serializer(), anonymous.get("/auth/options").bodyAsText())) }
    withServer(OidcConfig("https://id.test", "printdesk", "s", setOf("a@b.c")), io.ktor.client.HttpClient(io.ktor.client.engine.mock.MockEngine { error("not called") })) {
      assertEquals(SignInOptions(provider = true), Json.decodeFromString(SignInOptions.serializer(), anonymous.get("/auth/options").bodyAsText()))
    }
  }

  @Test
  fun `an unknown API path answers with an API error, signed in or not`() = withServer {
    val signedIn = client.get("/api/v1/nope")
    val anonymous = anonymous.get("/api/v2/anything/at/all")

    assertEquals(HttpStatusCode.NotFound, signedIn.status)
    assertEquals(ApiError("no such API route"), Json.decodeFromString(ApiError.serializer(), signedIn.bodyAsText()))
    assertEquals(HttpStatusCode.NotFound, anonymous.status)
  }

  @Test
  fun `a draft serves the slicer's picture of each plate that has one`() = withServer {
    val draft = Json.decodeFromString(ImportDraft.serializer(), client.post("/api/v1/imports?name=case.3mf") { setBody(upload) }.bodyAsText())
    val base = "/api/v1/imports/${draft.id}/plates"

    val first = client.get("$base/1/thumbnail")
    assertEquals(ContentType.Image.PNG, first.contentType())
    assertContentEquals(picture1, first.readRawBytes())
    assertContentEquals(picture2, client.get("$base/2/thumbnail").readRawBytes())
    assertEquals(HttpStatusCode.NotFound, client.get("$base/3/thumbnail").status)
    assertEquals(HttpStatusCode.NotFound, client.get("$base/x/thumbnail").status)
    assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/imports/nope/plates/1/thumbnail").status)
    assertEquals(HttpStatusCode.Unauthorized, anonymous.get("$base/1/thumbnail").status)
  }

  @Test
  fun `a job serves the picture of the plate it prints`() = withServer {
    val draft = Json.decodeFromString(ImportDraft.serializer(), client.post("/api/v1/imports?name=case.3mf") { setBody(upload) }.bodyAsText())
    val answers = ConfirmImport("Case", listOf(SlotChoice(1, "Body")), listOf(JobChoice(2, "Second"), JobChoice(3, "Third")))
    val project = Json.decodeFromString(
      Project.serializer(),
      client.post("/api/v1/imports/${draft.id}/confirm") {
        contentType(ContentType.Application.Json)
        setBody(Json.encodeToString(ConfirmImport.serializer(), answers))
      }.bodyAsText(),
    )
    val (second, third) = project.versions.single().jobs
    val base = "/api/v1/projects/${project.id}/jobs"

    assertContentEquals(picture2, client.get("$base/${second.id}/thumbnail").readRawBytes())
    assertEquals(HttpStatusCode.NotFound, client.get("$base/${third.id}/thumbnail").status)
    assertEquals(HttpStatusCode.NotFound, client.get("$base/nope/thumbnail").status)
  }
}
