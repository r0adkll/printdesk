package app.printdesk.server

import app.printdesk.model.ApiError
import app.printdesk.model.Color
import app.printdesk.model.Colorway
import app.printdesk.model.ConfirmImport
import app.printdesk.model.ImportDraft
import app.printdesk.model.JobChoice
import app.printdesk.model.OptionKind
import app.printdesk.model.Project
import app.printdesk.model.ProjectOption
import app.printdesk.model.Resolution
import app.printdesk.model.ResolveRequest
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveColorway
import app.printdesk.model.SaveOptions
import app.printdesk.model.ShapeChoice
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
import kotlinx.serialization.json.Json

class OptionsApiTest {

  /** Two case plates that share slots (a body and a logo each) and one insert plate. */
  private val modelSettings = """
    <config>
      <object id="1"><metadata key="name" value="CartsCase"/><metadata key="extruder" value="1"/>
        <part id="10" subtype="normal_part"><metadata key="name" value="Body"/></part>
        <part id="11" subtype="normal_part"><metadata key="name" value="Logo"/><metadata key="extruder" value="2"/></part>
      </object>
      <object id="2"><metadata key="name" value="WinderCase"/><metadata key="extruder" value="1"/>
        <part id="20" subtype="normal_part"><metadata key="name" value="Body"/></part>
        <part id="21" subtype="normal_part"><metadata key="name" value="Logo"/><metadata key="extruder" value="2"/></part>
      </object>
      <object id="3"><metadata key="name" value="Insert"/><metadata key="extruder" value="3"/>
        <part id="30" subtype="normal_part"><metadata key="name" value="Insert"/></part>
      </object>
      <object id="4"><metadata key="name" value="Winder"/><metadata key="extruder" value="1"/>
        <part id="40" subtype="normal_part"><metadata key="name" value="Winder"/></part>
      </object>
      <plate><metadata key="plater_id" value="1"/><model_instance><metadata key="object_id" value="1"/></model_instance></plate>
      <plate><metadata key="plater_id" value="2"/><model_instance><metadata key="object_id" value="2"/></model_instance></plate>
      <plate><metadata key="plater_id" value="3"/><model_instance><metadata key="object_id" value="3"/></model_instance></plate>
      <plate><metadata key="plater_id" value="4"/><model_instance><metadata key="object_id" value="4"/></model_instance></plate>
    </config>
  """.trimIndent()

  private val upload = ZipIo.write(
    ThreeMfArchive(
      linkedMapOf(
        ThreeMfArchive.PROJECT_SETTINGS to """{"filament_settings_id":["a","b","c"],"filament_colour":["#000000","#8E9089","#F930F3"]}""".encodeToByteArray(),
        ThreeMfArchive.MODEL_SETTINGS to modelSettings.encodeToByteArray(),
      ),
    ),
  )

  private class Scene(val server: TestServer, val project: Project, val colors: Map<String, Color>) {
    val path get() = "/api/v1/projects/${project.id}"
    fun id(name: String) = colors.getValue(name).id

    fun caseColor(vararg allowed: String = arrayOf("Black", "Purple")) =
      ProjectOption("Case color", OptionKind.COLOR, slot = "Body", allowedColors = allowed.map(::id), defaultColor = id(allowed.first()))
    fun logoColor() =
      ProjectOption("Logo color", OptionKind.COLOR, slot = "Logo", allowedColors = listOf(id("Gray"), id("Gold")), defaultColor = id("Gray"))
    fun insertColor() =
      ProjectOption("Insert color", OptionKind.COLOR, slot = "Insert", allowedColors = listOf(id("Black"), id("Purple")), defaultColor = id("Black"))
    fun body() = ProjectOption(
      "Body", OptionKind.SHAPE,
      choices = listOf(ShapeChoice("Carts", listOf("Carts case")), ShapeChoice("Cable winder", listOf("Winder case", "Winder"))),
      defaultChoice = "Carts",
    )
    fun allOptions() = listOf(body(), caseColor(), logoColor(), insertColor())
  }

  private suspend fun <T> HttpResponse.read(serializer: KSerializer<T>): T = Json.decodeFromString(serializer, bodyAsText())
  private suspend fun HttpResponse.error() = read(ApiError.serializer()).error

