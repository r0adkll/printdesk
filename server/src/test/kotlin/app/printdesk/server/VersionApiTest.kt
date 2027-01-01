package app.printdesk.server

import app.printdesk.model.AddVersion
import app.printdesk.model.AddedVersion
import app.printdesk.model.ApiError
import app.printdesk.model.Color
import app.printdesk.model.Colorway
import app.printdesk.model.ConfirmImport
import app.printdesk.model.ImportDraft
import app.printdesk.model.JobChoice
import app.printdesk.model.OptionKind
import app.printdesk.model.Project
import app.printdesk.model.ProjectOption
import app.printdesk.model.Recipe
import app.printdesk.model.Resolution
import app.printdesk.model.ResolveRequest
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveColorway
import app.printdesk.model.SaveJobRecipes
import app.printdesk.model.SaveOptions
import app.printdesk.model.SaveRecipe
import app.printdesk.model.ShapeChoice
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
import kotlin.test.assertTrue
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

class VersionApiTest {

  /** [logoPart] lets the second file differ in geometry: a new part id for the redrawn logo. */
  private fun file(logoPart: String, extraPlate: Boolean = false): ByteArray {
    val model = """
      <config>
        <object id="1"><metadata key="name" value="Case"/><metadata key="extruder" value="1"/>
          <part id="10" subtype="normal_part"><metadata key="name" value="Body"/></part>
          <part id="$logoPart" subtype="normal_part"><metadata key="name" value="Logo"/><metadata key="extruder" value="2"/></part>
        </object>
        <object id="3"><metadata key="name" value="Insert"/><metadata key="extruder" value="3"/>
          <part id="30" subtype="normal_part"><metadata key="name" value="Insert"/></part>
        </object>
        <plate><metadata key="plater_id" value="1"/><model_instance><metadata key="object_id" value="1"/></model_instance></plate>
        <plate><metadata key="plater_id" value="2"/><model_instance><metadata key="object_id" value="3"/></model_instance></plate>
        ${if (extraPlate) """<plate><metadata key="plater_id" value="3"/><model_instance><metadata key="object_id" value="3"/></model_instance></plate>""" else ""}
      </config>
    """.trimIndent()
    return ZipIo.write(
      ThreeMfArchive(
        linkedMapOf(
          ThreeMfArchive.PROJECT_SETTINGS to """{"filament_settings_id":["a","b","c"],"filament_colour":["#000000","#8E9089","#F930F3"]}""".encodeToByteArray(),
          ThreeMfArchive.MODEL_SETTINGS to model.encodeToByteArray(),
        ),
      ),
    )
  }

  private val slots = listOf(SlotChoice(1, "Body"), SlotChoice(2, "Logo"), SlotChoice(3, "Insert"))
  private val jobs = listOf(JobChoice(1, "Case"), JobChoice(2, "Inserts"))

  private suspend fun <T> HttpResponse.read(serializer: KSerializer<T>): T = Json.decodeFromString(serializer, bodyAsText())
  private suspend fun <T> TestServer.post(path: String, serializer: KSerializer<T>, body: T) =
    client.post(path) { contentType(ContentType.Application.Json); setBody(Json.encodeToString(serializer, body)) }
  private suspend fun <T> TestServer.put(path: String, serializer: KSerializer<T>, body: T) =
    client.put(path) { contentType(ContentType.Application.Json); setBody(Json.encodeToString(serializer, body)) }
  private suspend fun TestServer.draft(bytes: ByteArray, name: String = "case.3mf") =
    client.post("/api/v1/imports?name=$name") { setBody(bytes) }.read(ImportDraft.serializer())

  private class Scene(val server: TestServer, val project: Project, val colorway: Colorway) {
    val path get() = "/api/v1/projects/${project.id}"
  }

  /** A project at version 1 with a color option per slot, an optional-inserts option, a colorway and recipes. */
  private fun scene(block: suspend Scene.() -> Unit) = withServer {
    val project = post("/api/v1/imports/${draft(file("11")).id}/confirm", ConfirmImport.serializer(), ConfirmImport("Case", slots, jobs)).read(Project.serializer())
    val path = "/api/v1/projects/${project.id}"
    val black = post("/api/v1/colors", SaveColor.serializer(), SaveColor("Black", "#000000")).read(Color.serializer())
    fun color(name: String, slot: String) = ProjectOption(name, OptionKind.COLOR, slot = slot, allowedColors = listOf(black.id), defaultColor = black.id)
    val options = listOf(
      color("Case color", "Body"), color("Logo color", "Logo"), color("Insert color", "Insert"),
      ProjectOption("Inserts", OptionKind.SHAPE, choices = listOf(ShapeChoice("With", listOf("Inserts")), ShapeChoice("Without", emptyList())), defaultChoice = "Without"),
    )
    put("$path/options", SaveOptions.serializer(), SaveOptions(options))
    val colorway = post(
      "$path/colorways", SaveColorway.serializer(),
      SaveColorway("All black", mapOf("Case color" to black.id, "Logo color" to black.id, "Insert color" to black.id, "Inserts" to "With")),
    ).read(Colorway.serializer())
    val recipe = post("/api/v1/recipes", SaveRecipe.serializer(), SaveRecipe("Case")).read(Recipe.serializer())
    put("$path/recipes", SaveJobRecipes.serializer(), SaveJobRecipes(mapOf("Case" to recipe.id, "Inserts" to recipe.id)))
    Scene(this, client.get(path).read(Project.serializer()), colorway).block()
  }

