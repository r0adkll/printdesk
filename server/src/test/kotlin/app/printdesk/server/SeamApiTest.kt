package app.printdesk.server

import app.printdesk.model.AddVersion
import app.printdesk.model.AddedVersion
import app.printdesk.model.ApiError
import app.printdesk.model.ConfirmImport
import app.printdesk.model.ImportDraft
import app.printdesk.model.JobChoice
import app.printdesk.model.JobPackage
import app.printdesk.model.JobSeam
import app.printdesk.model.OptionKind
import app.printdesk.model.PresetKind
import app.printdesk.model.Project
import app.printdesk.model.ProjectOption
import app.printdesk.model.ResolveRequest
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveJobRecipes
import app.printdesk.model.SaveJobSeam
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SaveOptions
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrinter
import app.printdesk.model.SaveRecipe
import app.printdesk.model.SeamCorner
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
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class SeamApiTest {
  /** A prism 80 by 50 by 10 with corners of radius 8 in [facets] faces; one facet count of 0 leaves them sharp. */
  private fun slab(id: Int, facets: Int, paint: String = ""): String {
    val ring = listOf(1 to 1, -1 to 1, -1 to -1, 1 to -1).withIndex().flatMap { (quarter, sign) ->
      if (facets == 0) listOf(sign.first * 40.0 to sign.second * 25.0)
      else (0..facets).map { k -> ((quarter + k.toDouble() / facets) * PI / 2).let { sign.first * 32 + 8 * cos(it) to sign.second * 17 + 8 * sin(it) } }
    }
    val n = ring.size
    val faces = (0 until n).flatMap { i -> listOf(listOf(i, (i + 1) % n, n + (i + 1) % n), listOf(i, n + (i + 1) % n, n + i)) } +
      (1 until n - 1).flatMap { listOf(listOf(0, it + 1, it), listOf(n, n + it, n + it + 1)) }
    return "<object id=\"$id\"><mesh><vertices>" + listOf(0, 10).joinToString("") { z -> ring.joinToString("") { (x, y) -> "<vertex x=\"$x\" y=\"$y\" z=\"$z\"/>" } } +
      "</vertices><triangles>" + faces.withIndex().joinToString("") { (i, f) -> "<triangle v1=\"${f[0]}\" v2=\"${f[1]}\" v3=\"${f[2]}\"${if (i == 0) paint else ""}/>" } + "</triangles></mesh></object>"
  }

  /**
   * One plate with two objects named Clip, the first turned a quarter round and the second with
   * sharp corners, and one named [third]. The first has paint of its own on a flat side.
   */
  private fun upload(third: String = "Body", geometry: Boolean = true): ByteArray {
    val objects = listOf(Triple(1, "Clip", "0 1 0 -1 0 0 0 0 1 60 60 0"), Triple(2, "Clip", "1 0 0 0 1 0 0 0 1 60 160 0"), Triple(3, third, "1 0 0 0 1 0 0 0 1 180 60 0"))
    return ZipIo.write(
      ThreeMfArchive(
        LinkedHashMap<String, ByteArray>().apply {
          put(ThreeMfArchive.PROJECT_SETTINGS, """{"filament_settings_id":["a"],"filament_colour":["#111111"]}""".encodeToByteArray())
          put(
            ThreeMfArchive.MODEL_SETTINGS,
            ("<config>" + objects.joinToString("") { (id, name) -> """<object id="$id"><metadata key="name" value="$name"/><metadata key="extruder" value="1"/><part id="${id * 10}" subtype="normal_part"><metadata key="name" value="$name"/></part></object>""" } +
              """<plate><metadata key="plater_id" value="1"/>""" + objects.joinToString("") { (id) -> """<model_instance><metadata key="object_id" value="$id"/></model_instance>""" } + "</plate></config>").encodeToByteArray(),
          )
          if (!geometry) return@apply
          put(
            "3D/3dmodel.model",
            ("<model><resources>" + objects.joinToString("") { (id) -> """<object id="$id"><components><component p:path="/3D/Objects/$id.model" objectid="${id * 10}"/></components></object>""" } + "</resources><build>" +
              objects.joinToString("") { (id, _, at) -> """<item objectid="$id" transform="$at"/>""" } + "</build></model>").encodeToByteArray(),
          )
          for ((id) in objects) put("3D/Objects/$id.model", ("<model><resources>" + slab(id * 10, if (id == 2) 0 else 10, if (id == 1) " paint_seam=\"4\"" else "") + "</resources></model>").encodeToByteArray())
        },
      ),
    )
  }

  private suspend fun <T> HttpResponse.read(serializer: KSerializer<T>): T = Json.decodeFromString(serializer, bodyAsText())
  private suspend fun <T> TestServer.send(path: String, serializer: KSerializer<T>, body: T, put: Boolean = false): HttpResponse {
    val text = Json.encodeToString(serializer, body)
    return if (put) client.put("/api/v1$path") { contentType(ContentType.Application.Json); setBody(text) } else client.post("/api/v1$path") { contentType(ContentType.Application.Json); setBody(text) }
  }
  private suspend fun TestServer.draft(bytes: ByteArray) = client.post("/api/v1/imports?name=a.3mf") { setBody(bytes) }.read(ImportDraft.serializer()).id
  private suspend fun TestServer.project(bytes: ByteArray = upload()) =
    send("/imports/${draft(bytes)}/confirm", ConfirmImport.serializer(), ConfirmImport("Thing", listOf(SlotChoice(1, "Main")), listOf(JobChoice(1, "Plate")))).read(Project.serializer())
  private suspend fun TestServer.seam(project: Project, name: String, corner: SeamCorner?, occurrence: Int = 1, job: String = "Plate") =
    send("/projects/${project.id}/seams", SaveJobSeam.serializer(), SaveJobSeam(job, name, occurrence, corner), put = true)
  private suspend fun TestServer.fetch(project: Project) = client.get("/api/v1/projects/${project.id}").read(Project.serializer())

  /** Gives the project a printer, material, color and recipe, so that it can be packaged. */
  private suspend fun TestServer.makeReady(project: Project) {
    fun preset(kind: PresetKind, flattened: String) =
      graph.settings.savePreset(SavePreset(kind, kind.name, "bambu", "2", JsonObject(emptyMap()), Json.parseToJsonElement(flattened).jsonObject)).preset.id
    val printer = graph.settings.savePrinter(null, SavePrinter("P2S", "Bambu Lab P2S", preset(PresetKind.MACHINE, """{"name":"m","nozzle_diameter":["0.4"]}""")))!!
    val pla = graph.settings.saveMaterial(null, SaveMaterial("PLA", "PLA", mapOf(printer.id to preset(PresetKind.FILAMENT, """{"name":"f","filament_extruder_variant":["Std"]}"""))))!!
    val recipe = graph.settings.saveRecipe(null, SaveRecipe("Case", mapOf(printer.id to preset(PresetKind.PROCESS, """{"name":"p"}"""))))!!
    val black = graph.options.createColor(SaveColor("Black", "#000000", pla.id))
    send("/projects/${project.id}/options", SaveOptions.serializer(), SaveOptions(listOf(ProjectOption("Color", OptionKind.COLOR, slot = "Main", materials = listOf(pla.id), defaultColor = black.id))), put = true)
    send("/projects/${project.id}/recipes", SaveJobRecipes.serializer(), SaveJobRecipes(mapOf("Plate" to recipe.id)), put = true)
  }
  private suspend fun TestServer.build(project: Project) =
    send("/projects/${project.id}/jobs/${project.versions.last().jobs.single().id}/package", ResolveRequest.serializer(), ResolveRequest()).read(JobPackage.serializer())
  private suspend fun TestServer.file(hash: String) = ZipIo.read(client.get("/api/v1/files/$hash").readRawBytes())
  private fun ThreeMfArchive.painted(id: Int) = Regex("paint_seam=\"4\"").findAll(text("3D/Objects/$id.model")!!).count()

  @Test
  fun `a job lists its objects, each with its outline and how it sits on the plate`() = withServer {
    val objects = project().versions.single().jobs.single().objects

    assertEquals(listOf("Clip" to 1, "Clip" to 2, "Body" to 1), objects.map { it.name to it.occurrence })
    val clip = assertNotNull(objects.first().shape)
    assertEquals(listOf(-40.0, -25.0, 0.0) to listOf(40.0, 25.0, 10.0), clip.low to clip.high)
    assertTrue(clip.upright && clip.outline.size >= 8)
    val tip = clip.corners.first { it.corner == SeamCorner.HIGH_X_LOW_Y }.at
    assertEquals(32 + 8 * cos(PI / 4), tip.x, 0.01)
    // A quarter turn on the plate takes its own low-x, low-y corner to the front right.
    assertEquals(listOf("front right", "back right", "front left", "back left"), SeamCorner.entries.map(clip::words))
    assertEquals(listOf("front left", "front right", "back left", "back right"), SeamCorner.entries.map(objects.last().shape!!::words))
    assertEquals(listOf(85.0, 20.0, 10.0), clip.onPlate(-40.0, -25.0, 10.0))
  }

  @Test
  fun `a file without geometry still has its objects, and no outlines`() = withServer {
    assertEquals(listOf("Clip" to null, "Clip" to null, "Body" to null), project(upload(geometry = false)).versions.single().jobs.single().objects.map { it.name to it.shape })
  }

  @Test
  fun `a corner is chosen, changed and cleared, for one object at a time`() = withServer {
    val project = project()
    assertEquals(emptyList(), project.seams)

    seam(project, "Clip", SeamCorner.LOW_X_LOW_Y, occurrence = 2)
    seam(project, "Body", SeamCorner.LOW_X_LOW_Y)
    val answer = seam(project, "Body", SeamCorner.HIGH_X_HIGH_Y).read(Project.serializer())
    val both = listOf(JobSeam("Plate", "Body", 1, SeamCorner.HIGH_X_HIGH_Y), JobSeam("Plate", "Clip", 2, SeamCorner.LOW_X_LOW_Y))
    assertEquals(both, answer.seams)
    assertEquals(both, fetch(project).seams)

    assertEquals(both.take(1), seam(project, "Clip", null, occurrence = 2).read(Project.serializer()).seams)
    // Clearing what was never chosen changes nothing.
    assertEquals(HttpStatusCode.OK, seam(project, "Clip", null).status)
  }

  @Test
  fun `a corner for a job or object that is not there is refused`() = withServer {
    val project = project()
    suspend fun refused(response: HttpResponse) = response.also { assertEquals(HttpStatusCode.UnprocessableEntity, it.status) }.read(ApiError.serializer()).error

    assertEquals("this project has no plate named 'Nope'", refused(seam(project, "Body", SeamCorner.LOW_X_LOW_Y, job = "Nope")))
    assertEquals("plate 'Plate' has no object named 'Lid'", refused(seam(project, "Lid", SeamCorner.LOW_X_LOW_Y)))
    assertEquals("plate 'Plate' has no object number 3 named 'Clip'", refused(seam(project, "Clip", SeamCorner.LOW_X_LOW_Y, occurrence = 3)))
    assertEquals("plate 'Plate' has no object named 'Lid'", refused(seam(project, "Lid", null)))
    assertEquals(emptyList(), fetch(project).seams)
  }

  @Test
  fun `corners carry over to a new version, and one that lost its object says so and can be cleared`() = withServer {
    val project = project()
    seam(project, "Clip", SeamCorner.LOW_X_HIGH_Y)
    seam(project, "Body", SeamCorner.LOW_X_LOW_Y)

    val added = send("/projects/${project.id}/versions", AddVersion.serializer(), AddVersion(draft(upload(third = "Tray")), listOf(SlotChoice(1, "Main")), listOf(JobChoice(1, "Plate")))).read(AddedVersion.serializer())

    assertEquals(listOf("Body", "Clip"), added.project.seams.map { it.objectName })
    assertTrue("a seam corner is chosen for object 'Body' of plate 'Plate', which this version does not have" in added.toFix, "${added.toFix}")
    assertTrue(added.toFix.none { "'Clip'" in it })
    // Only the version that prints has outlines.
    assertEquals(listOf(0, 3), added.project.versions.map { version -> version.jobs.single().objects.count { it.shape != null } })
    assertEquals(HttpStatusCode.OK, seam(project, "Tray", SeamCorner.LOW_X_LOW_Y).status)
    assertEquals(listOf("Clip", "Tray"), seam(project, "Body", null).read(Project.serializer()).seams.map { it.objectName })
  }

  @Test
  fun `the job file is painted at the chosen corner, and is another file for another corner`() = withServer {
    val project = project()
    makeReady(project)
    val template = file(project.versions.single().templateFile)

    val plain = build(project)
    for (id in 1..3) assertContentEquals(template["3D/Objects/$id.model"], file(plain.file)["3D/Objects/$id.model"])

    seam(project, "Body", SeamCorner.LOW_X_LOW_Y)
    val one = build(project)
    seam(project, "Body", SeamCorner.HIGH_X_LOW_Y)
    val other = build(project)
    assertEquals(emptyList(), one.warnings)
    // Four faces of ten at the corner, two triangles each; the first clip keeps the owner's own paint.
    assertEquals(listOf(1, 0, 8), (1..3).map { file(one.file).painted(it) })
    assertEquals(3, setOf(plain.file, one.file, other.file).size)
    assertNotEquals(file(one.file).text("3D/Objects/3.model"), file(other.file).text("3D/Objects/3.model"))

    // The first clip's own paint gives way once a corner is chosen for it.
    seam(project, "Clip", SeamCorner.LOW_X_LOW_Y)
    assertEquals(8, file(build(project).file).painted(1))
    seam(project, "Clip", null)
    seam(project, "Body", null)
    assertEquals(plain.file, build(project).file)
  }

  @Test
  fun `a corner that cannot be painted is a warning, and the job is still built`() = withServer {
    val project = project()
    makeReady(project)
    val plain = build(project)
    seam(project, "Clip", SeamCorner.LOW_X_LOW_Y, occurrence = 2)

    val pkg = build(project)

    assertEquals(listOf("The seam of Clip was not moved to the chosen corner: no surface there faces out of the corner."), pkg.warnings)
    assertEquals(plain.file, pkg.file)
  }

  @Test
  fun `deleting a project takes its corners with it`() = withServer {
    val project = project()
    seam(project, "Body", SeamCorner.LOW_X_LOW_Y)

    assertEquals(HttpStatusCode.NoContent, client.delete("/api/v1/projects/${project.id}").status)
    assertNull(graph.projects.get(project.id))
    assertEquals(emptyList(), graph.seams.of(project.id))
  }
}
