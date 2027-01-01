package app.printdesk.server

import app.printdesk.model.AdjustmentOutcome
import app.printdesk.model.AdjustmentValue
import app.printdesk.model.AddVersion
import app.printdesk.model.AddedVersion
import app.printdesk.model.ApiError
import app.printdesk.model.Color
import app.printdesk.model.ConfirmImport
import app.printdesk.model.CopiesOn
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.ImportDraft
import app.printdesk.model.JobChoice
import app.printdesk.model.JobPackage
import app.printdesk.model.Material
import app.printdesk.model.PackageAdjustment
import app.printdesk.model.OptionKind
import app.printdesk.model.PlateCopies
import app.printdesk.model.PresetKind
import app.printdesk.model.PrintJob
import app.printdesk.model.Printer
import app.printdesk.model.Project
import app.printdesk.model.ProjectOption
import app.printdesk.model.Recipe
import app.printdesk.model.ResolveRequest
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveJobRecipes
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SaveOptions
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrinter
import app.printdesk.model.SaveRecipe
import app.printdesk.model.SavedPreset
import app.printdesk.model.ShapeChoice
import app.printdesk.model.SlicerId
import app.printdesk.model.SlotChoice
import app.printdesk.threemf.PurgeVolumes
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.ZipIo
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class PackageApiTest {

  /** Imported with five filaments. The case plate prints in 2 and 4; the insert plate in 5. */
  private val modelSettings = """
    <config>
      <object id="1"><metadata key="name" value="Case"/><metadata key="extruder" value="2"/>
        <part id="10" subtype="normal_part"><metadata key="name" value="Body"/></part>
        <part id="11" subtype="normal_part"><metadata key="name" value="Logo"/><metadata key="extruder" value="4"/></part>
      </object>
      <object id="3"><metadata key="name" value="Insert"/><metadata key="extruder" value="5"/>
        <part id="30" subtype="normal_part"><metadata key="name" value="Insert"/><metadata key="extruder" value="5"/></part>
      </object>
      <plate><metadata key="plater_id" value="1"/><metadata key="filament_maps" value="1 1 1 1 1"/><model_instance><metadata key="object_id" value="1"/></model_instance></plate>
      <plate><metadata key="plater_id" value="2"/><metadata key="filament_maps" value="1 1 1 1 1"/><model_instance><metadata key="object_id" value="3"/></model_instance></plate>
    </config>
  """.trimIndent()

  private val importedSettings = """
    {"filament_settings_id":["a","b","c","d","e"],"filament_colour":["#111111","#222222","#333333","#444444","#555555"],
     "wipe_tower_x":["165","170"],"wipe_tower_y":["203.5","210"],"curr_bed_type":"Textured PEI Plate",
     "layer_height":"0.08","flush_volumes_matrix":["9"],"flush_multiplier":["1.7"],"nozzle_temperature":["999"]}
  """.trimIndent()

  private val upload = ZipIo.write(
    ThreeMfArchive(
      linkedMapOf(
        ThreeMfArchive.PROJECT_SETTINGS to importedSettings.encodeToByteArray(),
        ThreeMfArchive.MODEL_SETTINGS to modelSettings.encodeToByteArray(),
        "3D/3dmodel.model" to "<model/>".encodeToByteArray(),
      ),
    ),
  )

  private suspend fun <T> HttpResponse.read(serializer: KSerializer<T>): T = Json.decodeFromString(serializer, bodyAsText())
  private suspend fun <T> TestServer.post(path: String, serializer: KSerializer<T>, body: T) =
    client.post(path) { contentType(ContentType.Application.Json); setBody(Json.encodeToString(serializer, body)) }
  private suspend fun <T> TestServer.put(path: String, serializer: KSerializer<T>, body: T) =
    client.put(path) { contentType(ContentType.Application.Json); setBody(Json.encodeToString(serializer, body)) }
  private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

  private class Scene(val server: TestServer, val project: Project, val recipe: Recipe, val white: Color, val printer: Printer, val pla: Material) {
    val path get() = "/api/v1/projects/${project.id}"
    fun job(name: String) = project.versions.single().jobs.first { it.name == name }
  }

  private fun scene(block: suspend Scene.() -> Unit) = withServer {
    val draft = client.post("/api/v1/imports?name=case.3mf") { setBody(upload) }.read(ImportDraft.serializer())
    val project = post(
      "/api/v1/imports/${draft.id}/confirm", ConfirmImport.serializer(),
      ConfirmImport("Case", listOf(SlotChoice(2, "Body"), SlotChoice(4, "Logo"), SlotChoice(5, "Insert")), listOf(JobChoice(1, "Case"), JobChoice(2, "Inserts"))),
    ).read(Project.serializer())
    suspend fun preset(kind: PresetKind, name: String, flattened: String) =
      post("/api/v1/presets", SavePreset.serializer(), SavePreset(kind, name, "bambu", "2.9.2", JsonObject(emptyMap()), json(flattened))).read(SavedPreset.serializer()).preset
    val machine = preset(PresetKind.MACHINE, "P2S 0.4", """{"name":"P2S 0.4","type":"machine","nozzle_diameter":["0.4"]}""")
    val process = preset(PresetKind.PROCESS, "Case 0.20", """{"name":"Case 0.20","type":"process","layer_height":"0.2"}""")
    val plaPreset = preset(PresetKind.FILAMENT, "PLA tuned", """{"name":"PLA tuned","filament_id":"GFA00","filament_extruder_variant":["Std","HF"],"nozzle_temperature":["220","230"]}""")
    val tpuPreset = preset(PresetKind.FILAMENT, "TPU tuned", """{"name":"TPU tuned","filament_id":"GFU99","filament_extruder_variant":["Std"],"nozzle_temperature":["245"]}""")
    val printer = post("/api/v1/printers", SavePrinter.serializer(), SavePrinter("P2S", "Bambu Lab P2S", machine.id)).read(Printer.serializer())
    val pla = post("/api/v1/materials", SaveMaterial.serializer(), SaveMaterial("PLA", "PLA", mapOf(printer.id to plaPreset.id))).read(Material.serializer())
    val tpu = post("/api/v1/materials", SaveMaterial.serializer(), SaveMaterial("TPU", "TPU", mapOf(printer.id to tpuPreset.id))).read(Material.serializer())
    val recipe = post("/api/v1/recipes", SaveRecipe.serializer(), SaveRecipe("Case", mapOf(printer.id to process.id))).read(Recipe.serializer())
    suspend fun color(name: String, hex: String, material: Material) = post("/api/v1/colors", SaveColor.serializer(), SaveColor(name, hex, material.id)).read(Color.serializer())
    val black = color("Black", "#000000", pla); val white = color("White", "#FFFFFF", pla); val gold = color("Gold", "#C9A24A", pla); val pink = color("Pink", "#F930F3", tpu)
    val options = listOf(
      ProjectOption("Case color", OptionKind.COLOR, slot = "Body", allowedColors = listOf(black.id, white.id), defaultColor = black.id),
      ProjectOption("Logo color", OptionKind.COLOR, slot = "Logo", allowedColors = listOf(gold.id), defaultColor = gold.id),
      ProjectOption("Insert color", OptionKind.COLOR, slot = "Insert", allowedColors = listOf(pink.id), defaultColor = pink.id),
      ProjectOption("Inserts", OptionKind.SHAPE, choices = listOf(ShapeChoice("With", listOf("Inserts")), ShapeChoice("Without", emptyList())), defaultChoice = "With"),
    )
    put("/api/v1/projects/${project.id}/options", SaveOptions.serializer(), SaveOptions(options))
    Scene(this, project, recipe, white, printer, pla).block()
  }

  private suspend fun Scene.assignRecipes() =
    server.put("$path/recipes", SaveJobRecipes.serializer(), SaveJobRecipes(mapOf("Case" to recipe.id, "Inserts" to recipe.id)))
  private suspend fun Scene.request(job: String, request: ResolveRequest = ResolveRequest()) =
    server.post("$path/jobs/${job(job).id}/package", ResolveRequest.serializer(), request)
  private suspend fun Scene.file(pkg: JobPackage) = ZipIo.read(server.client.get("/api/v1/files/${pkg.file}").readRawBytes())
  private fun ThreeMfArchive.settings() = json(text(ThreeMfArchive.PROJECT_SETTINGS)!!)
  private fun JsonObject.list(key: String) = (this[key] as JsonArray).map { (it as JsonPrimitive).content }
  private fun ThreeMfArchive.modelMetadata(key: String) =
    Regex("""key="$key" value="([^"]*)"""").findAll(text(ThreeMfArchive.MODEL_SETTINGS)!!).map { it.groupValues[1] }.toList()

  @Test
  fun `a package names the plate, printer, presets and the job's filaments in file order`() = scene {
    assignRecipes()

    val response = request("Case")
    val pkg = response.read(JobPackage.serializer())

    assertEquals(HttpStatusCode.OK, response.status)
    assertEquals(1, pkg.plateIndex)
    assertEquals("P2S", pkg.printer.name)
    assertEquals("P2S 0.4" to "Case 0.20", pkg.machine.name to pkg.process.name)
    assertEquals(listOf(Triple(1, "Body", "Black"), Triple(2, "Logo", "Gold")), pkg.filaments.map { Triple(it.position, it.slot, it.color.name) })
    assertEquals(listOf("PLA tuned", "PLA tuned"), pkg.filaments.map { it.preset.name })
    assertEquals(emptyList(), pkg.warnings)
  }

  @Test
  fun `the job file's settings come from the presets and the choices, never from the imported file`() = scene {
    assignRecipes()

    val settings = file(request("Case", ResolveRequest(choices = mapOf("Case color" to white.id))).read(JobPackage.serializer())).settings()

    assertEquals(listOf("#FFFFFF", "#C9A24A"), settings.list("filament_colour"))
    assertEquals(listOf("PLA tuned", "PLA tuned"), settings.list("filament_settings_id"))
    assertEquals(listOf("220", "230", "220", "230"), settings.list("nozzle_temperature"))
    assertEquals(listOf("1", "1", "2", "2"), settings.list("filament_self_index"))
    assertEquals(JsonPrimitive("0.2"), settings["layer_height"])
    // Purge is calculated from the chosen colours, white and gold, never the imported "9"; the
    // machine preset here names no nozzle volume, so the default is added. The multiplier is the
    // imported file's.
    val toGold = PurgeVolumes.between("#FFFFFF", "#C9A24A", PurgeVolumes.DEFAULT_NOZZLE_MM3)
    val toWhite = PurgeVolumes.between("#C9A24A", "#FFFFFF", PurgeVolumes.DEFAULT_NOZZLE_MM3)
    assertEquals(listOf("0", "$toGold", "$toWhite", "0"), settings.list("flush_volumes_matrix"))
    assertTrue(toWhite > toGold && toGold > 107, "going lighter takes more: $toGold, $toWhite")
    assertEquals(listOf("1.7"), settings.list("flush_multiplier"))
  }

  @Test
  fun `plate layout and bed type recorded at import are put back`() = scene {
    assignRecipes()

    val settings = file(request("Case").read(JobPackage.serializer())).settings()

    assertEquals(listOf("165", "170"), settings.list("wipe_tower_x"))
    assertEquals(listOf("203.5", "210"), settings.list("wipe_tower_y"))
    assertEquals(JsonPrimitive("Textured PEI Plate"), settings["curr_bed_type"])
  }

  @Test
  fun `parts are renumbered to the job's filaments and nothing points past them`() = scene {
    assignRecipes()

    val case = file(request("Case").read(JobPackage.serializer()))
    val inserts = file(request("Inserts").read(JobPackage.serializer()))

    // Case job: Body -> 1, Logo -> 2; the insert plate's object and part fall back to 1.
    assertEquals(listOf("1", "1", "2", "1", "1"), case.modelMetadata("extruder"))
    assertEquals(listOf("1 1", "1 1"), case.modelMetadata("filament_maps"))
    // Inserts job: one filament, everything on 1. The case body had no assignment of its own and gains none.
    assertEquals(listOf("1", "1", "1", "1"), inserts.modelMetadata("extruder"))
    assertEquals(listOf("#F930F3"), inserts.settings().list("filament_colour"))
    assertEquals(listOf("245"), inserts.settings().list("nozzle_temperature"))
    assertEquals(emptyList(), request("Inserts").read(JobPackage.serializer()).warnings)
    assertTrue("3D/3dmodel.model" in case.entries)
  }

  @Test
  fun `asking twice for the same job and choices gives the same file`() = scene {
    assignRecipes()

    val first = request("Case").read(JobPackage.serializer())
    val second = request("Case").read(JobPackage.serializer())
    val other = request("Case", ResolveRequest(choices = mapOf("Case color" to white.id))).read(JobPackage.serializer())

    assertEquals(first.file, second.file)
    assertTrue(first.file != other.file)
  }

  @Test
  fun `a job that is not ready, left out by the choices, or unknown gets no package`() = scene {
    val notReady = request("Case")
    assignRecipes()
    val leftOut = request("Inserts", ResolveRequest(choices = mapOf("Inserts" to "Without")))
    val unknown = server.post("$path/jobs/nope/package", ResolveRequest.serializer(), ResolveRequest())

    assertEquals(HttpStatusCode.UnprocessableEntity, notReady.status)
    assertEquals("plate 'Case' is not ready: plate 'Case' has no recipe; plate 'Inserts' has no recipe", notReady.read(ApiError.serializer()).error)
    assertEquals(HttpStatusCode.UnprocessableEntity, leftOut.status)
    assertEquals("these choices leave plate 'Inserts' out", leftOut.read(ApiError.serializer()).error)
    assertEquals(HttpStatusCode.NotFound, unknown.status)
  }

  // Adjustments (D112)

  private val timelapse = JsonObject(mapOf("farthest_point_timelapse" to JsonPrimitive("1")))
  /** Retunes the recipe's process preset to avoid crossing walls, or not to. */
  private suspend fun Scene.avoidWalls(on: Boolean) {
    val flattened = json("""{"name":"Case 0.20","type":"process","layer_height":"0.2","reduce_crossing_wall":"${if (on) 1 else 0}"}""")
    server.post("/api/v1/presets", SavePreset.serializer(), SavePreset(PresetKind.PROCESS, "Case 0.20", "bambu", "2.9.2", JsonObject(emptyMap()), flattened))
  }
  private fun outcome(outcome: AdjustmentOutcome) = listOf(PackageAdjustment("route-layer-starts", outcome, if (outcome == AdjustmentOutcome.APPLIED) timelapse else JsonObject(emptyMap())))

  @Test
  fun `layer starts are routed around walls where the recipe avoids crossing them, and nowhere else`() = scene {
    assignRecipes()
    avoidWalls(false)
    val without = request("Case").read(JobPackage.serializer())
    assertEquals(listOf(PackageAdjustment("route-layer-starts", AdjustmentOutcome.NOT_APPLICABLE, reason = "Avoid crossing walls is off in this recipe")), without.adjustments)
    assertEquals(null, file(without).settings()["farthest_point_timelapse"])

    avoidWalls(true)
    val with = request("Case").read(JobPackage.serializer())
    assertEquals(outcome(AdjustmentOutcome.APPLIED), with.adjustments)
    assertEquals(JsonPrimitive("1"), file(with).settings()["farthest_point_timelapse"])
    // The preset itself is as the owner has it.
    assertEquals(1, with.machine.version)
  }

  @Test
  fun `a job with the adjustment off is packaged without it, and one that says nothing goes by the default`() = scene {
    assignRecipes()
    avoidWalls(true)
    val off = makeJob("Case", adjustments = mapOf("route-layer-starts" to AdjustmentValue.OFF))
    val on = makeJob("Case")

    val offPackage = packageOf(off).read(JobPackage.serializer())
    val onPackage = packageOf(on).read(JobPackage.serializer())
    assertEquals(outcome(AdjustmentOutcome.OFF), offPackage.adjustments)
    assertEquals(null, file(offPackage).settings()["farthest_point_timelapse"])
    assertEquals(outcome(AdjustmentOutcome.APPLIED), onPackage.adjustments)
    assertEquals(request("Case").read(JobPackage.serializer()), onPackage)
    assertTrue(offPackage.file != onPackage.file)
  }

  // A print of a job (D107)

  private suspend fun Scene.makeJob(vararg plates: String, choices: Map<String, String> = emptyMap(), adjustments: Map<String, AdjustmentValue> = emptyMap(), engines: Map<String, SlicerId> = emptyMap()): PrintJob = server.post(
    "/api/v1/jobs", CreatePrintJob.serializer(),
    CreatePrintJob(project.id, "For the shop", 1, plates.map { PlateCopies(it, listOf(CopiesOn(1, printerId = printer.id))) }, choices = choices, adjustments = adjustments, engines = engines),
  ).also { assertEquals(HttpStatusCode.Created, it.status, it.bodyAsText()) }.read(PrintJob.serializer())
  private suspend fun Scene.packageOf(job: PrintJob, at: Int = 0) = server.client.get("/api/v1/jobs/${job.id}/prints/${job.prints[at].id}/package")
  private suspend fun HttpResponse.refusal() = also { assertEquals(HttpStatusCode.UnprocessableEntity, status, bodyAsText()) }.read(ApiError.serializer()).error

  @Test
  fun `a print's package is the one its plate and choices give`() = scene {
    assignRecipes()
    val choices = mapOf("Case color" to white.id)
    val job = makeJob("Case", "Inserts", choices = choices)

    val response = packageOf(job)
    assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
    assertEquals(request("Case", ResolveRequest(choices = choices)).read(JobPackage.serializer()), response.read(JobPackage.serializer()))
    assertEquals(request("Inserts").read(JobPackage.serializer()), packageOf(job, 1).read(JobPackage.serializer()))
    assertEquals(HttpStatusCode.NotFound, server.client.get("/api/v1/jobs/${job.id}/prints/nope/package").status)
    assertEquals(HttpStatusCode.NotFound, server.client.get("/api/v1/jobs/nope/prints/${job.prints[0].id}/package").status)
  }

  @Test
  fun `a print keeps its version, colors and plates, whatever becomes of the project's`() = scene {
    assignRecipes()
    val job = makeJob("Case", "Inserts", choices = mapOf("Case color" to white.id))
    val before = listOf(packageOf(job), packageOf(job, 1)).map { it.read(JobPackage.serializer()) }

    // A newer version, and options that offer neither the color nor the plate any longer. The color has another name and shade.
    val draft = server.client.post("/api/v1/imports?name=case.3mf") { setBody(upload) }.read(ImportDraft.serializer())
    val added = server.post(
      "$path/versions", AddVersion.serializer(),
      AddVersion(draft.id, listOf(SlotChoice(2, "Body"), SlotChoice(4, "Logo"), SlotChoice(5, "Insert")), listOf(JobChoice(1, "Case"), JobChoice(2, "Inserts"))),
    )
    assertEquals(2, added.read(AddedVersion.serializer()).project.versions.size)
    val options = server.client.get(path).read(Project.serializer()).options
    val other = options.first { it.name == "Case color" }.let { it.copy(name = "Shell", allowedColors = it.allowedColors - white.id) }
    val fewer = options.first { it.name == "Inserts" }.copy(defaultChoice = "Without")
    val saved = server.put("$path/options", SaveOptions.serializer(), SaveOptions(listOf(other, fewer) + options.filter { it.slot == "Logo" || it.slot == "Insert" }))
    assertEquals(HttpStatusCode.OK, saved.status, saved.bodyAsText())
    server.put("/api/v1/colors/${white.id}", SaveColor.serializer(), SaveColor("Off white", "#EEEEEE", white.materialId))

    val after = listOf(packageOf(job), packageOf(job, 1)).map { it.read(JobPackage.serializer()) }
    assertEquals(before, after)
    assertEquals("White" to "#FFFFFF", after[0].filaments[0].color.let { it.name to it.hex })
  }

  @Test
  fun `a print whose color or settings are gone is refused, saying what`() = scene {
    val job = makeJob("Case", choices = mapOf("Case color" to white.id))
    assertEquals("plate 'Case' is not ready: plate 'Case' has no recipe", packageOf(job).refusal())
    assignRecipes()
    assertEquals(HttpStatusCode.OK, packageOf(job).status)

    val options = server.client.get(path).read(Project.serializer()).options
    server.put("$path/options", SaveOptions.serializer(), SaveOptions(options.map { if (it.name == "Case color") it.copy(allowedColors = it.allowedColors - white.id) else it }))
    assertEquals(HttpStatusCode.NoContent, server.client.delete("/api/v1/colors/${white.id}").status)
    assertEquals("color 'White', which slot 'Body' of this job is printed in, no longer exists", packageOf(job).refusal())

    val black = makeJob("Case")
    server.put("/api/v1/recipes/${recipe.id}", SaveRecipe.serializer(), SaveRecipe("Case", emptyMap()))
    assertEquals("plate 'Case' is not ready: recipe 'Case' has no process preset for P2S", packageOf(black).refusal())
    assertEquals(HttpStatusCode.NoContent, server.client.delete("/api/v1/printers/${printer.id}").status)
    assertEquals("printer 'P2S' no longer exists: choose another machine for ${black.prints[0].code}", packageOf(black).refusal())
  }

  // OrcaSlicer (D114)

  private suspend fun Scene.orca(kind: PresetKind, name: String, flattened: String) =
    server.post("/api/v1/presets", SavePreset.serializer(), SavePreset(kind, name, "orca", "BBL 2.8", JsonObject(emptyMap()), json(flattened))).read(SavedPreset.serializer()).preset

  /** OrcaSlicer's presets for all the case plate needs, one of them called what Bambu Studio's is. */
  private suspend fun Scene.orcaPresets(machine: String = """{"name":"P2S 0.4","extruder_clearance_radius":"68","farthest_point_timelapse":"1"}""") {
    val ofPrinter = orca(PresetKind.MACHINE, "P2S 0.4", machine)
    val process = orca(PresetKind.PROCESS, "Orca case", """{"name":"Orca case","layer_height":"0.16","reduce_crossing_wall":"1","reduce_infill_retraction_mode":"Disabled"}""")
    val filament = orca(PresetKind.FILAMENT, "Orca PLA", """{"name":"Orca PLA","filament_id":"GFL99","filament_extruder_variant":["Std"],"nozzle_temperature":["215"]}""")
    assertEquals(HttpStatusCode.OK, server.put("/api/v1/printers/${printer.id}", SavePrinter.serializer(), SavePrinter("P2S", "Bambu Lab P2S", printer.machinePreset, mapOf(SlicerId.ORCA to ofPrinter.id))).status)
    assertEquals(HttpStatusCode.OK, server.put("/api/v1/materials/${pla.id}", SaveMaterial.serializer(), SaveMaterial("PLA", "PLA", pla.presets, mapOf(SlicerId.ORCA to mapOf(printer.id to filament.id)))).status)
    assertEquals(HttpStatusCode.OK, server.put("/api/v1/recipes/${recipe.id}", SaveRecipe.serializer(), SaveRecipe("Case", recipe.presets, enginePresets = mapOf(SlicerId.ORCA to mapOf(printer.id to process.id)))).status)
  }
  private suspend fun Scene.sliceWith(engine: SlicerId) =
    assertEquals(HttpStatusCode.OK, server.put("/api/v1/recipes/${recipe.id}", SaveRecipe.serializer(), SaveRecipe("Case", recipe.presets, engine)).status)

  @Test
  fun `a recipe for OrcaSlicer is packaged with OrcaSlicer's presets and a file in its words`() = scene {
    assignRecipes()
    orcaPresets()
    assertEquals(SlicerId.BAMBU, request("Case").read(JobPackage.serializer()).engine)
    sliceWith(SlicerId.ORCA)

    val pkg = request("Case").read(JobPackage.serializer())
    assertEquals(SlicerId.ORCA, pkg.engine)
    assertEquals(listOf("P2S 0.4", "Orca case", "Orca PLA", "Orca PLA"), listOf(pkg.machine.name, pkg.process.name) + pkg.filaments.map { it.preset.name })
    assertTrue(pkg.machine.presetId != printer.machinePreset)
    val settings = file(pkg).settings()
    assertEquals(JsonPrimitive("68"), settings["extruder_clearance_radius"])
    assertEquals(JsonPrimitive("0"), settings["reduce_infill_retraction"])
    assertEquals(null, settings["reduce_infill_retraction_mode"])
    assertEquals(listOf("#000000", "#C9A24A"), settings.list("filament_colour"))
    assertEquals(listOf("GFL99", "GFL99"), settings.list("filament_ids"))
    assertEquals(listOf("165", "170"), settings.list("wipe_tower_x"))
    assertEquals(4, settings.list("flush_volumes_matrix").size)
  }

  @Test
  fun `with OrcaSlicer the layer starts need no routing, unless its printer preset lacks it`() = scene {
    assignRecipes()
    orcaPresets()
    sliceWith(SlicerId.ORCA)
    val has = request("Case").read(JobPackage.serializer())
    assertEquals(listOf(PackageAdjustment("route-layer-starts", AdjustmentOutcome.NOT_APPLICABLE, reason = "Not needed: Orca's printer presets already do this")), has.adjustments)

    orcaPresets(machine = """{"name":"P2S 0.4","farthest_point_timelapse":"0"}""")
    sliceWith(SlicerId.ORCA)
    val lacks = request("Case").read(JobPackage.serializer())
    assertEquals(outcome(AdjustmentOutcome.APPLIED), lacks.adjustments)
    assertEquals(JsonPrimitive("1"), file(lacks).settings()["farthest_point_timelapse"])
  }

  @Test
  fun `what OrcaSlicer has no presets for is said, each by name`() = scene {
    assignRecipes()
    sliceWith(SlicerId.ORCA)

    val all = "P2S has no OrcaSlicer machine preset%1\$srecipe 'Case' has no OrcaSlicer process preset for P2S%1\$smaterial 'PLA' has no OrcaSlicer profile for P2S"
    val onPrinter = request("Case", ResolveRequest(printers = mapOf("Case" to printer.id, "Inserts" to printer.id)))
    assertTrue(all.format("; ") in onPrinter.refusal(), onPrinter.refusal())
    assertTrue("no printer can print plate 'Case': ${all.format(" and ")}" in request("Case").refusal())
  }

  @Test
  fun `a job can have another slicer for a plate, and keeps the one it was made with`() = scene {
    assignRecipes()
    orcaPresets()
    val byRecipe = makeJob("Case")
    val byHand = makeJob("Case", engines = mapOf("Case" to SlicerId.ORCA))
    assertEquals(listOf(SlicerId.BAMBU, SlicerId.ORCA), listOf(byRecipe, byHand).map { it.prints.single().engine })
    sliceWith(SlicerId.ORCA)

    assertEquals(SlicerId.BAMBU, packageOf(byRecipe).read(JobPackage.serializer()).engine)
    val own = packageOf(byHand).read(JobPackage.serializer())
    assertEquals(SlicerId.ORCA to "Orca case", own.engine to own.process.name)
    assertEquals(SlicerId.ORCA, makeJob("Case").prints.single().engine)

    fun asking(engines: Map<String, SlicerId>) = CreatePrintJob(project.id, "No", 1, listOf(PlateCopies("Case", listOf(CopiesOn(1, printerId = printer.id)))), engines = engines)
    assertEquals("there is no slicer 'other'", server.post("/api/v1/jobs", CreatePrintJob.serializer(), asking(mapOf("Case" to SlicerId("other")))).refusal())
    assertEquals("this project has no plate named 'Lid'", server.post("/api/v1/jobs", CreatePrintJob.serializer(), asking(mapOf("Lid" to SlicerId.ORCA))).refusal())
  }

  @Test
  fun `a slicer's presets go only where that slicer's belong, and are left alone by an app that does not know of them`() = scene {
    orcaPresets()
    val now = server.client.get("/api/v1/printers").read(kotlinx.serialization.builtins.ListSerializer(Printer.serializer())).single()
    val orca = now.enginePresets.getValue(SlicerId.ORCA)

    suspend fun save(request: SavePrinter) = server.put("/api/v1/printers/${printer.id}", SavePrinter.serializer(), request)
    assertEquals("printer 'P2S' needs a preset of Bambu Studio's, but 'P2S 0.4' is one of OrcaSlicer's", save(SavePrinter("P2S", "P2S", orca)).refusal())
    assertEquals("printer 'P2S' needs a preset of OrcaSlicer's, but 'P2S 0.4' is one of Bambu Studio's", save(SavePrinter("P2S", "P2S", null, mapOf(SlicerId.ORCA to printer.machinePreset!!))).refusal())
    assertEquals("the presets of Bambu Studio do not go with those of the other slicers", save(SavePrinter("P2S", "P2S", null, mapOf(SlicerId.BAMBU to printer.machinePreset!!))).refusal())
    assertEquals("there is no slicer 'other'", save(SavePrinter("P2S", "P2S", null, mapOf(SlicerId("other") to orca))).refusal())

    assertEquals(now.enginePresets, save(SavePrinter("P2S", "P2S", null)).read(Printer.serializer()).enginePresets)
    assertEquals(emptyMap(), save(SavePrinter("P2S", "P2S", null, emptyMap())).read(Printer.serializer()).enginePresets)
    val recipeNow = server.put("/api/v1/recipes/${recipe.id}", SaveRecipe.serializer(), SaveRecipe("Case", emptyMap())).read(Recipe.serializer())
    assertEquals(emptyMap<String, String>() to setOf(SlicerId.ORCA), recipeNow.presets to recipeNow.enginePresets.keys)
    assertEquals(HttpStatusCode.NoContent, server.client.delete("/api/v1/printers/${printer.id}").status)
  }
}
