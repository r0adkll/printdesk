package app.printdesk.server

import app.printdesk.engine.SliceFailed
import app.printdesk.engine.SliceSource
import app.printdesk.engine.SlicedJob
import app.printdesk.engine.SlicerEngine
import app.printdesk.engine.SlicerEngines
import app.printdesk.live.LiveMessage
import app.printdesk.model.ApiError
import app.printdesk.model.ConfirmImport
import app.printdesk.model.CopiesOn
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.EstimateRequest
import app.printdesk.model.JobChoice
import app.printdesk.model.JobPackage
import app.printdesk.model.MeshPack
import app.printdesk.model.OptionKind
import app.printdesk.model.PlateCopies
import app.printdesk.model.PlateEstimate
import app.printdesk.model.PlateOnPrinter
import app.printdesk.model.PlatePart
import app.printdesk.model.PresetKind
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintStatus
import app.printdesk.model.Printer
import app.printdesk.model.ProjectOption
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveJobRecipes
import app.printdesk.model.SaveJobSeam
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SaveOptions
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrinter
import app.printdesk.model.SaveRecipe
import app.printdesk.model.SeamCorner
import app.printdesk.model.SliceOn
import app.printdesk.model.SlicerId
import app.printdesk.model.SlotChoice
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.ZipIo
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Printing only some parts of a plate (D125), from the request to the file a slicer is given. */
class PlatePartsTest {
  /** Keeps what it was given, and weighs 10 g for each part it was to print. */
  private class FakeEngine : SlicerEngine {
    val jobs = CopyOnWriteArrayList<Pair<JobPackage, ThreeMfArchive>>()
    @Volatile var fail: String? = null
    override val id get() = SlicerId.BAMBU
    override val identity get() = "fake"
    override fun slice(job: JobPackage, source: SliceSource, workDir: File): SlicedJob {
      jobs += job to ZipIo.read(source.file(job.file))
      fail?.let { throw SliceFailed(it) }
      workDir.mkdirs()
      val file = File(workDir, "out.gcode.3mf").apply { writeText("slice ${jobs.size}") }
      return SlicedJob(job, file, 600, job.filaments.map { 10.0 * (job.parts?.printed?.size ?: 4) / job.filaments.size }, rearranged = false)
    }
  }

  /** A plate of 20 by 20 by 5 with its corners cut off, as a seam can be hidden only where a face points out of the corner. */
  private fun slab(id: Int): String {
    val ring = listOf(2 to 0, 18 to 0, 20 to 2, 20 to 18, 18 to 20, 2 to 20, 0 to 18, 0 to 2)
    val n = ring.size
    val faces = (0 until n).flatMap { i -> listOf(listOf(i, (i + 1) % n, n + (i + 1) % n), listOf(i, n + (i + 1) % n, n + i)) } + (1 until n - 1).flatMap { listOf(listOf(0, it + 1, it), listOf(n, n + it, n + it + 1)) }
    return """<object id="$id"><mesh><vertices>""" + listOf(0, 5).joinToString("") { z -> ring.joinToString("") { (x, y) -> """<vertex x="$x" y="$y" z="$z"/>""" } } +
      "</vertices><triangles>" + faces.joinToString("") { (a, b, c) -> """<triangle v1="$a" v2="$b" v3="$c"/>""" } + "</triangles></mesh></object>"
  }

  /** One plate: a body insert in the first filament, a lid insert that alone is in the second, and two clips in the third. */
  private val upload = run {
    val things = listOf(Triple(1, "Body insert", 1), Triple(2, "Lid insert", 2), Triple(3, "Clip", 3), Triple(4, "Clip", 3))
    fun all(each: (Int, String, Int) -> String) = things.joinToString("") { (id, name, slot) -> each(id, name, slot) }
    ZipIo.write(ThreeMfArchive(linkedMapOf(
      ThreeMfArchive.PROJECT_SETTINGS to """{"filament_settings_id":["a","b","c"],"filament_colour":["#000000","#FFFFFF","#FF0000"]}""".encodeToByteArray(),
      ThreeMfArchive.MODEL_SETTINGS to ("<config>" + all { id, name, slot -> """<object id="$id"><metadata key="name" value="$name"/><metadata key="extruder" value="$slot"/><part id="${id * 10}" subtype="normal_part"><metadata key="name" value="$name"/></part></object>""" } +
        """<plate><metadata key="plater_id" value="1"/>""" + all { id, _, _ -> """<model_instance><metadata key="object_id" value="$id"/><metadata key="instance_id" value="0"/></model_instance>""" } + "</plate></config>").encodeToByteArray(),
      "3D/3dmodel.model" to ("<model><resources>" + all { id, _, _ -> """<object id="$id"><components><component p:path="/3D/Objects/$id.model" objectid="${id * 10}"/></components></object>""" } + "</resources><build>" +
        all { id, _, _ -> """<item objectid="$id" transform="1 0 0 0 1 0 0 0 1 ${id * 40} 60 0" printable="1"/>""" } + "</build></model>").encodeToByteArray(),
      *things.map { (id) -> "3D/Objects/$id.model" to "<model><resources>${slab(id * 10)}</resources></model>".encodeToByteArray() }.toTypedArray(),
    )))
  }