  private suspend fun <T> TestServer.send(method: String, path: String, serializer: KSerializer<T>, body: T): HttpResponse {
    val text = Json.encodeToString(serializer, body)
    return if (method == "PUT") {
      client.put(path) { contentType(ContentType.Application.Json); setBody(text) }
    } else {
      client.post(path) { contentType(ContentType.Application.Json); setBody(text) }
    }
  }

  private suspend fun Scene.saveOptions(options: List<ProjectOption>) =
    server.send("PUT", "$path/options", SaveOptions.serializer(), SaveOptions(options))
  private suspend fun Scene.saveColorway(name: String, choices: Map<String, String>) =
    server.send("POST", "$path/colorways", SaveColorway.serializer(), SaveColorway(name, choices))
  private suspend fun Scene.resolve(request: ResolveRequest = ResolveRequest()) =
    server.send("POST", "$path/resolve", ResolveRequest.serializer(), request).read(Resolution.serializer())

  private fun scene(block: suspend Scene.() -> Unit) = withServer {
    val draft = client.post("/api/v1/imports?name=pocket.3mf") { setBody(upload) }.read(ImportDraft.serializer())
    val answers = ConfirmImport(
      "Pocket Case",
      listOf(SlotChoice(1, "Body"), SlotChoice(2, "Logo"), SlotChoice(3, "Insert")),
      listOf(JobChoice(1, "Carts case"), JobChoice(2, "Winder case"), JobChoice(3, "Inserts"), JobChoice(4, "Winder")),
    )
    val project = send("POST", "/api/v1/imports/${draft.id}/confirm", ConfirmImport.serializer(), answers).read(Project.serializer())
    val colors = listOf("Black" to "#1b1b1d", "Purple" to "#5E43B7", "Gray" to "#8E9089", "Gold" to "#C9A24A").associate { (name, hex) ->
      name to send("POST", "/api/v1/colors", SaveColor.serializer(), SaveColor(name, hex)).read(Color.serializer())
    }
    Scene(this, project, colors).block()
  }

  @Test
  fun `colors are stored with an upper-case hex and listed by name`() = scene {
    val listed = server.client.get("/api/v1/colors").read(kotlinx.serialization.builtins.ListSerializer(Color.serializer()))

    assertEquals(listOf("Black", "Gold", "Gray", "Purple"), listed.map { it.name })
    assertEquals("#1B1B1D", colors.getValue("Black").hex)
  }

  @Test
  fun `a color needs a name, a real hex value, and a name not already taken`() = scene {
    val cases = mapOf(
      SaveColor(" ", "#000000") to "a color needs a name",
      SaveColor("Teal", "teal") to "'teal' is not a color like #1B1B1D",
      SaveColor("Teal", "#12345") to "'#12345' is not a color like #1B1B1D",
      SaveColor("black", "#000000") to "there is already a color named 'black'",
    )
    for ((color, reason) in cases) {
      val response = server.send("POST", "/api/v1/colors", SaveColor.serializer(), color)
      assertEquals(HttpStatusCode.UnprocessableEntity, response.status, reason)
      assertEquals(reason, response.error())
    }
  }

  @Test
  fun `saved options come back on the project`() = scene {
    val response = saveOptions(allOptions())

    assertEquals(HttpStatusCode.OK, response.status)
    assertEquals(allOptions(), response.read(Project.serializer()).options)
    assertEquals(allOptions(), server.client.get(path).read(Project.serializer()).options)
  }

  @Test
  fun `options that do not fit the project are refused with the reason and nothing is saved`() = scene {
    val cases = mapOf(
      listOf(caseColor().copy(name = " ")) to "every option needs a name",
      listOf(caseColor(), logoColor().copy(name = "case COLOR")) to "two options are both named 'case color'",
      listOf(caseColor().copy(slot = null)) to "color option 'Case color' does not say which slot it fills",
      listOf(caseColor().copy(slot = "Lid")) to "option 'Case color' fills slot 'Lid', which this project does not have",
      listOf(caseColor().copy(allowedColors = emptyList())) to "option 'Case color' offers no colors",
      listOf(caseColor().copy(allowedColors = listOf(id("Black"), "nope"), defaultColor = id("Black"))) to "option 'Case color' offers a color that does not exist (nope)",
      listOf(caseColor().copy(defaultColor = null)) to "option 'Case color' needs a default color",
      listOf(caseColor().copy(defaultColor = id("Gold"))) to "option 'Case color' has a default that is not among its colors",
      listOf(caseColor(), logoColor().copy(slot = "Body")) to "two options both fill slot 'Body'",
      listOf(body().copy(choices = emptyList())) to "option 'Body' has no choices",
      listOf(body().copy(choices = listOf(ShapeChoice("Carts", listOf("Lid"))))) to "choice 'Carts' of 'Body' includes plate 'Lid', which this project does not have",
      listOf(body().copy(defaultChoice = "Slim")) to "option 'Body' has a default that is not among its choices",
      listOf(body(), body().copy(name = "Extras", choices = listOf(ShapeChoice("Winder", listOf("Winder"))), defaultChoice = "Winder"))
        to "plate 'Winder' is governed by two options: 'Body' and 'Extras'",
    )
    for ((options, reason) in cases) {
      val response = saveOptions(options)
      assertEquals(HttpStatusCode.UnprocessableEntity, response.status, reason)
      assertEquals(reason, response.error())
    }
    assertEquals(emptyList(), server.client.get(path).read(Project.serializer()).options)
  }