  private suspend fun Scene.add(bytes: ByteArray, slots: List<SlotChoice> = this@VersionApiTest.slots, jobs: List<JobChoice> = this@VersionApiTest.jobs) =
    server.post("$path/versions", AddVersion.serializer(), AddVersion(server.draft(bytes, "case-v2.3mf").id, slots, jobs))

  @Test
  fun `a draft confirmed into an existing project becomes its next version and the first is untouched`() = scene {
    val response = add(file("12"))
    val added = response.read(AddedVersion.serializer())
    val (first, second) = added.project.versions

    assertEquals(HttpStatusCode.Created, response.status)
    assertEquals(listOf(1, 2), added.project.versions.map { it.number })
    assertEquals(project.versions.single(), first)
    assertTrue(first.templateFile != second.templateFile)
    assertEquals("11", first.jobs[0].parts[1].partId)
    assertEquals("12", second.jobs[0].parts[1].partId)
    assertEquals(1, server.client.get("/api/v1/projects").read(kotlinx.serialization.builtins.ListSerializer(Project.serializer())).size)
  }

  @Test
  fun `keeping the slot and job names carries options, colorways and recipes over with nothing to fix`() = scene {
    val added = add(file("12")).read(AddedVersion.serializer())

    val resolution = server.post("$path/resolve", ResolveRequest.serializer(), ResolveRequest(colorway = colorway.id)).read(Resolution.serializer())

    assertEquals(emptyList(), added.toFix)
    assertEquals(project.options, added.project.options)
    assertEquals(project.versions.single().jobs.map { it.name }, resolution.jobs.map { it.name })
    assertEquals(added.project.versions.last().id, resolution.versionId)
    assertEquals(emptyList(), resolution.problems)
    assertEquals(listOf("Case", "Case"), resolution.jobs.map { it.recipe })
  }

  @Test
  fun `renamed or new slots and jobs are listed as things to fix, including ones only a non-default choice touches`() = scene {
    val added = add(
      file("12", extraPlate = true),
      slots = listOf(SlotChoice(1, "Body"), SlotChoice(2, "Emblem"), SlotChoice(3, "Insert")),
      jobs = listOf(JobChoice(1, "Case"), JobChoice(2, "TPU inserts"), JobChoice(3, "Spare inserts")),
    ).read(AddedVersion.serializer())

    assertEquals(
      listOf(
        "option 'Logo color' fills slot 'Logo', which this version does not have",
        "'Inserts: With' includes plate 'Inserts', which this version does not have",
        "slot 'Emblem' has no material",
        "a recipe is assigned to plate 'Inserts', which this version does not have",
        "plate 'TPU inserts' has no recipe",
        "plate 'Spare inserts' has no recipe",
      ),
      added.toFix,
    )
  }

  @Test
  fun `after a version that renames things, options can be saved to fit the new names`() = scene {
    val added = add(file("12"), slots = listOf(SlotChoice(1, "Body"), SlotChoice(2, "Emblem"), SlotChoice(3, "Insert"))).read(AddedVersion.serializer())
    val fixed = added.project.options.map { if (it.slot == "Logo") it.copy(slot = "Emblem") else it }

    val saved = server.put("$path/options", SaveOptions.serializer(), SaveOptions(fixed))

    assertEquals(HttpStatusCode.OK, saved.status)
    assertEquals(emptyList(), graph().options.audit(saved.read(Project.serializer())))
  }

  private fun Scene.graph() = server.graph

  @Test
  fun `answers are checked against the new file, and a draft is used once`() = scene {
    val missingSlot = add(file("12"), slots = listOf(SlotChoice(1, "Body"), SlotChoice(3, "Insert")))
    val noJobs = add(file("12"), jobs = emptyList())
    val draft = server.draft(file("13"))
    val first = server.post("$path/versions", AddVersion.serializer(), AddVersion(draft.id, slots, jobs))
    val again = server.post("$path/versions", AddVersion.serializer(), AddVersion(draft.id, slots, jobs))

    assertEquals("plate 1 prints with filament 2, which has no slot name", missingSlot.read(ApiError.serializer()).error)
    assertEquals("choose at least one plate to keep", noJobs.read(ApiError.serializer()).error)
    assertEquals(HttpStatusCode.Created, first.status)
    assertEquals(HttpStatusCode.Conflict, again.status)
    assertEquals(2, server.client.get(path).read(Project.serializer()).versions.size)
  }

  @Test
  fun `an unknown project or draft is not found`() = scene {
    val draft = server.draft(file("12"))

    assertEquals(HttpStatusCode.NotFound, server.post("/api/v1/projects/nope/versions", AddVersion.serializer(), AddVersion(draft.id, slots, jobs)).status)
    assertEquals(HttpStatusCode.NotFound, server.post("$path/versions", AddVersion.serializer(), AddVersion("nope", slots, jobs)).status)
  }
}
