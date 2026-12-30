package app.printdesk.server

import app.printdesk.model.ApiError
import app.printdesk.model.Color
import app.printdesk.model.ConfirmImport
import app.printdesk.model.ImportDraft
import app.printdesk.model.JobChoice
import app.printdesk.model.Material
import app.printdesk.model.OptionKind
import app.printdesk.model.Project
import app.printdesk.model.ProjectOption
import app.printdesk.model.Resolution
import app.printdesk.model.ResolveRequest
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveColorway
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SaveOptions
import app.printdesk.model.SlotChoice
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.ZipIo
import io.ktor.client.request.delete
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
import kotlinx.serialization.json.Json

/** A slot is printed in materials, and offers their colors (D76). */
class SlotMaterialsApiTest {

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

  /** A project with one slot, Body, and two materials: PLA with Black and White, TPU with none yet. */
  private class Shop(val server: TestServer, val project: Project, val pla: Material, val tpu: Material, val black: Color, val white: Color)

  private fun shop(block: suspend Shop.() -> Unit) = withServer {
    val draft = client.post("/api/v1/imports?name=case.3mf") { setBody(upload) }.read(ImportDraft.serializer())
    val project = post("/imports/${draft.id}/confirm", ConfirmImport.serializer(), ConfirmImport("Pocket Case", listOf(SlotChoice(1, "Body")), listOf(JobChoice(1, "Case")))).read(Project.serializer())
    val pla = post("/materials", SaveMaterial.serializer(), SaveMaterial("PLA", "PLA")).read(Material.serializer())
    val tpu = post("/materials", SaveMaterial.serializer(), SaveMaterial("TPU", "TPU")).read(Material.serializer())
    val black = post("/colors", SaveColor.serializer(), SaveColor("Black", "#000000", pla.id)).read(Color.serializer())
    val white = post("/colors", SaveColor.serializer(), SaveColor("White", "#FFFFFF", pla.id)).read(Color.serializer())
    Shop(this, project, pla, tpu, black, white).block()
  }

  private fun Shop.body(materials: List<Material> = listOf(pla), default: Color = black, excluded: List<Color> = emptyList(), allowed: List<Color> = emptyList()) =
    ProjectOption("Body color", OptionKind.COLOR, slot = "Body", materials = materials.map { it.id }, excludedColors = excluded.map { it.id }, allowedColors = allowed.map { it.id }, defaultColor = default.id)
  private suspend fun Shop.save(vararg options: ProjectOption) = server.put("/projects/${project.id}/options", SaveOptions.serializer(), SaveOptions(options.toList()))
  private suspend fun Shop.colorway(name: String, color: Color) = server.post("/projects/${project.id}/colorways", SaveColorway.serializer(), SaveColorway(name, mapOf("Body color" to color.id)))
  private suspend fun Shop.color(name: String, material: Material?) = server.post("/colors", SaveColor.serializer(), SaveColor(name, "#123456", material?.id)).read(Color.serializer())

  @Test
  fun `a slot printed in a material offers every color of it, and ones added to it later`() = shop {
    assertEquals(HttpStatusCode.OK, save(body()).status)
    assertEquals(HttpStatusCode.Created, colorway("Ghost", white).status)

    // A color added afterwards needs no change to the project to be chosen.
    val red = color("Red", pla)
    assertEquals(HttpStatusCode.Created, colorway("Signal", red).status)

    // The default fills the slot when a run does not choose.
    val resolved = server.post("/projects/${project.id}/resolve", ResolveRequest.serializer(), ResolveRequest()).read(Resolution.serializer())
    assertEquals(black, resolved.slots.single().color)
  }

  @Test
  fun `a color of another material, or one left out, is not offered`() = shop {
    val pink = color("Pink", tpu)
    save(body(excluded = listOf(white)))

    for (color in listOf(pink, white)) {
      val refused = colorway("Nope ${color.name}", color)
      assertEquals(HttpStatusCode.UnprocessableEntity, refused.status)
      assertEquals("'Body color' does not offer that color", refused.error())
    }
    // Both materials, nothing left out: both are offered.
    save(body(materials = listOf(pla, tpu)))
    assertEquals(HttpStatusCode.Created, colorway("Pink one", pink).status)
    assertEquals(HttpStatusCode.Created, colorway("White one", white).status)
  }

