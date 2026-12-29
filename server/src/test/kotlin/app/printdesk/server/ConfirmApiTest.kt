package app.printdesk.server

import app.printdesk.model.ApiError
import app.printdesk.model.ConfirmImport
import app.printdesk.model.ImportDraft
import app.printdesk.model.JobChoice
import app.printdesk.model.Project
import app.printdesk.model.SlotChoice
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.ZipIo
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

class ConfirmApiTest {

  /** Plate 1: a body and a two-colour lid. Plate 2: an insert in filament 3. Plate 3: empty. */
  private val modelSettings = """
    <config>
      <object id="2">
        <metadata key="name" value="Body"/>
        <metadata key="extruder" value="1"/>
        <part id="1" subtype="normal_part"><metadata key="name" value="Body"/></part>
      </object>
      <object id="11">
        <metadata key="name" value="Lid"/>
        <metadata key="extruder" value="1"/>
        <metadata key="bottom_shell_layers" value="5"/>
        <part id="7" subtype="normal_part"><metadata key="name" value="Lid"/></part>
        <part id="8" subtype="normal_part">
          <metadata key="name" value="Logo"/><metadata key="extruder" value="2"/>
          <metadata key="bottom_surface_pattern" value="concentric"/>
        </part>
      </object>
      <object id="20">
        <metadata key="name" value="Insert"/>
        <metadata key="extruder" value="3"/>
        <part id="19" subtype="normal_part"><metadata key="name" value="Insert"/></part>
      </object>
      <plate>
        <metadata key="plater_id" value="1"/><metadata key="plater_name" value="Case"/>
        <model_instance><metadata key="object_id" value="2"/></model_instance>
        <model_instance><metadata key="object_id" value="11"/></model_instance>
      </plate>
      <plate>
        <metadata key="plater_id" value="2"/><metadata key="plater_name" value="Inserts"/>
        <metadata key="bed_type" value="High Temp Plate"/>
        <model_instance><metadata key="object_id" value="20"/></model_instance>
      </plate>
      <plate>
        <metadata key="plater_id" value="3"/><metadata key="plater_name" value=""/>
      </plate>
    </config>
  """.trimIndent()

  private val projectSettings = """
    {"filament_settings_id":["PLA A","PLA B","TPU"],"filament_colour":["#000000","#8E9089","#F930F3"],
     "filament_type":["PLA","PLA","TPU"],"wipe_tower_x":["165"]}
  """.trimIndent()

  private val upload = ZipIo.write(
    ThreeMfArchive(
      linkedMapOf(
        ThreeMfArchive.PROJECT_SETTINGS to projectSettings.encodeToByteArray(),
        ThreeMfArchive.MODEL_SETTINGS to modelSettings.encodeToByteArray(),
      ),
    ),
  )

  private val goodAnswers = ConfirmImport(
    projectName = "Pocket Case",
    slots = listOf(SlotChoice(1, "Body"), SlotChoice(2, "Logo"), SlotChoice(3, "Insert")),
    jobs = listOf(JobChoice(1, "Case and lid"), JobChoice(2, "Inserts")),
  )

  private fun withDraft(block: suspend ApplicationTestBuilder.(ServerGraph, ImportDraft) -> Unit) {
    val dir = Files.createTempDirectory("printdesk-test").toFile()
    val graph = ServerGraph(Config(dir, 0), clock = { 1_700_000_000_000 })
    try {
      testApplication {
        application { printdesk(graph) }
        val draft = Json.decodeFromString(
          ImportDraft.serializer(),
          client.post("/api/v1/imports?name=pocket.3mf") { setBody(upload) }.bodyAsText(),
        )
        block(graph, draft)
      }
    } finally {
      graph.close()
      dir.deleteRecursively()
    }
  }

  private suspend fun HttpClient.confirm(draft: ImportDraft, answers: ConfirmImport): HttpResponse =
    post("/api/v1/imports/${draft.id}/confirm") {
      contentType(ContentType.Application.Json)
      setBody(Json.encodeToString(ConfirmImport.serializer(), answers))
    }

  private suspend fun HttpResponse.project() = Json.decodeFromString(Project.serializer(), bodyAsText())
  private suspend fun HttpResponse.error() = Json.decodeFromString(ApiError.serializer(), bodyAsText()).error

  @Test
  fun `confirming a draft creates a project whose first version has the chosen jobs and named slots`() = withDraft { _, draft ->
    val response = client.confirm(draft, goodAnswers)

    assertEquals(HttpStatusCode.Created, response.status)
    val project = response.project()
    val version = project.versions.single()
    assertEquals("Pocket Case", project.name)
    assertEquals(1, version.number)
    assertEquals(draft.templateFile, version.templateFile)
    assertEquals(listOf(1 to "Body", 2 to "Logo", 3 to "Insert"), version.slots.map { it.filamentSlot to it.name })
    assertEquals(listOf(1 to "Case and lid", 2 to "Inserts"), version.jobs.map { it.plateIndex to it.name })
    assertEquals(mapOf("bed_type" to "High Temp Plate"), version.jobs[1].settings)
  }

