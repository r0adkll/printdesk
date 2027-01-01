package app.printdesk.server

import app.printdesk.model.AddVersion
import app.printdesk.model.ApiError
import app.printdesk.model.ConfirmImport
import app.printdesk.model.ImportDraft
import app.printdesk.model.JobChoice
import app.printdesk.model.Project
import app.printdesk.model.SaveProjectName
import app.printdesk.model.SlotChoice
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

class RenameApiTest {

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

  private val slots = listOf(SlotChoice(1, "Body"))
  private val jobs = listOf(JobChoice(1, "Case"))

  private suspend fun TestServer.draft() = client.post("/api/v1/imports?name=case.3mf") { setBody(upload) }.read(ImportDraft.serializer())

  private suspend fun TestServer.confirm(draft: ImportDraft, name: String) = client.post("/api/v1/imports/${draft.id}/confirm") {
    contentType(ContentType.Application.Json)
    setBody(Json.encodeToString(ConfirmImport.serializer(), ConfirmImport(name, slots, jobs)))
  }

  private suspend fun TestServer.project(name: String): Project = confirm(draft(), name).read(Project.serializer())

  private suspend fun TestServer.rename(id: String, name: String) = client.put("/api/v1/projects/$id/name") {
    contentType(ContentType.Application.Json)
    setBody(Json.encodeToString(SaveProjectName.serializer(), SaveProjectName(name)))
  }

  private suspend fun TestServer.nameOf(id: String) = client.get("/api/v1/projects/$id").read(Project.serializer()).name

  private suspend fun HttpResponse.assertRefused(message: String) {
    assertEquals(HttpStatusCode.UnprocessableEntity, status)
    assertEquals(message, read(ApiError.serializer()).error)
  }

  @Test
  fun `a project is renamed, trimmed, and the rest of it stays`() = withServer {
    val project = project("Pocket Case")

    val answer = rename(project.id, "  Travel Case ")

    assertEquals(HttpStatusCode.OK, answer.status)
    assertEquals(project.copy(name = "Travel Case"), answer.read(Project.serializer()))
    assertEquals("Travel Case", nameOf(project.id))
    // Its own name again, or only in other letters, is no clash with itself.
    assertEquals(HttpStatusCode.OK, rename(project.id, "Travel Case").status)
    assertEquals(HttpStatusCode.OK, rename(project.id, "TRAVEL case").status)
    assertEquals("TRAVEL case", nameOf(project.id))
    assertEquals(HttpStatusCode.OK, rename(project.id, "x".repeat(100)).status)
  }

  @Test
  fun `an empty, a long and a taken name are refused, and the old one stays`() = withServer {
    val project = project("Pocket Case")
    project("Pro Case")

    rename(project.id, "   ").assertRefused("the project needs a name")
    rename(project.id, "x".repeat(101)).assertRefused("a project's name can be at most 100 characters")
    rename(project.id, " pro CASE ").assertRefused("there is already a project named 'Pro Case'")

    assertEquals("Pocket Case", nameOf(project.id))
  }

  @Test
  fun `an import cannot make a project under a taken name, and its draft can be confirmed again`() = withServer {
    project("Pocket Case")
    val draft = draft()

    confirm(draft, " pocket CASE ").assertRefused("there is already a project named 'Pocket Case'")
    confirm(draft, "   ").assertRefused("the project needs a name")

    assertEquals(1, graph.projects.list().size)
    assertEquals(false, graph.imports.get(draft.id)!!.confirmed)
    assertEquals(HttpStatusCode.Created, confirm(draft, "Travel Case").status)
  }

  @Test
  fun `an import can be a new version of a project, whose name is no clash with itself`() = withServer {
    val project = project("Pocket Case")

    val answer = client.post("/api/v1/projects/${project.id}/versions") {
      contentType(ContentType.Application.Json)
      setBody(Json.encodeToString(AddVersion.serializer(), AddVersion(draft().id, slots, jobs)))
    }

    assertEquals(HttpStatusCode.Created, answer.status)
    assertEquals(listOf(1, 2), graph.projects.get(project.id)!!.versions.map { it.number })
  }

  @Test
  fun `projects that already share a name are still listed and opened, and one can be renamed`() = withServer {
    val first = project("Pocket Case")
    val second = project("Travel Case")
    // As an import could leave them before it checked the name.
    graph.db.projectQueries.renameProject("Pocket Case", second.id)

    val listed = client.get("/api/v1/projects").read(ListSerializer(Project.serializer()))
    assertEquals(listOf(first.id to "Pocket Case", second.id to "Pocket Case"), listed.map { it.id to it.name })
    assertEquals("Pocket Case", nameOf(second.id))
    assertEquals(HttpStatusCode.OK, rename(second.id, "Desk Stand").status)
    assertEquals(listOf("Pocket Case", "Desk Stand"), graph.projects.list().map { it.name })
  }

  @Test
  fun `a project that is not there is not found`() = withServer {
    val answer = rename("nothing", "Travel Case")

    assertEquals(HttpStatusCode.NotFound, answer.status)
    assertEquals("no such project", answer.read(ApiError.serializer()).error)
  }
}
