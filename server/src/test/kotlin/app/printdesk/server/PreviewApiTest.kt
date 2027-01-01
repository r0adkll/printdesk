package app.printdesk.server

import app.printdesk.model.ApiError
import app.printdesk.model.Color
import kotlin.test.assertNotNull
import app.printdesk.model.AddVersion
import app.printdesk.model.ConfirmImport
import app.printdesk.model.ImportDraft
import app.printdesk.model.JobChoice
import app.printdesk.model.OptionKind
import app.printdesk.model.PreviewRequest
import app.printdesk.model.Project
import app.printdesk.model.ProjectOption
import app.printdesk.model.SaveColor
import app.printdesk.model.SaveOptions
import app.printdesk.model.SlotChoice
import app.printdesk.threemf.ThreeMfArchive
import app.printdesk.threemf.ZipIo
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

class PreviewApiTest {

  /** A box from (x0, y0, z0) to (x1, y1, z1) as a 3mf mesh object. */
  private fun box(id: Int, x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int): String {
    val corners = listOf(x0 to y0, x1 to y0, x1 to y1, x0 to y1).flatMap { (x, y) -> listOf(Triple(x, y, z0), Triple(x, y, z1)) }
    val faces = listOf(0 to 2 to 4, 0 to 4 to 6, 1 to 5 to 3, 1 to 7 to 5, 0 to 1 to 3, 0 to 3 to 2, 2 to 3 to 5, 2 to 5 to 4, 4 to 5 to 7, 4 to 7 to 6, 6 to 7 to 1, 6 to 1 to 0)
    return """<object id="$id" type="model"><mesh><vertices>""" +
      corners.joinToString("") { (x, y, z) -> """<vertex x="$x" y="$y" z="$z"/>""" } + "</vertices><triangles>" +
      faces.joinToString("") { (ab, c) -> """<triangle v1="${ab.first}" v2="${ab.second}" v3="$c"/>""" } + "</triangles></mesh></object>"
  }

  /**
   * A 40 mm square slab, 2 mm thick. A logo is inlaid flush in its underside near one corner, and
   * a cap sits flush in its top near the opposite corner. The whole object is placed off the origin.
   */
  private val upload = ZipIo.write(
    ThreeMfArchive(
      linkedMapOf(
        ThreeMfArchive.PROJECT_SETTINGS to """{"filament_settings_id":["a","b","c"],"filament_colour":["#111111","#222222","#333333"]}""".encodeToByteArray(),
        ThreeMfArchive.MODEL_SETTINGS to """
          <config>
            <object id="5"><metadata key="name" value="Lid"/><metadata key="extruder" value="1"/>
              <part id="1" subtype="normal_part"><metadata key="name" value="Lid"/></part>
              <part id="2" subtype="normal_part"><metadata key="name" value="Logo"/><metadata key="extruder" value="2"/></part>
              <part id="3" subtype="normal_part"><metadata key="name" value="Cap"/><metadata key="extruder" value="3"/></part>
            </object>
            <plate><metadata key="plater_id" value="1"/><model_instance><metadata key="object_id" value="5"/></model_instance></plate>
            <plate><metadata key="plater_id" value="2"/><model_instance><metadata key="object_id" value="9"/></model_instance></plate>
          </config>
        """.trimIndent().encodeToByteArray(),
        "3D/3dmodel.model" to """
          <model xmlns:p="x"><resources>
            <object id="5" type="model"><components>
              <component p:path="/3D/Objects/parts.model" objectid="1" transform="1 0 0 0 1 0 0 0 1 0 0 0"/>
              <component p:path="/3D/Objects/parts.model" objectid="2" transform="1 0 0 0 1 0 0 0 1 4 4 0"/>
              <component p:path="/3D/Objects/parts.model" objectid="3" transform="1 0 0 0 1 0 0 0 1 28 28 1"/>
            </components></object>
          </resources>
          <build><item objectid="5" transform="1 0 0 0 1 0 0 0 1 100 200 0"/></build></model>
        """.trimIndent().encodeToByteArray(),
        "3D/Objects/parts.model" to ("<model><resources>" + box(1, 0, 0, 0, 40, 40, 2) + box(2, 0, 0, 0, 8, 8, 1) + box(3, 0, 0, 0, 8, 8, 1) + "</resources></model>").encodeToByteArray(),
      ),
    ),
  )