  private inner class Scene(val server: TestServer, val engine: FakeEngine, val projectId: String, val p1s: Printer) {
    val graph get() = server.graph
    fun plate() = graph.projects.get(projectId)!!.versions.last().jobs.single()
    suspend fun ask(vararg parts: PlatePart, all: Boolean = false, copies: Int = 1): HttpResponse {
      val plate = PlateCopies("Inserts", listOf(CopiesOn(copies, printerId = p1s.id)), if (all) null else parts.toList())
      return server.client.post("/api/v1/jobs") { contentType(ContentType.Application.Json); setBody(Json.encodeToString(CreatePrintJob.serializer(), CreatePrintJob(projectId, "Job", copies, listOf(plate), sliceOn = SliceOn.SERVER))) }
    }
    suspend fun make(vararg parts: PlatePart, all: Boolean = false, copies: Int = 1, until: PrintStatus = PrintStatus.READY): PrintJob {
      val answer = ask(*parts, all = all, copies = copies)
      assertEquals(HttpStatusCode.Created, answer.status, answer.bodyAsText())
      val id = Json.decodeFromString(PrintJob.serializer(), answer.bodyAsText()).id
      return eventually { graph.printJobs.get(id)!!.takeIf { job -> job.prints.all { it.status == until } } }
    }
    suspend fun estimate(vararg parts: PlatePart, all: Boolean = false): PlateEstimate? = server.client.post("/api/v1/projects/$projectId/estimates") {
      contentType(ContentType.Application.Json)
      setBody(Json.encodeToString(EstimateRequest.serializer(), EstimateRequest(listOf(PlateOnPrinter("Inserts", p1s.id, if (all) null else parts.toList())))))
    }.let { Json.decodeFromString(ListSerializer(PlateEstimate.serializer()), it.bodyAsText()).singleOrNull() }
  }

  private fun scene(block: suspend Scene.() -> Unit) = FakeEngine().let { engine ->
    withServer(clock = System::currentTimeMillis, slicers = SlicerEngines(engine)) {
      val slots = listOf("Body", "Lid", "Clips")
      val project = graph.projects.confirm(graph.imports.create("a.3mf", upload).id, ConfirmImport("Pocket Case", slots.mapIndexed { at, name -> SlotChoice(at + 1, name) }, listOf(JobChoice(1, "Inserts"))))!!
      fun preset(kind: PresetKind, name: String, vararg settings: Pair<String, String>): String {
        val own = JsonObject(settings.associate { (key, value) -> key to JsonPrimitive(value) })
        val all = JsonObject(own + mapOf("name" to JsonPrimitive(name), "from" to JsonPrimitive("User"), "nozzle_diameter" to JsonArray(listOf(JsonPrimitive("0.4")))))
        return graph.settings.savePreset(SavePreset(kind, name, "bambu", "1", own, all)).preset.id
      }
      val p1s = graph.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S", preset(PresetKind.MACHINE, "P1S")))!!
      val pla = graph.settings.saveMaterial(null, SaveMaterial("PLA", "PLA", mapOf(p1s.id to preset(PresetKind.FILAMENT, "PLA"))))!!
      val colors = listOf("#101010", "#FFFFFF", "#C8102E").mapIndexed { at, hex -> graph.options.createColor(SaveColor(slots[at], hex, pla.id)) }
      graph.options.saveOptions(project, SaveOptions(slots.mapIndexed { at, slot -> ProjectOption("$slot color", OptionKind.COLOR, slot = slot, allowedColors = listOf(colors[at].id), defaultColor = colors[at].id) }))
      val recipe = graph.settings.saveRecipe(null, SaveRecipe("Case", mapOf(p1s.id to preset(PresetKind.PROCESS, "Case", "layer_height" to "0.2"))))!!
      graph.settings.saveJobRecipes(graph.projects.get(project.id)!!, SaveJobRecipes(mapOf("Inserts" to recipe.id)))
      Scene(this, engine, project.id, p1s).block()
    }
  }

  private val lid = PlatePart("Lid insert")
  private fun ThreeMfArchive.places() = Regex("<item [^>]*objectid=\"(\\d+)\"[^>]*>").findAll(text("3D/3dmodel.model")!!).associate { it.groupValues[1] to it.value }
  private fun JsonObject.list(key: String) = (this[key] as JsonArray).map { (it as JsonPrimitive).content }