  @Test
  fun `with defaults, a shape choice picks its jobs and jobs outside any option always print`() = scene {
    saveOptions(allOptions())

    val resolution = resolve()

    assertEquals(listOf("Carts case", "Inserts"), resolution.jobs.map { it.name })
    assertEquals(listOf("Body" to "Black", "Logo" to "Gray", "Insert" to "Black"), resolution.slots.map { it.name to it.color?.name })
    assertEquals(emptyList(), resolution.problems)
    assertEquals(project.versions.single().id, resolution.versionId)
  }

  @Test
  fun `choices override defaults, one at a time`() = scene {
    saveOptions(allOptions())

    val resolution = resolve(ResolveRequest(choices = mapOf("Body" to "Cable winder", "Logo color" to id("Gold"))))

    assertEquals(listOf("Winder case", "Inserts", "Winder"), resolution.jobs.map { it.name })
    assertEquals(listOf("Body" to "Black", "Logo" to "Gold", "Insert" to "Black"), resolution.slots.map { it.name to it.color?.name })
  }

  @Test
  fun `a slot is only listed when an included job prints with it`() = scene {
    val insertsOptional = ProjectOption(
      "Inserts", OptionKind.SHAPE,
      choices = listOf(ShapeChoice("With", listOf("Inserts")), ShapeChoice("Without", emptyList())), defaultChoice = "With",
    )
    saveOptions(allOptions() + insertsOptional)

    val resolution = resolve(ResolveRequest(choices = mapOf("Inserts" to "Without")))

    assertEquals(listOf("Carts case"), resolution.jobs.map { it.name })
    assertEquals(listOf("Body", "Logo"), resolution.slots.map { it.name })
  }

  @Test
  fun `a used slot with no color option is reported as a problem, not hidden`() = scene {
    saveOptions(listOf(body(), caseColor()))

    val resolution = resolve()

    assertEquals(listOf("Black", null, null), resolution.slots.map { it.color?.name })
    assertEquals(
      listOf("slot 'Logo' has no color: choose the material it is printed in", "slot 'Insert' has no color: choose the material it is printed in"),
      resolution.problems,
    )
  }

  @Test
  fun `with no options at all every job prints and every slot needs a color`() = scene {
    val resolution = resolve()

    assertEquals(4, resolution.jobs.size)
    assertEquals(3, resolution.problems.size)
  }

  @Test
  fun `a choice the options do not offer is refused`() = scene {
    saveOptions(allOptions())
    val cases = mapOf(
      mapOf("Finish" to "Matte") to "there is no option named 'Finish'",
      mapOf("Body" to "Slim") to "'Body' has no choice 'Slim'",
      mapOf("Case color" to id("Gold")) to "'Case color' does not offer that color",
    )
    for ((choices, reason) in cases) {
      val response = server.send("POST", "$path/resolve", ResolveRequest.serializer(), ResolveRequest(choices = choices))
      assertEquals(HttpStatusCode.UnprocessableEntity, response.status, reason)
      assertEquals(reason, response.error())
    }
  }

  private fun Scene.voltChoices() = mapOf(
    "Body" to "Cable winder", "Case color" to id("Purple"), "Logo color" to id("Gold"), "Insert color" to id("Purple"),
  )

