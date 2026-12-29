package app.printdesk.server

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.printdesk.model.ApiError
import app.printdesk.model.ConfirmImport
import app.printdesk.server.db.PrintdeskDb
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import java.io.File
import java.util.Properties

/** Where state lives. Everything is under one folder so one backup path covers it (D17). */
data class Config(val dataDir: File, val port: Int) {
  companion object {
    fun fromEnv(env: Map<String, String> = System.getenv()) = Config(
      dataDir = File(env["PRINTDESK_DATA_DIR"] ?: "data"),
      port = env["PRINTDESK_PORT"]?.toIntOrNull() ?: 8080,
    )
  }
}

/** The server's long-lived objects, wired by hand for now. */
class ServerGraph(config: Config, clock: () -> Long = System::currentTimeMillis) {
  private val driver = run {
    File(config.dataDir, "db").mkdirs()
    val properties = Properties().apply { setProperty("foreign_keys", "true") }
    JdbcSqliteDriver("jdbc:sqlite:${File(config.dataDir, "db/printdesk.db").path}", properties, PrintdeskDb.Schema)
  }
  val db = PrintdeskDb(driver)
  val files = FileStore(File(config.dataDir, "files"), db, clock)
  val imports = Imports(db, files, clock)
  val projects = Projects(db, clock)

  fun close() = driver.close()
}

/** Largest upload accepted. Slicer projects in the owner's library top out well under 1 MB. */
private const val MAX_UPLOAD_BYTES = 64 * 1024 * 1024

fun Application.printdesk(graph: ServerGraph) {
  install(ContentNegotiation) { json() }
  install(StatusPages) {
    exception<InvalidConfirmationException> { call, cause ->
      call.respond(HttpStatusCode.UnprocessableEntity, ApiError(cause.message ?: "the answers do not fit the import"))
    }
    exception<AlreadyConfirmedException> { call, cause ->
      call.respond(HttpStatusCode.Conflict, ApiError(cause.message ?: "already confirmed"))
    }
    exception<io.ktor.server.plugins.BadRequestException> { call, _ ->
      call.respond(HttpStatusCode.BadRequest, ApiError("the request body could not be read"))
    }
    exception<NotASlicerFileException> { call, cause ->
      call.respond(HttpStatusCode.UnprocessableEntity, ApiError(cause.message ?: "not a slicer file"))
    }
  }

  routing {
    get("/healthz") { call.respondText("ok") }

    route("/api/v1") {
      post("/imports") {
        val name = call.request.queryParameters["name"]?.takeIf { it.isNotBlank() }
          ?: return@post call.respond(HttpStatusCode.BadRequest, ApiError("give the file's name as ?name="))
        val length = call.request.headers["Content-Length"]?.toLongOrNull()
        if (length != null && length > MAX_UPLOAD_BYTES) {
          return@post call.respond(HttpStatusCode.PayloadTooLarge, ApiError("uploads are limited to ${MAX_UPLOAD_BYTES / 1024 / 1024} MB"))
        }
        val bytes = call.receive<ByteArray>()
        if (bytes.size > MAX_UPLOAD_BYTES) {
          return@post call.respond(HttpStatusCode.PayloadTooLarge, ApiError("uploads are limited to ${MAX_UPLOAD_BYTES / 1024 / 1024} MB"))
        }
        call.respond(HttpStatusCode.Created, graph.imports.create(name, bytes))
      }

      get("/imports") { call.respond(graph.imports.list()) }

      get("/imports/{id}") {
        val draft = graph.imports.get(call.parameters["id"].orEmpty())
          ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("no such import"))
        call.respond(draft)
      }

      post("/imports/{id}/confirm") {
        val project = graph.projects.confirm(call.parameters["id"].orEmpty(), call.receive<ConfirmImport>())
          ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("no such import"))
        call.respond(HttpStatusCode.Created, project)
      }

      get("/projects") { call.respond(graph.projects.list()) }

      get("/projects/{id}") {
        val project = graph.projects.get(call.parameters["id"].orEmpty())
          ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("no such project"))
        call.respond(project)
      }

      get("/files/{hash}") {
        val bytes = graph.files.get(call.parameters["hash"].orEmpty())
          ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("no such file"))
        call.respondBytes(bytes, ContentType.Application.OctetStream)
      }
    }
  }
}