  @Test
  fun `only the chosen part is given to the slicer, where it was, in the one filament it needs`() = scene {
    val job = make(lid, copies = 2)
    assertEquals(1, engine.jobs.size)
    val (pkg, file) = engine.jobs.single()

    assertEquals(listOf("Lid" to 1), pkg.filaments.map { it.slot to it.position })
    assertEquals(listOf("#FFFFFF"), Json.parseToJsonElement(file.text(ThreeMfArchive.PROJECT_SETTINGS)!!).jsonObject.list("filament_colour"))
    assertEquals(listOf("1", "3", "4"), file.places().filterValues { "printable=\"0\"" in it }.keys.toList())
    assertEquals("""<item objectid="2" transform="1 0 0 0 1 0 0 0 1 80 60 0" printable="1"/>""", file.places()["2"])

    assertEquals(listOf("Lid"), job.slots.map { it.slot })
    for (print in job.prints) {
      assertEquals(listOf("Lid insert"), print.parts?.printed?.map { it.name })
      assertEquals(listOf("Body insert" to 1, "Clip" to 1, "Clip" to 2), print.parts?.leftOut?.map { it.name to it.occurrence })
      assertEquals(listOf(10.0), print.slice?.filamentGrams)
    }
    val answer = server.client.get("/api/v1/jobs/${job.id}/prints/${job.prints[0].id}/sliced")
    assertEquals("attachment; filename=\"Pocket Case - Inserts - Lid insert only ${job.prints[0].code}.gcode.3mf\"", answer.headers[HttpHeaders.ContentDisposition])
  }

  @Test
  fun `each choice is sliced and estimated for itself, and its weight is not held against another's`() = scene {
    make(all = true)
    assertEquals(40.0, estimate(all = true)?.grams)
    assertNull(estimate(lid))
    // A quarter of the plate's weight, which of the same parts would be refused as far too light.
    make(lid)
    assertEquals(listOf(10.0, 40.0), listOf(estimate(lid)?.grams, estimate(all = true)?.grams))
    assertEquals(2, engine.jobs.size)
    // Asked for again, in whatever order and by name, nothing is sliced anew.
    val two = make(PlatePart("Clip", 2), lid)
    make(lid, PlatePart("Clip", 2))
    make(all = true)
    assertEquals(3, engine.jobs.size)
    assertEquals(listOf("Lid insert" to 1, "Clip" to 2), two.prints.single().parts?.printed?.map { it.name to it.occurrence })
  }

  @Test
  fun `all of the parts is the plate, as if nothing had been said of them`() = scene {
    make(all = true)
    val named = make(PlatePart("Body insert"), lid, PlatePart("Clip"), PlatePart("Clip", 2))
    assertNull(named.prints.single().parts)
    assertEquals(1, engine.jobs.size)
  }

  @Test
  fun `no parts, or one the plate does not have, is refused and nothing is made`() = scene {
    suspend fun refusal(vararg parts: PlatePart) = ask(*parts).let { it.status to Json.decodeFromString(ApiError.serializer(), it.bodyAsText()).error }
    assertEquals(HttpStatusCode.UnprocessableEntity to "choose at least one part of plate 'Inserts' to print, or leave the plate out", refusal())
    assertEquals(HttpStatusCode.UnprocessableEntity to "plate 'Inserts' has no part named 'Hook'", refusal(lid, PlatePart("Hook")))
    assertEquals(HttpStatusCode.UnprocessableEntity to "plate 'Inserts' has no part number 3 named 'Clip'", refusal(PlatePart("Clip", 3)))
    assertEquals(emptyList(), graph.printJobs.list(null, null, 10, null))
  }

  @Test
  fun `a seam corner stays on a part that is printed, and one on a part that is not is no matter`() = scene {
    val project = graph.projects.get(projectId)!!
    for (name in listOf("Lid insert", "Body insert")) graph.seams.save(project, SaveJobSeam("Inserts", name, 1, SeamCorner.LOW_X_LOW_Y))
    make(all = true)
    make(lid)
    fun ThreeMfArchive.painted(id: Int) = Regex("paint_seam=").findAll(text("3D/Objects/$id.model")!!).count()
    val (whole, some) = engine.jobs.map { it.second }
    assertTrue(whole.painted(1) > 0 && whole.painted(2) > 0)
    assertEquals(whole.painted(2), some.painted(2))
    assertEquals(emptyList(), engine.jobs.last().first.warnings)
  }

  @Test
  fun `a notification and the model say and show only what is printed`() = scene {
    val listener = graph.live.join(null) {}
    engine.fail = "it does not fit"
    make(lid, until = PrintStatus.FAILED)
    val told = eventually { generateSequence { listener.queue.tryReceive().getOrNull() }.mapNotNull { LiveMessage.decode(it) as? LiveMessage.Notification }.firstOrNull() }
    assertEquals("Inserts · Lid insert only", told.plateName)

    val path = "/api/v1/projects/$projectId/jobs/${plate().id}/mesh"
    val lidId = plate().objects.single { it.name == "Lid insert" }.objectId
    suspend fun slots(query: String) = assertNotNull(MeshPack.decode(server.client.get(path + query).readRawBytes())).map { part -> graph.projects.get(projectId)!!.versions.last().slots.single { it.id == part.slotId }.name }.distinct().sorted()
    assertEquals(listOf("Body", "Clips", "Lid"), slots(""))
    assertEquals(listOf("Lid"), slots("?only=$lidId"))
  }
}
