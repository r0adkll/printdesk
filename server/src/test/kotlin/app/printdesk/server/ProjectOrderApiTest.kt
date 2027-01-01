package app.printdesk.server

import app.printdesk.model.ApiError
import app.printdesk.model.ConfirmImport
import app.printdesk.model.ImportDraft
import app.printdesk.model.JobChoice
import app.printdesk.model.Project
import app.printdesk.model.SaveProjectName
import app.printdesk.model.SaveProjectOrder
import app.printdesk.model.SlotChoice
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.ZipIo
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

class ProjectOrderApiTest {

  private val upload = ZipIo.write(
    ThreeMfArchive(
      linkedMapOf(
        ThreeMfArchive.PROJECT_SETTINGS to """{"filament_settings_id":["a"],"filament_colour":["#000000"]}""".encodeToByteArray(),
        ThreeMfArchive.MODEL_SETTINGS to """
          <config>
            <object id="1"><metadata key="name" value="Case"/><metadata key="extruder" value="1"/><part id="10" subtype="normal_part"><metadata key="name" value="Body"/></part></object>
            <plate><metadata key="plater_id" value="1"/><model_instance><metadata key="object_id" value="1"/></model_instance></plate>
          </config>
        """.trimIndent().encodeToByteArray(),
      ),
    ),
  )

  private suspend fun <T> HttpResponse.read(serializer: KSerializer<T>): T = Json.decodeFromString(serializer, bodyAsText())

  private suspend fun TestServer.project(name: String): Project {
    val draft = client.post("/api/v1/imports?name=case.3mf") { setBody(upload) }.read(ImportDraft.serializer())
    return client.post("/api/v1/imports/${draft.id}/confirm") {
      contentType(ContentType.Application.Json)
      setBody(Json.encodeToString(ConfirmImport.serializer(), ConfirmImport(name, listOf(SlotChoice(1, "Body")), listOf(JobChoice(1, "Case")))))
    }.read(Project.serializer())
  }

  private suspend fun TestServer.reorder(ids: List<String>) = client.put("/api/v1/projects/order") {
    contentType(ContentType.Application.Json)
    setBody(Json.encodeToString(SaveProjectOrder.serializer(), SaveProjectOrder(ids)))
  }

  private suspend fun TestServer.names() = client.get("/api/v1/projects").read(ListSerializer(Project.serializer())).map { it.name }

  private suspend fun HttpResponse.assertRefused(status: HttpStatusCode, message: String) {
    assertEquals(status, this.status)
    assertEquals(message, read(ApiError.serializer()).error)
  }

  private val changed = "the list of projects has changed since, so the new order was not saved"

  @Test
  fun `a new project goes last, and the projects are listed in the order they are put in`() = withServer {
    val pocket = project("Pocket Case")
    val travel = project("Travel Case")
    val desk = project("Desk Stand")
    assertEquals(listOf("Pocket Case", "Travel Case", "Desk Stand"), names())

    val answer = reorder(listOf(desk.id, pocket.id, travel.id))

    assertEquals(HttpStatusCode.OK, answer.status)
    assertEquals(listOf(desk, pocket, travel), answer.read(ListSerializer(Project.serializer())))
    assertEquals(listOf("Desk Stand", "Pocket Case", "Travel Case"), names())
    project("A Case")
    assertEquals(listOf("Desk Stand", "Pocket Case", "Travel Case", "A Case"), names())
  }

  @Test
  fun `the order survives a rename and a delete, and can be changed after them`() = withServer {
    val a = project("One")
    val b = project("Two")
    val c = project("Three")
    reorder(listOf(c.id, b.id, a.id))

    client.put("/api/v1/projects/${c.id}/name") {
      contentType(ContentType.Application.Json)
      setBody(Json.encodeToString(SaveProjectName.serializer(), SaveProjectName("Zero")))
    }
    assertEquals(listOf("Zero", "Two", "One"), names())
    assertEquals(HttpStatusCode.NoContent, client.delete("/api/v1/projects/${b.id}").status)
    assertEquals(listOf("Zero", "One"), names())
    project("Four")
    assertEquals(listOf("Zero", "One", "Four"), names())
    assertEquals(HttpStatusCode.OK, reorder(listOf(a.id, c.id) + client.get("/api/v1/projects").read(ListSerializer(Project.serializer())).last().id).status)
    assertEquals(listOf("One", "Zero", "Four"), names())
  }

  @Test
  fun `an order that leaves out, repeats or makes up a project is refused and changes nothing`() = withServer {
    val a = project("One")
    val b = project("Two")

    reorder(listOf(b.id)).assertRefused(HttpStatusCode.Conflict, changed)
    reorder(emptyList()).assertRefused(HttpStatusCode.Conflict, changed)
    reorder(listOf(b.id, a.id, "nothing")).assertRefused(HttpStatusCode.Conflict, changed)
    reorder(listOf(b.id, a.id, b.id)).assertRefused(HttpStatusCode.UnprocessableEntity, "project 'Two' is listed more than once")

    assertEquals(listOf("One", "Two"), names())
  }

  @Test
  fun `a project added or deleted since the list was read refuses the order`() = withServer {
    val a = project("One")
    val b = project("Two")
    val seen = listOf(b.id, a.id)

    val c = project("Three")
    reorder(seen).assertRefused(HttpStatusCode.Conflict, changed)
    client.delete("/api/v1/projects/${c.id}")
    client.delete("/api/v1/projects/${a.id}")
    reorder(seen).assertRefused(HttpStatusCode.Conflict, changed)

    assertEquals(listOf("Two"), names())
  }
}