  @Test
  fun `a colorway saves a full set of choices and resolves to them`() = scene {
    saveOptions(allOptions())

    val created = saveColorway("Royal", voltChoices())
    val colorway = created.read(Colorway.serializer())
    val resolution = resolve(ResolveRequest(colorway = colorway.id))

    assertEquals(HttpStatusCode.Created, created.status)
    assertEquals(listOf(colorway), server.client.get(path).read(Project.serializer()).colorways)
    assertEquals(listOf("Winder case", "Inserts", "Winder"), resolution.jobs.map { it.name })
    assertEquals(listOf("Purple", "Gold", "Purple"), resolution.slots.map { it.color?.name })
  }

  @Test
  fun `choices sent with a colorway override just those options`() = scene {
    saveOptions(allOptions())
    val colorway = saveColorway("Royal", voltChoices()).read(Colorway.serializer())

    val resolution = resolve(ResolveRequest(colorway = colorway.id, choices = mapOf("Insert color" to id("Black"))))

    assertEquals(listOf("Purple", "Gold", "Black"), resolution.slots.map { it.color?.name })
  }

  @Test
  fun `a colorway must answer every option, with offered values, under a name not already used`() = scene {
    saveOptions(allOptions())
    saveColorway("Royal", voltChoices())
    val cases = mapOf(
      SaveColorway(" ", voltChoices()) to "a colorway needs a name",
      SaveColorway("royal", voltChoices()) to "this project already has a colorway named 'royal'",
      SaveColorway("Partial", voltChoices() - "Logo color") to "no choice was made for 'Logo color'",
      SaveColorway("Wrong", voltChoices() + ("Case color" to id("Gold"))) to "'Case color' does not offer that color",
    )
    for ((colorway, reason) in cases) {
      val response = server.send("POST", "$path/colorways", SaveColorway.serializer(), colorway)
      assertEquals(HttpStatusCode.UnprocessableEntity, response.status, reason)
      assertEquals(reason, response.error())
    }
    assertEquals(1, server.client.get(path).read(Project.serializer()).colorways.size)
  }

  @Test
  fun `a colorway can be renamed, changed and deleted`() = scene {
    saveOptions(allOptions())
    val colorway = saveColorway("Royal", voltChoices()).read(Colorway.serializer())

    val updated = server.send(
      "PUT", "$path/colorways/${colorway.id}", SaveColorway.serializer(),
      SaveColorway("Regal", voltChoices() + ("Body" to "Carts")),
    ).read(Colorway.serializer())
    assertEquals("Regal", updated.name)
    assertEquals("Carts", server.client.get(path).read(Project.serializer()).colorways.single().choices["Body"])

    assertEquals(HttpStatusCode.NoContent, server.client.delete("$path/colorways/${colorway.id}").status)
    assertEquals(HttpStatusCode.NotFound, server.client.delete("$path/colorways/${colorway.id}").status)
    assertEquals(emptyList(), server.client.get(path).read(Project.serializer()).colorways)
  }

  @Test
  fun `options cannot be changed in a way that breaks a saved colorway`() = scene {
    saveOptions(allOptions())
    saveColorway("Royal", voltChoices())

    val response = saveOptions(listOf(body(), caseColor("Black"), logoColor(), insertColor()))

    assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
    assertEquals("colorway 'Royal' would no longer work: 'Case color' does not offer that color", response.error())
    assertEquals(allOptions(), server.client.get(path).read(Project.serializer()).options)
  }

  @Test
  fun `options, colorways and resolving all answer not-found for an unknown project or colorway`() = scene {
    val missing = "/api/v1/projects/nope"

    assertEquals(HttpStatusCode.NotFound, server.send("PUT", "$missing/options", SaveOptions.serializer(), SaveOptions(emptyList())).status)
    assertEquals(HttpStatusCode.NotFound, server.send("POST", "$missing/colorways", SaveColorway.serializer(), SaveColorway("x", emptyMap())).status)
    assertEquals(HttpStatusCode.NotFound, server.send("POST", "$missing/resolve", ResolveRequest.serializer(), ResolveRequest()).status)
    assertEquals(HttpStatusCode.NotFound, server.send("PUT", "$path/colorways/nope", SaveColorway.serializer(), SaveColorway("x", emptyMap())).status)
    assertEquals(
      "this project has no such colorway",
      server.send("POST", "$path/resolve", ResolveRequest.serializer(), ResolveRequest(colorway = "nope")).error(),
    )
  }
}