  @Test
  fun `a slot's materials must exist and offer something, and its default must be among what they offer`() = shop {
    val pink = color("Pink", tpu)
    val cases = listOf(
      body(materials = emptyList()) to "option 'Body color' offers no colors",
      body().copy(materials = listOf("nope")) to "option 'Body color' is printed in a material that does not exist (nope)",
      body().copy(materials = listOf(pla.id, pla.id)) to "option 'Body color' lists a material twice",
      body(excluded = listOf(black, white)) to "option 'Body color' offers no colors: its materials have none, or every one is left out",
      body(default = pink) to "option 'Body color' has a default that is not among its colors",
      body(excluded = listOf(black)) to "option 'Body color' has a default that is not among its colors",
    )
    for ((option, reason) in cases) {
      val refused = save(option)
      assertEquals(HttpStatusCode.UnprocessableEntity, refused.status, reason)
      assertEquals(reason, refused.error())
    }
  }

  @Test
  fun `leaving out a color a colorway uses is refused, naming the colorway`() = shop {
    save(body())
    colorway("Ghost", white)

    val refused = save(body(excluded = listOf(white)))

    assertEquals(HttpStatusCode.UnprocessableEntity, refused.status)
    assertEquals("colorway 'Ghost' would no longer work: 'Body color' does not offer that color", refused.error())
  }

  @Test
  fun `a color still needed cannot be deleted or moved, and one nothing needs can`() = shop {
    val red = color("Red", pla)
    save(body())
    colorway("Ghost", white)

    val default = server.client.delete("/api/v1/colors/${black.id}")
    assertEquals(HttpStatusCode.Conflict, default.status)
    assertEquals("'Black' is the default of 'Body color' in Pocket Case; choose another default first", default.error())
    assertEquals("'White' is used by colorway 'Ghost' in Pocket Case", server.client.delete("/api/v1/colors/${white.id}").error())

    val moved = server.put("/colors/${white.id}", SaveColor.serializer(), SaveColor("White", "#FFFFFF", tpu.id))
    assertEquals(HttpStatusCode.Conflict, moved.status)
    assertEquals("'White' cannot change material: is used by colorway 'Ghost' in Pocket Case", moved.error())
    // Renaming or reshading it is still fine.
    assertEquals(HttpStatusCode.OK, server.put("/colors/${white.id}", SaveColor.serializer(), SaveColor("Snow", "#FAFAFA", pla.id)).status)

    // Red is merely offered; nothing chose it.
    assertEquals(HttpStatusCode.NoContent, server.client.delete("/api/v1/colors/${red.id}").status)
  }

  @Test
  fun `a material a slot is printed in cannot be deleted`() = shop {
    save(body(materials = listOf(pla, tpu)))

    val refused = server.client.delete("/api/v1/materials/${tpu.id}")

    assertEquals(HttpStatusCode.Conflict, refused.status)
    assertEquals("slot 'Body' of Pocket Case is printed in 'TPU'; take it off that slot first", refused.error())
    save(body())
    assertEquals(HttpStatusCode.NoContent, server.client.delete("/api/v1/materials/${tpu.id}").status)
  }

  @Test
  fun `colors named one by one, as before, are offered beside the materials' own`() = shop {
    val loose = color("Glow", null)
    assertEquals(HttpStatusCode.OK, save(body(materials = emptyList(), default = loose, allowed = listOf(loose))).status)
    assertEquals(HttpStatusCode.OK, save(body(allowed = listOf(loose))).status)

    assertEquals(HttpStatusCode.Created, colorway("Glowing", loose).status)
    assertEquals(HttpStatusCode.Created, colorway("Plain", white).status)
    assertEquals(HttpStatusCode.Created, colorway("Third", black).status)
  }
}
