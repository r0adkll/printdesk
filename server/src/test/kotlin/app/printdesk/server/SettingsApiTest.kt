package app.printdesk.server

import app.printdesk.model.ApiError
import app.printdesk.model.Color
import app.printdesk.model.ConfirmImport
import app.printdesk.model.ImportDraft
import app.printdesk.model.JobChoice
import app.printdesk.model.Material
import app.printdesk.model.OptionKind
import app.printdesk.model.Preset
import app.printdesk.model.PresetKind
import app.printdesk.model.PresetVersion
import app.printdesk.model.Printer
import app.printdesk.model.Project
import app.printdesk.model.ProjectOption
import app.printdesk.model.Recipe
import app.printdesk.model.Resolution
import app.printdesk.model.ResolveRequest
import app.printdesk.model.SaveColor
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put

class SettingsApiTest {

  /** A case plate printing in Body and Logo, and an insert plate printing in Insert. */
  private val modelSettings = """
    <config>
      <object id="1"><metadata key="name" value="Case"/><metadata key="extruder" value="1"/>
        <part id="10" subtype="normal_part"><metadata key="name" value="Body"/></part>
        <part id="11" subtype="normal_part"><metadata key="name" value="Logo"/><metadata key="extruder" value="2"/></part>
      </object>
      <object id="3"><metadata key="name" value="Insert"/><metadata key="extruder" value="3"/>
        <part id="30" subtype="normal_part"><metadata key="name" value="Insert"/></part>
      </object>
      <plate><metadata key="plater_id" value="1"/><model_instance><metadata key="object_id" value="1"/></model_instance></plate>
      <plate><metadata key="plater_id" value="2"/><model_instance><metadata key="object_id" value="3"/></model_instance></plate>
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

  private suspend fun <T> HttpResponse.read(serializer: KSerializer<T>): T = Json.decodeFromString(serializer, bodyAsText())
  private suspend fun HttpResponse.error() = read(ApiError.serializer()).error

  private suspend fun <T> TestServer.post(path: String, serializer: KSerializer<T>, body: T) =
    client.post(path) { contentType(ContentType.Application.Json); setBody(Json.encodeToString(serializer, body)) }
  private suspend fun <T> TestServer.put(path: String, serializer: KSerializer<T>, body: T) =
    client.put(path) { contentType(ContentType.Application.Json); setBody(Json.encodeToString(serializer, body)) }

  private fun doc(vararg pairs: Pair<String, String>): JsonObject = buildJsonObject { pairs.forEach { (k, v) -> put(k, v) } }

  private fun savePreset(kind: PresetKind, name: String, vararg flat: Pair<String, String> = arrayOf("layer_height" to "0.2")) =
    SavePreset(kind, name, "bambu", "2.9.2", doc("inherits" to "base"), doc(*flat))

  private suspend fun TestServer.preset(kind: PresetKind, name: String) =
    post("/api/v1/presets", SavePreset.serializer(), savePreset(kind, name)).read(SavedPreset.serializer()).preset
  private suspend fun TestServer.printer(name: String, model: String, machine: Preset?) =
    post("/api/v1/printers", SavePrinter.serializer(), SavePrinter(name, model, machine?.id)).read(Printer.serializer())

  // Presets

  @Test
  fun `a preset pulled from a slicer is stored as version one with both of its documents`() = withServer {
    val response = post("/api/v1/presets", SavePreset.serializer(), savePreset(PresetKind.PROCESS, "0.20mm Case"))
    val saved = response.read(SavedPreset.serializer())
    val version = client.get("/api/v1/presets/${saved.preset.id}/versions/1").read(PresetVersion.serializer())

    assertEquals(HttpStatusCode.Created, response.status)
    assertTrue(saved.newVersion)
    assertEquals(1, saved.preset.latestVersion)
    assertEquals("2.9.2", saved.preset.systemBase)
    assertEquals(doc("inherits" to "base"), version.document)
    assertEquals(doc("layer_height" to "0.2"), version.flattened)
  }

  @Test
  fun `pulling the same settings again adds nothing, and changed settings add a version without losing the old one`() = withServer {
    val first = post("/api/v1/presets", SavePreset.serializer(), savePreset(PresetKind.PROCESS, "Case")).read(SavedPreset.serializer())

    val again = post("/api/v1/presets", SavePreset.serializer(), savePreset(PresetKind.PROCESS, "Case"))
    assertEquals(HttpStatusCode.OK, again.status)
    assertFalse(again.read(SavedPreset.serializer()).newVersion)

    val changed = post("/api/v1/presets", SavePreset.serializer(), savePreset(PresetKind.PROCESS, "Case", "layer_height" to "0.16"))
      .read(SavedPreset.serializer())
    assertEquals(first.preset.id, changed.preset.id)
    assertEquals(2, changed.preset.latestVersion)
    assertEquals(JsonPrimitive("0.2"), client.get("/api/v1/presets/${first.preset.id}/versions/1").read(PresetVersion.serializer()).flattened["layer_height"])
    assertEquals(JsonPrimitive("0.16"), client.get("/api/v1/presets/${first.preset.id}/versions/2").read(PresetVersion.serializer()).flattened["layer_height"])
    assertEquals(1, client.get("/api/v1/presets").read(ListSerializer(Preset.serializer())).size)
  }

  @Test
  fun `a preset says which printers it is for, and a machine preset which names it answers to`() = withServer {
    suspend fun save(kind: PresetKind, name: String, flattened: JsonObject) =
      post("/api/v1/presets", SavePreset.serializer(), SavePreset(kind, name, "bambu", "2.9.2", doc("inherits" to "base"), flattened)).read(SavedPreset.serializer()).preset

    val machine = save(PresetKind.MACHINE, "P1S - no AMS", buildJsonObject { put("inherits", "Bambu Lab P1S 0.4 nozzle"); put("compatible_printers", "ignored for machines") })
    val tpu = save(PresetKind.FILAMENT, "TPU", buildJsonObject { put("compatible_printers", buildJsonArray { add("Bambu Lab P1S 0.4 nozzle"); add("Bambu Lab X1C 0.4 nozzle"); add("") }) })
    val anywhere = save(PresetKind.PROCESS, "Draft", buildJsonObject { put("layer_height", "0.28") })

    assertEquals(listOf("P1S - no AMS", "Bambu Lab P1S 0.4 nozzle"), machine.answersTo)
    assertEquals(emptyList(), machine.compatiblePrinters)
    assertEquals(listOf("Bambu Lab P1S 0.4 nozzle", "Bambu Lab X1C 0.4 nozzle"), tpu.compatiblePrinters)
    assertEquals(emptyList(), tpu.answersTo)
    assertEquals(emptyList(), anywhere.compatiblePrinters)
    // The list says the same as the save did.
    assertEquals(setOf(machine, tpu, anywhere), client.get("/api/v1/presets").read(ListSerializer(Preset.serializer())).toSet())
  }

  @Test
  fun `the same name under another kind is a different preset, and unknown versions are not found`() = withServer {
    val process = preset(PresetKind.PROCESS, "Shared name")
    val filament = preset(PresetKind.FILAMENT, "Shared name")

    assertTrue(process.id != filament.id)
    assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/presets/${process.id}/versions/2").status)
    assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/presets/nope/versions/1").status)
  }

  @Test
  fun `a preset without a name, flavor, slicer version or settings is refused`() = withServer {
    val good = savePreset(PresetKind.PROCESS, "Case")
    val cases = mapOf(
      good.copy(name = " ") to "a preset needs a name",
      good.copy(flavor = "") to "a preset needs a slicer flavor, such as 'bambu'",
      good.copy(systemBase = "") to "a preset needs the slicer version it was flattened against",
      good.copy(flattened = JsonObject(emptyMap())) to "a preset needs its flattened settings",
    )
    for ((preset, reason) in cases) {
      val response = post("/api/v1/presets", SavePreset.serializer(), preset)
      assertEquals(HttpStatusCode.UnprocessableEntity, response.status, reason)
      assertEquals(reason, response.error())
    }
  }

  // Printers, materials, recipes

  @Test
  fun `printers, materials and recipes are created, listed and changed`() = withServer {
    val machine = preset(PresetKind.MACHINE, "P1S 0.4")
    val pla = preset(PresetKind.FILAMENT, "PLA tuned")
    val process = preset(PresetKind.PROCESS, "Case")
    val p1s = printer("P1S", "Bambu Lab P1S", machine)

    val material = post("/api/v1/materials", SaveMaterial.serializer(), SaveMaterial("Matte PLA", "PLA", mapOf(p1s.id to pla.id))).read(Material.serializer())
    val recipe = post("/api/v1/recipes", SaveRecipe.serializer(), SaveRecipe("Case 0.20", mapOf(p1s.id to process.id))).read(Recipe.serializer())
    val renamed = put("/api/v1/materials/${material.id}", SaveMaterial.serializer(), SaveMaterial("Matte PLA+", "PLA")).read(Material.serializer())

    assertEquals(mapOf(p1s.id to pla.id), material.presets)
    assertEquals(mapOf(p1s.id to process.id), recipe.presets)
    assertEquals(Material(material.id, "Matte PLA+", "PLA"), renamed)
    assertEquals(listOf(renamed), client.get("/api/v1/materials").read(ListSerializer(Material.serializer())))
    assertEquals(listOf(recipe), client.get("/api/v1/recipes").read(ListSerializer(Recipe.serializer())))
    assertEquals(listOf(p1s), client.get("/api/v1/printers").read(ListSerializer(Printer.serializer())))
    assertEquals(HttpStatusCode.NotFound, put("/api/v1/materials/nope", SaveMaterial.serializer(), SaveMaterial("x", "PLA")).status)
    assertEquals(HttpStatusCode.NotFound, put("/api/v1/recipes/nope", SaveRecipe.serializer(), SaveRecipe("x")).status)
    assertEquals(HttpStatusCode.NotFound, put("/api/v1/printers/nope", SavePrinter.serializer(), SavePrinter("x", "y")).status)
  }

  @Test
  fun `a preset of the wrong kind cannot be assigned, and names must be unique`() = withServer {
    val machine = preset(PresetKind.MACHINE, "P1S 0.4")
    val pla = preset(PresetKind.FILAMENT, "PLA tuned")
    val p1s = printer("P1S", "Bambu Lab P1S", machine)
    post("/api/v1/materials", SaveMaterial.serializer(), SaveMaterial("Matte PLA", "PLA"))

    suspend fun refused(response: HttpResponse, reason: String) {
      assertEquals(HttpStatusCode.UnprocessableEntity, response.status, reason)
      assertEquals(reason, response.error())
    }
    refused(post("/api/v1/printers", SavePrinter.serializer(), SavePrinter("X1C", "X1C", pla.id)), "printer 'X1C' needs a machine preset, but 'PLA tuned' is a filament preset")
    refused(post("/api/v1/printers", SavePrinter.serializer(), SavePrinter("p1s", "P1S")), "there is already a printer named 'p1s'")
    refused(post("/api/v1/printers", SavePrinter.serializer(), SavePrinter("X1C", " ")), "a printer needs a model")
    refused(post("/api/v1/materials", SaveMaterial.serializer(), SaveMaterial("TPU", "TPU", mapOf(p1s.id to machine.id))), "material 'TPU' on P1S needs a filament preset, but 'P1S 0.4' is a machine preset")
    refused(post("/api/v1/materials", SaveMaterial.serializer(), SaveMaterial("TPU", "TPU", mapOf("nope" to pla.id))), "material 'TPU' has a preset for a printer that does not exist")
    refused(post("/api/v1/materials", SaveMaterial.serializer(), SaveMaterial("matte pla", "PLA")), "there is already a material named 'matte pla'")
    refused(post("/api/v1/materials", SaveMaterial.serializer(), SaveMaterial("TPU", "")), "a material needs a type, such as PLA")
    refused(post("/api/v1/recipes", SaveRecipe.serializer(), SaveRecipe("Case", mapOf(p1s.id to pla.id))), "recipe 'Case' on P1S needs a process preset, but 'PLA tuned' is a filament preset")
    refused(post("/api/v1/recipes", SaveRecipe.serializer(), SaveRecipe("Case", mapOf(p1s.id to "nope"))), "recipe 'Case' on P1S names a preset that does not exist")
    refused(post("/api/v1/colors", SaveColor.serializer(), SaveColor("Black", "#000000", "nope")), "color 'Black' names a material that does not exist")
  }

  // Resolution down to presets

  private class Shop(
    val server: TestServer, val project: Project,
    val p1s: Printer, val x1c: Printer,
    val pla: Material, val tpu: Material,
    val caseRecipe: Recipe, val insertRecipe: Recipe,
    val black: Color, val gray: Color, val pink: Color,
  ) {
    val path get() = "/api/v1/projects/${project.id}"
  }

  /**
   * Two printers. PLA has a profile on both; TPU only on the P1S. The case recipe covers both
   * printers; the insert recipe only the P1S. X1C sorts after P1S.
   */
  private fun shop(block: suspend Shop.() -> Unit) = withServer {
    val draft = client.post("/api/v1/imports?name=case.3mf") { setBody(upload) }.read(ImportDraft.serializer())
    val project = post(
      "/api/v1/imports/${draft.id}/confirm", ConfirmImport.serializer(),
      ConfirmImport("Case", listOf(SlotChoice(1, "Body"), SlotChoice(2, "Logo"), SlotChoice(3, "Insert")), listOf(JobChoice(1, "Case"), JobChoice(2, "Inserts"))),
    ).read(Project.serializer())
    val p1s = printer("P1S", "Bambu Lab P1S", preset(PresetKind.MACHINE, "P1S 0.4"))
    val x1c = printer("X1C", "Bambu Lab X1 Carbon", preset(PresetKind.MACHINE, "X1C 0.4"))
    val plaP1s = preset(PresetKind.FILAMENT, "PLA @P1S"); val plaX1c = preset(PresetKind.FILAMENT, "PLA @X1C")
    val tpuP1s = preset(PresetKind.FILAMENT, "TPU @P1S")
    val caseP1s = preset(PresetKind.PROCESS, "Case @P1S"); val caseX1c = preset(PresetKind.PROCESS, "Case @X1C")
    val insertP1s = preset(PresetKind.PROCESS, "TPU insert @P1S")
    val pla = post("/api/v1/materials", SaveMaterial.serializer(), SaveMaterial("Matte PLA", "PLA", mapOf(p1s.id to plaP1s.id, x1c.id to plaX1c.id))).read(Material.serializer())
    val tpu = post("/api/v1/materials", SaveMaterial.serializer(), SaveMaterial("TPU 95A", "TPU", mapOf(p1s.id to tpuP1s.id))).read(Material.serializer())
    val caseRecipe = post("/api/v1/recipes", SaveRecipe.serializer(), SaveRecipe("Case 0.20", mapOf(p1s.id to caseP1s.id, x1c.id to caseX1c.id))).read(Recipe.serializer())
    val insertRecipe = post("/api/v1/recipes", SaveRecipe.serializer(), SaveRecipe("TPU insert", mapOf(p1s.id to insertP1s.id))).read(Recipe.serializer())
    suspend fun color(name: String, hex: String, material: Material?) =
      post("/api/v1/colors", SaveColor.serializer(), SaveColor(name, hex, material?.id)).read(Color.serializer())
    val black = color("Black", "#000000", pla); val gray = color("Gray", "#8E9089", pla); val pink = color("Pink", "#F930F3", tpu)
    fun option(name: String, slot: String, c: Color) = ProjectOption(name, OptionKind.COLOR, slot = slot, allowedColors = listOf(c.id), defaultColor = c.id)
    put("/api/v1/projects/${project.id}/options", SaveOptions.serializer(), SaveOptions(listOf(option("Case color", "Body", black), option("Logo color", "Logo", gray), option("Insert color", "Insert", pink))))
    Shop(this, project, p1s, x1c, pla, tpu, caseRecipe, insertRecipe, black, gray, pink).block()
  }

  private suspend fun Shop.assign(vararg jobs: Pair<String, Recipe>) =
    server.put("$path/recipes", SaveJobRecipes.serializer(), SaveJobRecipes(jobs.associate { it.first to it.second.id }))
  private suspend fun Shop.resolve(request: ResolveRequest = ResolveRequest()) =
    server.post("$path/resolve", ResolveRequest.serializer(), request).read(Resolution.serializer())

  @Test
  fun `a fully set up project resolves each job to a printer and exact preset versions, and is ready`() = shop {
    assertEquals(mapOf("Case" to caseRecipe.id, "Inserts" to insertRecipe.id), assign("Case" to caseRecipe, "Inserts" to insertRecipe).read(Project.serializer()).jobRecipes)

    val resolution = resolve()
    val (case, inserts) = resolution.jobs

    assertTrue(resolution.ready)
    assertEquals(emptyList(), resolution.settingsProblems)
    assertEquals("P1S", case.printer?.name)
    assertEquals("Case 0.20", case.recipe)
    assertEquals("P1S 0.4" to 1, case.machine?.let { it.name to it.version })
    assertEquals("Case @P1S", case.process?.name)
    assertEquals(listOf("Matte PLA" to "PLA @P1S", "Matte PLA" to "PLA @P1S"), case.filaments.map { it.material to it.preset?.name })
    assertEquals("TPU insert @P1S", inserts.process?.name)
    assertEquals(listOf("TPU 95A" to "TPU @P1S"), inserts.filaments.map { it.material to it.preset?.name })
  }

  @Test
  fun `the suggested printer is the first that has every setting the job needs`() = shop {
    assign("Case" to caseRecipe, "Inserts" to insertRecipe)
    // Take the P1S's machine preset away: the case can still go to the X1C, the inserts cannot go anywhere.
    server.put("/api/v1/printers/${p1s.id}", SavePrinter.serializer(), SavePrinter("P1S", "Bambu Lab P1S", null))

    val resolution = resolve()

    assertEquals("X1C", resolution.jobs[0].printer?.name)
    assertEquals("PLA @X1C", resolution.jobs[0].filaments.first().preset?.name)
    assertEquals(null, resolution.jobs[1].printer)
    assertEquals(listOf("no printer can print plate 'Inserts': P1S has no machine preset; recipe 'TPU insert' has no process preset for X1C"), resolution.settingsProblems)
    assertFalse(resolution.ready)
  }

  @Test
  fun `asking for a particular printer is honoured and says exactly what that printer lacks`() = shop {
    assign("Case" to caseRecipe, "Inserts" to insertRecipe)

    val resolution = resolve(ResolveRequest(printers = mapOf("Case" to x1c.id, "Inserts" to x1c.id)))

    assertEquals("Case @X1C", resolution.jobs[0].process?.name)
    assertEquals("X1C", resolution.jobs[1].printer?.name)
    assertEquals(null, resolution.jobs[1].process)
    assertEquals(
      listOf("recipe 'TPU insert' has no process preset for X1C", "material 'TPU 95A' has no profile for X1C"),
      resolution.settingsProblems,
    )
  }

  @Test
  fun `a job with no recipe and a color with no material are reported, apart from setup problems`() = shop {
    assign("Case" to caseRecipe)
    server.put("/api/v1/colors/${pink.id}", SaveColor.serializer(), SaveColor("Pink", "#F930F3", null))

    val resolution = resolve()

    assertEquals(emptyList(), resolution.problems)
    assertEquals(
      listOf("plate 'Inserts' has no recipe", "color 'Pink' has no material, so slot 'Insert' cannot be printed"),
      resolution.settingsProblems,
    )
    assertEquals(null, resolution.jobs[1].printer)
    assertEquals("P1S", resolution.jobs[0].printer?.name)
  }

  @Test
  fun `a resolved job always points at the newest version of each preset`() = shop {
    assign("Case" to caseRecipe, "Inserts" to insertRecipe)
    server.post("/api/v1/presets", SavePreset.serializer(), savePreset(PresetKind.PROCESS, "Case @P1S", "layer_height" to "0.16"))

    assertEquals(2, resolve().jobs[0].process?.version)
  }

  @Test
  fun `recipes can only be given to jobs the project has, and printers only to jobs in the request`() = shop {
    val unknownJob = assign("Lid" to caseRecipe)
    val unknownRecipe = server.put("$path/recipes", SaveJobRecipes.serializer(), SaveJobRecipes(mapOf("Case" to "nope")))
    val unknownPrinterJob = server.post("$path/resolve", ResolveRequest.serializer(), ResolveRequest(printers = mapOf("Lid" to p1s.id)))
    val unknownPrinter = resolve(ResolveRequest(printers = mapOf("Case" to "nope")))

    assertEquals("this project has no plate named 'Lid'", unknownJob.error())
    assertEquals("plate 'Case' is given a recipe that does not exist", unknownRecipe.error())
    assertEquals("this project has no plate named 'Lid'", unknownPrinterJob.error())
    assertTrue("plate 'Case' was given a printer that does not exist" in unknownPrinter.settingsProblems)
    assertEquals(HttpStatusCode.NotFound, server.put("/api/v1/projects/nope/recipes", SaveJobRecipes.serializer(), SaveJobRecipes(emptyMap())).status)
  }

  @Test
  fun `with no printers at all, resolution says so once`() = withServer {
    val draft = client.post("/api/v1/imports?name=case.3mf") { setBody(upload) }.read(ImportDraft.serializer())
    val project = post(
      "/api/v1/imports/${draft.id}/confirm", ConfirmImport.serializer(),
      ConfirmImport("Case", listOf(SlotChoice(1, "Body"), SlotChoice(2, "Logo"), SlotChoice(3, "Insert")), listOf(JobChoice(1, "Case"), JobChoice(2, "Inserts"))),
    ).read(Project.serializer())

    val resolution = post("/api/v1/projects/${project.id}/resolve", ResolveRequest.serializer(), ResolveRequest()).read(Resolution.serializer())

    assertEquals(listOf("plate 'Case' has no recipe", "there are no printers yet", "plate 'Inserts' has no recipe"), resolution.settingsProblems)
  }
}