  private suspend fun <T> HttpResponse.read(serializer: KSerializer<T>): T = Json.decodeFromString(serializer, bodyAsText())
  private suspend fun <T> TestServer.send(put: Boolean, path: String, serializer: KSerializer<T>, body: T): HttpResponse {
    val text = Json.encodeToString(serializer, body)
    return if (put) client.put("/api/v1$path") { contentType(ContentType.Application.Json); setBody(text) }
    else client.post("/api/v1$path") { contentType(ContentType.Application.Json); setBody(text) }
  }

  private class Scene(val server: TestServer, val project: Project, val colors: Map<String, Color>) {
    val job get() = project.versions.single().jobs.first()
  }

  /** Lid red by default (blue offered), logo green; the cap's slot has no colour option. */
  private fun scene(block: suspend Scene.() -> Unit) = withServer {
    val draft = client.post("/api/v1/imports?name=lid.3mf") { setBody(upload) }.read(ImportDraft.serializer())
    val project = send(false, "/imports/${draft.id}/confirm", ConfirmImport.serializer(), ConfirmImport("Lid", listOf(SlotChoice(1, "Body"), SlotChoice(2, "Logo"), SlotChoice(3, "Cap")), listOf(JobChoice(1, "Lid")))).read(Project.serializer())
    val colors = listOf("Red" to "#FF0000", "Green" to "#00FF00", "Blue" to "#0000FF").associate { (name, hex) ->
      name to send(false, "/colors", SaveColor.serializer(), SaveColor(name, hex)).read(Color.serializer())
    }
    val options = listOf(
      ProjectOption("Body color", OptionKind.COLOR, slot = "Body", allowedColors = listOf(colors.getValue("Red").id, colors.getValue("Blue").id), defaultColor = colors.getValue("Red").id),
      ProjectOption("Logo color", OptionKind.COLOR, slot = "Logo", allowedColors = listOf(colors.getValue("Green").id), defaultColor = colors.getValue("Green").id),
    )
    send(true, "/projects/${project.id}/options", SaveOptions.serializer(), SaveOptions(options))
    Scene(this, project, colors).block()
  }

  private suspend fun Scene.picture(request: PreviewRequest, path: String = "/projects/${project.id}/jobs/${job.id}/preview"): BufferedImage {
    val response = server.send(false, path, PreviewRequest.serializer(), request)
    assertEquals(HttpStatusCode.OK, response.status)
    assertEquals(ContentType.Image.PNG, response.contentType())
    return ImageIO.read(response.readRawBytes().inputStream())
  }

  /** The colour family at a point given in the slab's own millimetres, as seen from above. */
  private fun BufferedImage.at(x: Double, y: Double, mirrored: Boolean = false): String {
    val scale = width * 0.88 / 40
    val margin = width * 0.06
    val px = (margin + (if (mirrored) 40 - x else x) * scale).toInt()
    val py = (margin + (40 - y) * scale).toInt()
    val argb = getRGB(px, py)
    if (argb ushr 24 == 0) return "nothing"
    val r = argb shr 16 and 0xFF; val g = argb shr 8 and 0xFF; val b = argb and 0xFF
    return when {
      r > 100 && g < 60 && b < 60 -> "red"
      g > 100 && r < 60 && b < 60 -> "green"
      b > 100 && r < 60 && g < 60 -> "blue"
      abs(r - g) < 12 && abs(g - b) < 12 -> "gray"
      else -> "#%02x%02x%02x".format(r, g, b)
    }
  }
  private fun abs(n: Int) = kotlin.math.abs(n)

  @Test
  fun `from above, a part flush in the top shows and one flush in the underside does not`() = scene {
    val image = picture(PreviewRequest(face = "top"))

    assertEquals("red", image.at(20.0, 20.0))
    assertEquals("gray", image.at(32.0, 32.0)) // the cap, whose slot has no colour yet
    // The logo is underneath. These points lie exactly on the edge the slab's two top triangles
    // share, where a careless renderer leaves a crack and the logo shows through.
    for (p in listOf(6.0, 8.0, 10.0)) assertEquals("red", image.at(p, p), "at $p")
    assertEquals("nothing", image.getRGB(2, 2).let { if (it ushr 24 == 0) "nothing" else "something" })
  }

