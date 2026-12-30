package app.printdesk.server

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.getAllRoutes
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class OpenApiTest {

  private val document = OpenApi.document()
  private fun schema(name: String) = document["components"]!!.jsonObject["schemas"]!!.jsonObject[name]!!.jsonObject

  /** Every API route the server really has, as "METHOD /path". */
  private fun realRoutes(): Set<String> {
    val dir = Files.createTempDirectory("printdesk-test").toFile()
    val graph = ServerGraph(Config(dir, 0))
    var routes = emptySet<String>()
    try {
      testApplication {
        application {
          printdesk(graph)
          routes = routing { }.getAllRoutes().map { it.toString() }.mapNotNull { text ->
            val method = Regex("\\(method:([A-Z]+)\\)").find(text)?.groupValues?.get(1) ?: return@mapNotNull null
            val path = text.split('/').filter { it.isNotEmpty() && !it.startsWith("(") }.joinToString("/", prefix = "/")
            "$method $path"
          }.toSet()
        }
        startApplication()
      }
    } finally {
      graph.close()
      dir.deleteRecursively()
    }
    return routes
  }

  @Test
  fun `the document lists exactly the API routes the server has`() {
    // The sign-in redirects under /auth are for browsers, not clients; only /auth/options is described.
    val real = realRoutes().filter { it.substringAfter(' ').startsWith("/api/v1/") || it == "GET /auth/options" }.toSet()
    val described = OpenApi.operations.map { "${it.method} ${it.path}" }.toSet()

    assertTrue(real.size > 30, "route discovery found only $real")
    assertEquals(emptySet(), real - described, "routes missing from OpenApi.operations")
    assertEquals(emptySet(), described - real, "operations with no route")
  }

  @Test
  fun `the stored copy in docs is current`() {
    val stored = File("../docs/openapi.json")

    assertTrue(stored.isFile, "docs/openapi.json is missing")
    assertEquals(
      OpenApi.text(), stored.readText(),
      "docs/openapi.json is stale. Regenerate it: ./gradlew :server:installDist && server/build/install/printdesk/bin/printdesk openapi > docs/openapi.json",
    )
  }

  @Test
  fun `the server serves the document to signed-in callers only`() = withServer {
    assertEquals(OpenApi.text(), client.get("/api/v1/openapi.json").bodyAsText())
    assertEquals(HttpStatusCode.Unauthorized, anonymous.get("/api/v1/openapi.json").status)
  }

  @Test
  fun `types are described from the model, with nullable fields, lists, maps and enums`() {
    val project = schema("Project")
    val color = schema("Color")
    val option = schema("ProjectOption")

    assertEquals("#/components/schemas/ProjectVersion", project["properties"]!!.jsonObject["versions"]!!.jsonObject["items"]!!.jsonObject["\$ref"]!!.jsonPrimitive.content)
    assertEquals("string", project["properties"]!!.jsonObject["jobRecipes"]!!.jsonObject["additionalProperties"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    assertEquals(listOf("string", "null"), color["properties"]!!.jsonObject["materialId"]!!.jsonObject["anyOf"]!!.jsonArray.map { (it as JsonObject)["type"]!!.jsonPrimitive.content })
    assertEquals("#/components/schemas/OptionKind", option["properties"]!!.jsonObject["kind"]!!.jsonObject["\$ref"]!!.jsonPrimitive.content)
    assertEquals(listOf("SHAPE", "COLOR"), schema("OptionKind")["enum"]!!.jsonArray.map { it.jsonPrimitive.content })
    assertEquals(true, schema("PresetVersion")["properties"]!!.jsonObject["flattened"]!!.jsonObject["additionalProperties"]!!.jsonPrimitive.content.toBoolean())
    assertTrue("ready" in schema("Resolution")["properties"]!!.jsonObject)
  }

  @Test
  fun `an operation's answers follow its shape`() {
    val paths = document["paths"]!!.jsonObject
    val confirm = paths["/api/v1/imports/{id}/confirm"]!!.jsonObject["post"]!!.jsonObject
    val upload = paths["/api/v1/imports"]!!.jsonObject["post"]!!.jsonObject
    val revoke = paths["/api/v1/tokens/{id}"]!!.jsonObject["delete"]!!.jsonObject

    assertEquals(setOf("201", "400", "401", "404", "409", "422"), confirm["responses"]!!.jsonObject.keys)
    assertEquals("#/components/schemas/ConfirmImport", confirm["requestBody"]!!.jsonObject["content"]!!.jsonObject["application/json"]!!.jsonObject["schema"]!!.jsonObject["\$ref"]!!.jsonPrimitive.content)
    assertTrue("application/octet-stream" in upload["requestBody"]!!.jsonObject["content"]!!.jsonObject)
    assertEquals(listOf("name" to "query"), upload["parameters"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content to it.jsonObject["in"]!!.jsonPrimitive.content })
    assertEquals("postImportsByIdConfirm", confirm["operationId"]!!.jsonPrimitive.content)
    val ids = paths.values.flatMap { it.jsonObject.values }.map { it.jsonObject["operationId"]!!.jsonPrimitive.content }
    assertEquals(ids.size, ids.toSet().size, "operation ids must be unique")
    assertTrue("content" !in revoke["responses"]!!.jsonObject["204"]!!.jsonObject)
    assertEquals(Json.parseToJsonElement(OpenApi.text()), document)
  }
}
