package app.printdesk.server

import app.printdesk.model.ApiError
import app.printdesk.model.Color
import app.printdesk.model.Colorway
import app.printdesk.model.ConfirmImport
import app.printdesk.model.ImportDraft
import app.printdesk.model.JobChoice
import app.printdesk.model.Material
import app.printdesk.model.OptionKind
import app.printdesk.model.PresetKind
import app.printdesk.model.Printer
import app.printdesk.model.Project
import app.printdesk.model.ProjectOption
import app.printdesk.model.Recipe
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveColorway
import app.printdesk.model.SaveJobRecipes
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SaveOptions
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrinter
import app.printdesk.model.SaveRecipe
import app.printdesk.model.SavedPreset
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class DeleteApiTest {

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
  private suspend fun HttpResponse.error() = read(ApiError.serializer()).error
  private suspend fun <T> TestServer.post(path: String, serializer: KSerializer<T>, body: T) =
    client.post("/api/v1$path") { contentType(ContentType.Application.Json); setBody(Json.encodeToString(serializer, body)) }
  private suspend fun <T> TestServer.put(path: String, serializer: KSerializer<T>, body: T) =
    client.put("/api/v1$path") { contentType(ContentType.Application.Json); setBody(Json.encodeToString(serializer, body)) }
  private suspend fun TestServer.delete(path: String) = client.delete("/api/v1$path")
  private suspend fun <T> TestServer.list(path: String, serializer: KSerializer<T>) = client.get("/api/v1$path").read(ListSerializer(serializer))

  private suspend fun TestServer.project(): Project {
    val draft = client.post("/api/v1/imports?name=case.3mf") { setBody(upload) }.read(ImportDraft.serializer())
    return post("/imports/${draft.id}/confirm", ConfirmImport.serializer(), ConfirmImport("Pocket Case", listOf(SlotChoice(1, "Body")), listOf(JobChoice(1, "Case")))).read(Project.serializer())
  }
  private suspend fun TestServer.color(name: String, material: String? = null) =
    post("/colors", SaveColor.serializer(), SaveColor(name, "#000000", material)).read(Color.serializer())
  private suspend fun TestServer.preset(kind: PresetKind, name: String) =
    post("/presets", SavePreset.serializer(), SavePreset(kind, name, "bambu", "x", JsonObject(emptyMap()), JsonObject(mapOf("a" to JsonPrimitive("b"))))).read(SavedPreset.serializer()).preset

  @Test
  fun `a color nothing uses is deleted, and deleting it again is not found`() = withServer {
    val color = color("Black")

    assertEquals(HttpStatusCode.NoContent, delete("/colors/${color.id}").status)
    assertEquals(emptyList(), list("/colors", Color.serializer()))
    assertEquals(HttpStatusCode.NotFound, delete("/colors/${color.id}").status)
  }

  @Test
  fun `a color an option offers or a colorway uses cannot be deleted until it is let go`() = withServer {
    val project = project()
    val black = color("Black")
    val gold = color("Gold")
    val option = ProjectOption("Case color", OptionKind.COLOR, slot = "Body", allowedColors = listOf(black.id, gold.id), defaultColor = black.id)
    put("/projects/${project.id}/options", SaveOptions.serializer(), SaveOptions(listOf(option)))
    val colorway = post("/projects/${project.id}/colorways", SaveColorway.serializer(), SaveColorway("Midas", mapOf("Case color" to gold.id))).read(Colorway.serializer())

    val refused = delete("/colors/${gold.id}")
    assertEquals(HttpStatusCode.Conflict, refused.status)
    assertEquals("'Gold' is offered by 'Case color' in Pocket Case; take it out of that option first", refused.error())
    assertEquals(2, list("/colors", Color.serializer()).size)

    delete("/projects/${project.id}/colorways/${colorway.id}")
    put("/projects/${project.id}/options", SaveOptions.serializer(), SaveOptions(listOf(option.copy(allowedColors = listOf(black.id)))))
    assertEquals(HttpStatusCode.NoContent, delete("/colors/${gold.id}").status)
    assertEquals(listOf("Black"), list("/colors", Color.serializer()).map { it.name })
  }

  @Test
  fun `a material a color is made of cannot be deleted until the color is given another`() = withServer {
    val pla = post("/materials", SaveMaterial.serializer(), SaveMaterial("PLA", "PLA")).read(Material.serializer())
    val black = color("Black", pla.id)

    val refused = delete("/materials/${pla.id}")
    assertEquals(HttpStatusCode.Conflict, refused.status)
    assertEquals("color 'Black' is made of 'PLA'; give it another material first", refused.error())

    put("/colors/${black.id}", SaveColor.serializer(), SaveColor("Black", "#000000", null))
    assertEquals(HttpStatusCode.NoContent, delete("/materials/${pla.id}").status)
    assertEquals(HttpStatusCode.NotFound, delete("/materials/${pla.id}").status)
  }

  @Test
  fun `deleting a project takes its options, colorways and recipe choices, and frees what it was using`() = withServer {
    val project = project()
    val other = run {
      val draft = client.post("/api/v1/imports?name=other.3mf") { setBody(upload) }.read(ImportDraft.serializer())
      post("/imports/${draft.id}/confirm", ConfirmImport.serializer(), ConfirmImport("Other Case", listOf(SlotChoice(1, "Body")), listOf(JobChoice(1, "Case")))).read(Project.serializer())
    }
    val black = color("Black")
    val recipe = post("/recipes", SaveRecipe.serializer(), SaveRecipe("Case")).read(Recipe.serializer())
    put("/projects/${project.id}/options", SaveOptions.serializer(), SaveOptions(listOf(ProjectOption("Body color", OptionKind.COLOR, slot = "Body", allowedColors = listOf(black.id), defaultColor = black.id))))
    post("/projects/${project.id}/colorways", SaveColorway.serializer(), SaveColorway("Stealth", mapOf("Body color" to black.id)))
    put("/projects/${project.id}/recipes", SaveJobRecipes.serializer(), SaveJobRecipes(mapOf("Case" to recipe.id)))
    assertEquals(HttpStatusCode.Conflict, delete("/colors/${black.id}").status)

    assertEquals(HttpStatusCode.NoContent, delete("/projects/${project.id}").status)

    assertEquals(listOf("Other Case"), list("/projects", Project.serializer()).map { it.name })
    assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/projects/${project.id}").status)
    assertEquals(HttpStatusCode.NotFound, delete("/projects/${project.id}").status)
    // The other project, made from the same file, still has its geometry.
    assertEquals(HttpStatusCode.OK, client.get("/api/v1/files/${other.versions.single().templateFile}").status)
    // What only the deleted project used can now go.
    assertEquals(HttpStatusCode.NoContent, delete("/colors/${black.id}").status)
    assertEquals(HttpStatusCode.NoContent, delete("/recipes/${recipe.id}").status)
  }

  @Test
  fun `a recipe a job prints with cannot be deleted until the job is given another`() = withServer {
    val project = project()
    val recipe = post("/recipes", SaveRecipe.serializer(), SaveRecipe("Case")).read(Recipe.serializer())
    put("/projects/${project.id}/recipes", SaveJobRecipes.serializer(), SaveJobRecipes(mapOf("Case" to recipe.id)))

    val refused = delete("/recipes/${recipe.id}")
    assertEquals(HttpStatusCode.Conflict, refused.status)
    assertEquals("plate 'Case' of Pocket Case prints with 'Case'; give it another recipe first", refused.error())

    put("/projects/${project.id}/recipes", SaveJobRecipes.serializer(), SaveJobRecipes(emptyMap()))
    assertEquals(HttpStatusCode.NoContent, delete("/recipes/${recipe.id}").status)
    assertEquals(emptyList(), list("/recipes", Recipe.serializer()))
  }

  @Test
  fun `deleting a printer takes its preset assignments with it and leaves everything else`() = withServer {
    val machine = preset(PresetKind.MACHINE, "P2S 0.4")
    val filament = preset(PresetKind.FILAMENT, "PLA tuned")
    val process = preset(PresetKind.PROCESS, "Case 0.20")
    val p2s = post("/printers", SavePrinter.serializer(), SavePrinter("P2S", "P2S", machine.id)).read(Printer.serializer())
    val p1s = post("/printers", SavePrinter.serializer(), SavePrinter("P1S", "P1S", machine.id)).read(Printer.serializer())
    post("/materials", SaveMaterial.serializer(), SaveMaterial("PLA", "PLA", mapOf(p2s.id to filament.id, p1s.id to filament.id)))
    post("/recipes", SaveRecipe.serializer(), SaveRecipe("Case", mapOf(p2s.id to process.id, p1s.id to process.id)))

    assertEquals(HttpStatusCode.NoContent, delete("/printers/${p2s.id}").status)

    assertEquals(listOf("P1S"), list("/printers", Printer.serializer()).map { it.name })
    assertEquals(mapOf(p1s.id to filament.id), list("/materials", Material.serializer()).single().presets)
    assertEquals(mapOf(p1s.id to process.id), list("/recipes", Recipe.serializer()).single().presets)
    assertEquals(HttpStatusCode.NotFound, delete("/printers/${p2s.id}").status)
  }
}