  @Test
  fun `each part lands in its own slot, falling back to its object's, and keeps both levels of overrides`() = withDraft { _, draft ->
    val version = client.confirm(draft, goodAnswers).project().versions.single()
    val slotName = version.slots.associate { it.id to it.name }

    val parts = version.jobs[0].parts
    assertEquals(
      listOf("Body/Body" to "Body", "Lid/Lid" to "Body", "Lid/Logo" to "Logo"),
      parts.map { "${it.objectName}/${it.name}" to slotName[it.slotId] },
    )
    assertEquals(listOf("2" to "1", "11" to "7", "11" to "8"), parts.map { it.objectId to it.partId })
    assertEquals(mapOf("bottom_shell_layers" to "5", "bottom_surface_pattern" to "concentric"), parts[2].overrides)
    assertEquals("Insert", slotName[version.jobs[1].parts.single().slotId])
  }

  @Test
  fun `plates that are not chosen are left out, and only their slots can go unnamed`() = withDraft { _, draft ->
    val answers = ConfirmImport("Inserts only", listOf(SlotChoice(3, "Insert")), listOf(JobChoice(2, "Inserts")))

    val version = client.confirm(draft, answers).project().versions.single()

    assertEquals(listOf("Inserts"), version.jobs.map { it.name })
    assertEquals(listOf("Insert"), version.slots.map { it.name })
  }

  @Test
  fun `the project can be fetched and listed after confirming`() = withDraft { _, draft ->
    val created = client.confirm(draft, goodAnswers).project()

    val fetched = client.get("/api/v1/projects/${created.id}").project()
    val listed = Json.decodeFromString(ListSerializer(Project.serializer()), client.get("/api/v1/projects").bodyAsText())

    assertEquals(created, fetched)
    assertEquals(listOf(created), listed)
  }

  @Test
  fun `a draft can only be confirmed once`() = withDraft { _, draft ->
    client.confirm(draft, goodAnswers)

    val second = client.confirm(draft, goodAnswers.copy(projectName = "Again"))

    assertEquals(HttpStatusCode.Conflict, second.status)
    assertEquals(1, Json.decodeFromString(ListSerializer(Project.serializer()), client.get("/api/v1/projects").bodyAsText()).size)
  }

  @Test
  fun `a filament a chosen plate prints with must be given a slot name`() = withDraft { graph, draft ->
    val answers = goodAnswers.copy(slots = listOf(SlotChoice(1, "Body"), SlotChoice(3, "Insert")))

    val response = client.confirm(draft, answers)

    assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
    assertEquals("plate 1 prints with filament 2, which has no slot name", response.error())
    assertEquals(0, graph.projects.list().size)
  }

  @Test
  fun `answers that do not fit the file are refused with the reason`() = withDraft { graph, draft ->
    val cases = mapOf(
      goodAnswers.copy(projectName = "  ") to "the project needs a name",
      goodAnswers.copy(jobs = emptyList()) to "choose at least one plate to keep",
      goodAnswers.copy(jobs = listOf(JobChoice(9, "Ghost"))) to "the file has no plate 9",
      goodAnswers.copy(jobs = listOf(JobChoice(3, "Empty"))) to "plate 3 has nothing on it",
      goodAnswers.copy(jobs = listOf(JobChoice(1, "A"), JobChoice(1, "B"))) to "plate 1 is listed more than once",
      goodAnswers.copy(jobs = listOf(JobChoice(1, "Same"), JobChoice(2, "same "))) to "two jobs are both named 'same'",
      goodAnswers.copy(slots = goodAnswers.slots + SlotChoice(4, "Extra")) to "the file has no filament 4",
      goodAnswers.copy(slots = listOf(SlotChoice(1, "X"), SlotChoice(2, "x"), SlotChoice(3, "Insert"))) to "two slots are both named 'x'",
      goodAnswers.copy(slots = listOf(SlotChoice(1, ""), SlotChoice(2, "Logo"), SlotChoice(3, "Insert"))) to "every slot needs a name",
    )
    for ((answers, reason) in cases) {
      val response = client.confirm(draft, answers)
      assertEquals(HttpStatusCode.UnprocessableEntity, response.status, reason)
      assertEquals(reason, response.error())
    }
    assertEquals(0, graph.projects.list().size)
  }

  @Test
  fun `confirming an unknown draft is not found and a malformed body is a bad request`() = withDraft { _, draft ->
    val unknown = client.post("/api/v1/imports/nope/confirm") {
      contentType(ContentType.Application.Json)
      setBody(Json.encodeToString(ConfirmImport.serializer(), goodAnswers))
    }
    val malformed = client.post("/api/v1/imports/${draft.id}/confirm") {
      contentType(ContentType.Application.Json)
      setBody("{not json")
    }

    assertEquals(HttpStatusCode.NotFound, unknown.status)
    assertEquals(HttpStatusCode.BadRequest, malformed.status)
  }
}