  @Test
  fun `from underneath, the underside shows, mirrored the way it looks in the hand`() = scene {
    val image = picture(PreviewRequest(face = "bottom"))

    assertEquals("green", image.at(8.0, 8.0, mirrored = true))
    assertEquals("red", image.at(8.0, 8.0)) // not where it would be without mirroring
    assertEquals("red", image.at(32.0, 32.0, mirrored = true)) // the cap is on the other side
  }

  @Test
  fun `the same drawing is recoloured for other choices`() = scene {
    val blue = picture(PreviewRequest(face = "bottom", choices = mapOf("Body color" to colors.getValue("Blue").id)))

    assertEquals("blue", blue.at(20.0, 20.0, mirrored = true))
    assertEquals("green", blue.at(8.0, 8.0, mirrored = true))
  }

  @Test
  fun `with no face asked for, both sides showing the same number of slots, the top is used`() = scene {
    assertEquals("gray", picture(PreviewRequest()).at(32.0, 32.0))
  }

  @Test
  fun `the project's picture is its job that shows the most`() = scene {
    val image = picture(PreviewRequest(), "/projects/${project.id}/preview")

    assertEquals("red", image.at(20.0, 20.0))
    assertTrue(image.width == image.height && image.width >= 512)
  }

  @Test
  fun `a job's geometry is sent a part at a time with the slot it fills`() = scene {
    val answer = server.client.get("/api/v1/projects/${project.id}/jobs/${job.id}/mesh")
    assertEquals(HttpStatusCode.OK, answer.status)

    val parts = app.printdesk.model.MeshPack.decode(answer.readRawBytes())
    val slots = project.versions.single().slots.map { it.id }.toSet()
    assertEquals(job.parts.size, parts.size)
    assertTrue(parts.all { it.slotId in slots && it.vertices.isNotEmpty() && it.triangles.size % 3 == 0 })
    assertEquals(job.parts.map { it.slotId }.toSet(), parts.map { it.slotId }.toSet())
    assertEquals(HttpStatusCode.NotFound, server.client.get("/api/v1/projects/${project.id}/jobs/nope/mesh").status)
  }

  @Test
  fun `a plate of an earlier version can still be shown, as a job made from it prints that one`() = scene {
    val draft = server.client.post("/api/v1/imports?name=lid.3mf") { setBody(upload) }.read(ImportDraft.serializer())
    val answers = AddVersion(draft.id, listOf(SlotChoice(1, "Body"), SlotChoice(2, "Logo"), SlotChoice(3, "Cap")), listOf(JobChoice(1, "Lid")))
    assertNotNull(server.graph.projects.addVersion(project, answers))

    val answer = server.client.get("/api/v1/projects/${project.id}/jobs/${job.id}/mesh")

    assertEquals(HttpStatusCode.OK, answer.status)
    assertEquals(job.parts.size, app.printdesk.model.MeshPack.decode(answer.readRawBytes()).size)
  }

  @Test
  fun `a wrong face, choice, job or project is refused`() = scene {
    val base = "/projects/${project.id}/jobs/${job.id}/preview"

    val face = server.send(false, base, PreviewRequest.serializer(), PreviewRequest(face = "left"))
    assertEquals(HttpStatusCode.UnprocessableEntity, face.status)
    assertEquals("face must be 'top' or 'bottom'", face.read(ApiError.serializer()).error)
    assertEquals(HttpStatusCode.UnprocessableEntity, server.send(false, base, PreviewRequest.serializer(), PreviewRequest(choices = mapOf("Body color" to "nope"))).status)
    assertEquals(HttpStatusCode.NotFound, server.send(false, "/projects/${project.id}/jobs/nope/preview", PreviewRequest.serializer(), PreviewRequest()).status)
    assertEquals(HttpStatusCode.NotFound, server.send(false, "/projects/nope/preview", PreviewRequest.serializer(), PreviewRequest()).status)
  }
}
