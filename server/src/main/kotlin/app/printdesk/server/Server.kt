package app.printdesk.server

import app.printdesk.engine.SlicerEngines
import app.printdesk.engine.printFileName
import app.printdesk.engine.slicerEngines
import app.printdesk.live.LiveMessage
import app.printdesk.model.AddCatalogColors
import app.printdesk.model.AddVersion
import app.printdesk.model.AddedVersion
import app.printdesk.model.Adjustments
import app.printdesk.model.ApiError
import app.printdesk.model.ConfirmImport
import app.printdesk.model.CreatePrintJob
import app.printdesk.model.CreateToken
import app.printdesk.model.JobPrint
import app.printdesk.model.Me
import app.printdesk.model.EstimateRequest
import app.printdesk.model.PreviewRequest
import app.printdesk.model.PrintJob
import app.printdesk.model.Project
import app.printdesk.model.ReportSlice
import app.printdesk.model.ReportSliceFailure
import app.printdesk.model.ResolveRequest
import app.printdesk.model.SaveColor
import app.printdesk.model.SignInOptions
import app.printdesk.model.SaveColorway
import app.printdesk.model.SaveJobRecipes
import app.printdesk.model.SaveJobSeam
import app.printdesk.model.SaveMaterial
import app.printdesk.model.SavePreset
import app.printdesk.model.SavePrintJob
import app.printdesk.model.SavePrintMachine
import app.printdesk.model.SavePrintStatus
import app.printdesk.model.SavePrinter
import app.printdesk.model.SaveRecipe
import app.printdesk.model.SaveOptions
import app.printdesk.model.SaveProjectName
import app.printdesk.model.SaveProjectOrder
import app.printdesk.model.SaveSlicing
import app.printdesk.model.ServerSlicer
import app.printdesk.model.SliceOn
import app.printdesk.model.SliceRecord
import app.printdesk.model.SlicerId
import app.printdesk.model.plateForFile
import app.printdesk.server.db.PrintdeskDb
import app.printdesk.status.LanSending
import app.printdesk.status.MachineNotRead
import app.printdesk.status.SaveLanSending
import app.printdesk.status.SaveMachine
import app.printdesk.status.SendOverLan
import app.printdesk.status.TestMachine
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.bearer
import io.ktor.server.auth.principal
import io.ktor.server.auth.session
import io.ktor.server.http.content.LocalFileContent
import io.ktor.server.http.content.react
import io.ktor.server.http.content.singlePageApplication
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.sessions.SessionTransportTransformerEncrypt
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.clear
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.LocalTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/** Where state lives and how people sign in. All state is under one folder so one backup path covers it (D17). */
data class Config(
  val dataDir: File,
  val port: Int,
  /** The address people reach the server at; sign-in redirects come back to it. */
  val publicUrl: String = "http://localhost:$port",
  /** Null leaves browser sign-in off; API tokens still work. */
  val oidc: OidcConfig? = null,
  /** When the nightly database snapshot is taken, in the server's time zone. Null turns it off. */
  val snapshotAt: LocalTime? = null,
  /** Where the filament catalog is downloaded from. Null means the server never fetches it. */
  val catalogUrl: String? = null,
  /** Encrypts the machines' access codes. Without a key everything else still works (D96). */
  val secrets: Secrets = Secrets.fromText(null),
  /** Where the slicers are (D115). The image has them here; anywhere else there are none, unless someone puts them there. */
  val slicersDir: File = File("/opt/slicers"),
  /** Where a slicer works: room for a few hundred MB, emptied after each slice. */
  val scratchDir: File = dataDir,
  /** How long one slice can take. */
  val sliceTimeout: Duration = 30.minutes,
) {
  companion object {
    fun fromEnv(env: Map<String, String> = System.getenv()): Config {
      val port = env["PRINTDESK_PORT"]?.toIntOrNull() ?: 8080
      val issuer = env["PRINTDESK_OIDC_ISSUER"]?.takeIf { it.isNotBlank() }
      val oidc = issuer?.let {
        fun required(key: String) = env[key]?.takeIf(String::isNotBlank)
          ?: throw IllegalStateException("$key must be set when PRINTDESK_OIDC_ISSUER is")
        val allowed = required("PRINTDESK_OIDC_ALLOWED").split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        check(allowed.isNotEmpty()) { "PRINTDESK_OIDC_ALLOWED must name at least one email, username or subject" }
        OidcConfig(it, required("PRINTDESK_OIDC_CLIENT_ID"), required("PRINTDESK_OIDC_CLIENT_SECRET"), allowed)
      }
      return Config(
        dataDir = File(env["PRINTDESK_DATA_DIR"] ?: "data"),
        port = port,
        publicUrl = env["PRINTDESK_PUBLIC_URL"]?.takeIf { it.isNotBlank() } ?: "http://localhost:$port",
        oidc = oidc,
        snapshotAt = Snapshots.parseTime(env["PRINTDESK_SNAPSHOT_AT"]),
        catalogUrl = when (val set = env["PRINTDESK_CATALOG_URL"]?.trim()) {
          null, "" -> Catalog.DEFAULT_URL
          "off" -> null
          else -> set
        },
        secrets = Secrets.fromText(env[Secrets.VARIABLE]),
        slicersDir = File(env["PRINTDESK_SLICERS_DIR"]?.takeIf { it.isNotBlank() } ?: "/opt/slicers"),
        scratchDir = File(env["PRINTDESK_SCRATCH_DIR"]?.takeIf { it.isNotBlank() } ?: env["PRINTDESK_DATA_DIR"] ?: "data"),
        sliceTimeout = env["PRINTDESK_SLICE_TIMEOUT_MINUTES"]?.takeIf { it.isNotBlank() }?.let { text ->
          (text.trim().toIntOrNull()?.takeIf { it > 0 } ?: throw IllegalStateException("PRINTDESK_SLICE_TIMEOUT_MINUTES must be a whole number of minutes; got '$text'")).minutes
        } ?: 30.minutes,
      )
    }
  }
}

/** The server's long-lived objects, wired by hand for now. */
class ServerGraph(
  val config: Config,
  val clock: () -> Long = System::currentTimeMillis,
  /** Used to talk to the sign-in provider; tests pass a fake. */
  http: HttpClient? = null,
  /** Downloads the filament catalog; tests pass a fake. Left out, it is fetched from the configured address. */
  catalogFetch: (() -> ByteArray)? = null,
  /** Reads printers over the network; tests pass one that leads to a fake printer. */
  printerStatus: PrinterStatusSource = MqttPrinterStatus(stepTimeout = 5.seconds, now = clock),
  watchTiming: WatchTiming = WatchTiming(),
  /** Everyone told of changes as they happen (D108). */
  val live: LiveHub = LiveHub(clock),
  /** What slices (D115); tests pass fakes. Left out, it is the slicers found on this computer. */
  slicers: SlicerEngines? = null,
  /** Puts files on printers (D116); tests pass one that leads to a fake printer. */
  printerFiles: PrinterFiles = FtpsPrinterFiles(),
  lanTiming: LanTiming = LanTiming(),
  /** Looks through printers' cameras (D121); tests pass one that leads to fake cameras. */
  cameraSource: CameraSource = PrinterCameras(),
  cameraTiming: CameraTiming = CameraTiming(),
  cameraLimits: CameraLimits = CameraLimits(),
) {
  private val driver = openDatabase(File(config.dataDir, "db/printdesk.db"))
  private val ownedHttp = if (http == null && config.oidc != null) HttpClient(CIO) else null

  val db = PrintdeskDb(driver)
  val files = FileStore(File(config.dataDir, "files"), db, clock)
  val imports = Imports(db, files, clock)
  val projects = Projects(db, clock)
  val settings = Settings(db, clock).also { projects.settings = it }
  val options = Options(db, clock, settings).also { projects.options = it; settings.materialUse = it::materialUse }
  val seams = Seams(db, files).also { projects.seams = it }
  val printJobs = PrintJobs(db, clock, projects, options, settings, changed = ::jobChanged)
  val packages = Packages(db, files, options, settings, seams)
  val slicedFiles = SlicedFiles(File(config.dataDir, "sliced"), db, printJobs, clock) { job, project -> live.publish(LiveMessage.JobChanged(job, project)) }
  val slicing: Slicing = run {
    val found = ServerSlicers(config.slicersDir)
    Slicing(
      db, printJobs, projects, settings, packages, files, slicedFiles,
      engines = slicers ?: slicerEngines(found, runner = SlicerProcesses(config.sliceTimeout)),
      versions = (slicers?.ids ?: SlicerId.all).mapNotNull { id -> if (slicers != null) ServerSlicer(id, null) else found.locate(id)?.let { ServerSlicer(id, it.version) } },
      scratch = File(config.scratchDir, "slicing"),
    )
  }
  val previews = Previews(files, options)
  val snapshots = Snapshots(driver, config.dataDir, clock)
  val catalog = Catalog(File(config.dataDir, "catalog"), clock, catalogFetch ?: config.catalogUrl?.let(Catalog::fetcher), settings, options)
  private val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val watch = MachineWatch(
    background, printerStatus, config.secrets, clock, watchTiming,
    changed = { live.publish(LiveMessage.MachineStatusChanged(it)) },
    reported = PrintFollower(printJobs, db, clock)::reported,
  ).also { live.machineStatuses = it::statuses }
  val cameras = Cameras(background, db, watch, config.secrets, cameraSource, clock, cameraTiming, cameraLimits)
  val machines = Machines(db, clock, printerStatus, config.secrets, watch).also { it.changed = cameras::machinesChanged }
  val lanSends = LanSends(background, db, printJobs, slicedFiles, watch, config.secrets, printerFiles, clock, lanTiming) { job, project -> live.publish(LiveMessage.JobChanged(job, project)) }
    .also { printJobs.sending = it::progressOf }

  private fun jobChanged(before: PrintJob?, after: PrintJob?) {
    live.jobChanged(before, after)
    lanSends.jobChanged(before, after)
    if (after == null) slicedFiles.deleteUnused(before?.prints.orEmpty().mapNotNull { it.slice?.fingerprint }.distinct())
    slicing.look()
  }

  /** Deletes a project with its jobs and their sliced files. False when there is no such project. */
  fun deleteProject(id: String): Boolean {
    val sliced = printJobs.filesOfProject(id)
    if (!projects.delete(id)) return false
    slicedFiles.deleteUnused(sliced)
    slicing.look()
    return true
  }

  /** Starts the work that runs on a clock. Not started in tests or for one-off commands. */
  fun startSchedules() {
    config.snapshotAt?.let { snapshots.schedule(background, it) }
    catalog.schedule(background)
    lanSends.afterRestart()
    machines.startWatching()
    slicing.start(background)
  }
  val tokens = Tokens(db, clock)
  val oidc: Oidc? = config.oidc?.let { Oidc(it, config.publicUrl, http ?: ownedHttp!!) }

  /** Signs and encrypts session cookies. Made on first start and kept, so restarts do not sign people out. */
  val sessionKey: ByteArray = run {
    val file = File(config.dataDir, "session.key")
    if (!file.isFile) {
      file.createNewFile()
      // Owner-only before the key is written: anyone who can read it can forge a session.
      file.setReadable(false, false)
      file.setWritable(false, false)
      file.setReadable(true, true)
      file.setWritable(true, true)
      file.writeBytes(ByteArray(64).also(SecureRandom()::nextBytes))
    }
    file.readBytes().also { check(it.size == 64) { "session.key is damaged; delete it to sign everyone out and make a new one" } }
  }

  fun close() {
    // Before the database goes, since what the machines say is written to it.
    runBlocking {
      withTimeoutOrNull(5.seconds) { cameras.stop() }
      withTimeoutOrNull(5.seconds) { watch.stop() }
      withTimeoutOrNull(5.seconds) { slicing.stop() }
    }
    background.cancel()
    ownedHttp?.close()
    driver.close()
  }
}

/** Whoever passed authentication for this request. */
data class Caller(val name: String, val via: Via, val tokenId: String? = null) {
  enum class Via { SESSION, TOKEN }
}

@Serializable
data class UserSession(val subject: String, val name: String, val issuedAtEpochMillis: Long)

/** Kept in a short-lived cookie between leaving for the sign-in provider and coming back. */
@Serializable
data class LoginAttempt(val state: String, val verifier: String)

private const val SESSION_LIFETIME_MILLIS = 30L * 24 * 60 * 60 * 1000

/** Largest upload accepted. Slicer projects in the owner's library top out well under 1 MB. */
private const val MAX_UPLOAD_BYTES = 64 * 1024 * 1024

fun Application.printdesk(graph: ServerGraph) {
  val secure = graph.config.publicUrl.startsWith("https://")
  val encryptKey = MessageDigest.getInstance("SHA-256").digest(graph.sessionKey.copyOfRange(0, 32)).copyOf(16)
  val signKey = graph.sessionKey.copyOfRange(32, 64)

  install(ContentNegotiation) { json() }
  install(WebSockets) {
    pingPeriod = 20.seconds
    timeout = 20.seconds
    // Clients only listen, so nothing long is expected from one.
    maxFrameSize = 4096
    // Without limits, as it is by default, what a slow listener does not take would pile up here
    // instead of in its queue in the hub, where it is noticed.
    channels {
      incoming = bounded(8)
      outgoing = bounded(8)
    }
  }
  install(Sessions) {
    cookie<UserSession>("printdesk_session") {
      cookie.path = "/"
      cookie.httpOnly = true
      cookie.secure = secure
      cookie.extensions["SameSite"] = "Lax"
      cookie.maxAgeInSeconds = SESSION_LIFETIME_MILLIS / 1000
      transform(SessionTransportTransformerEncrypt(encryptKey, signKey))
    }
    cookie<LoginAttempt>("printdesk_login") {
      cookie.path = "/auth"
      cookie.httpOnly = true
      cookie.secure = secure
      cookie.extensions["SameSite"] = "Lax"
      cookie.maxAgeInSeconds = 600
      transform(SessionTransportTransformerEncrypt(encryptKey, signKey))
    }
  }
  install(Authentication) {
    bearer("token") {
      authenticate { credential ->
        graph.tokens.authenticate(credential.token)?.let { Caller(it.name, Caller.Via.TOKEN, it.id) }
      }
    }
    session<UserSession>("session") {
      validate { session ->
        session.takeIf { graph.clock() - it.issuedAtEpochMillis < SESSION_LIFETIME_MILLIS }
          ?.let { Caller(it.name, Caller.Via.SESSION) }
      }
      challenge { call.respond(HttpStatusCode.Unauthorized, ApiError("sign in or send an API token")) }
    }
  }
  install(StatusPages) {
    exception<NotASlicerFileException> { call, cause ->
      call.respond(HttpStatusCode.UnprocessableEntity, ApiError(cause.message ?: "not a slicer file"))
    }
    exception<InvalidConfirmationException> { call, cause ->
      call.respond(HttpStatusCode.UnprocessableEntity, ApiError(cause.message ?: "the answers do not fit the import"))
    }
    exception<InvalidException> { call, cause ->
      call.respond(HttpStatusCode.UnprocessableEntity, ApiError(cause.message ?: "that does not fit this project"))
    }
    exception<InUseException> { call, cause ->
      call.respond(HttpStatusCode.Conflict, ApiError(cause.message ?: "something still uses that"))
    }
    exception<AlreadyConfirmedException> { call, cause ->
      call.respond(HttpStatusCode.Conflict, ApiError(cause.message ?: "already confirmed"))
    }
    exception<ProjectsChangedException> { call, cause ->
      call.respond(HttpStatusCode.Conflict, ApiError(cause.message ?: "the list of projects has changed"))
    }
    exception<PrintNotReadyException> { call, cause ->
      call.respond(HttpStatusCode.Conflict, ApiError(cause.message ?: "the print cannot do that now"))
    }
    exception<BadRequestException> { call, _ ->
      call.respond(HttpStatusCode.BadRequest, ApiError("the request body could not be read"))
    }
    exception<CatalogUnavailable> { call, cause ->
      call.respond(HttpStatusCode.BadGateway, ApiError(cause.message ?: "the filament catalog is not available"))
    }
    exception<MachineNotReadException> { call, cause ->
      call.respond(HttpStatusCode.BadGateway, MachineNotRead(cause.problem.message, cause.test))
    }
    exception<CodeNeededException> { call, cause ->
      call.respond(HttpStatusCode.Conflict, ApiError(cause.message ?: "The access code must be entered again."))
    }
    exception<SecretKeyException> { call, cause ->
      call.respond(HttpStatusCode.ServiceUnavailable, ApiError(cause.message))
    }
    exception<OidcException> { call, cause ->
      call.respond(HttpStatusCode.BadGateway, ApiError(cause.message ?: "sign-in failed"))
    }
  }

  routing {
    get("/healthz") { call.respondText("ok") }

    // An unknown API path is an API error, never the web app's page.
    route("/api/{...}") {
      handle { call.respond(HttpStatusCode.NotFound, ApiError("no such API route")) }
    }

    if (graph.javaClass.classLoader.getResource("web/index.html") != null) {
      singlePageApplication {
        useResources = true
        react("web")
      }
    }

    route("/auth") {
      get("/options") { call.respond(SignInOptions(provider = graph.oidc != null)) }

      get("/login") {
        val oidc = graph.oidc ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("browser sign-in is not set up on this server"))
        val attempt = LoginAttempt(oidc.newState(), oidc.newVerifier())
        call.sessions.set(attempt)
        call.respondRedirect(oidc.authorizationUrl(attempt.state, attempt.verifier))
      }

      get("/callback") {
        val oidc = graph.oidc ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("browser sign-in is not set up on this server"))
        val attempt = call.sessions.get<LoginAttempt>()
        call.sessions.clear<LoginAttempt>()
        val state = call.request.queryParameters["state"]
        val code = call.request.queryParameters["code"]
        if (attempt == null || state == null || code == null || !MessageDigest.isEqual(state.encodeToByteArray(), attempt.state.encodeToByteArray())) {
          return@get call.respond(HttpStatusCode.BadRequest, ApiError("this sign-in link is stale; start again"))
        }
        val user = oidc.exchange(code, attempt.verifier)
        if (!oidc.isAllowed(user)) {
          return@get call.respond(HttpStatusCode.Forbidden, ApiError("${user.name} is not allowed to use this server"))
        }
        call.sessions.set(UserSession(user.subject, user.name, graph.clock()))
        call.respondRedirect("/")
      }

      post("/logout") {
        call.sessions.clear<UserSession>()
        call.respond(HttpStatusCode.NoContent)
      }
    }

    authenticate("token", "session") {
      route("/api/v1") {
        tellOfChanges(graph.live, "/api/v1")
        live(graph.live, graph.config.publicUrl)

        get("/openapi.json") { call.respondText(OpenApi.text(), ContentType.Application.Json) }

        get("/me") {
          val caller = call.caller()
          call.respond(Me(caller.name, caller.via.name.lowercase()))
        }

        get("/tokens") { call.respond(graph.tokens.list()) }

        post("/tokens") {
          if (!call.requireSession()) return@post
          val name = call.receive<CreateToken>().name
          if (name.isBlank()) return@post call.respond(HttpStatusCode.UnprocessableEntity, ApiError("a token needs a name"))
          call.respond(HttpStatusCode.Created, graph.tokens.create(name))
        }

        delete("/tokens/{id}") {
          if (!call.requireSession()) return@delete
          if (graph.tokens.revoke(call.parameters["id"].orEmpty())) {
            graph.live.tokenRevoked(call.parameters["id"].orEmpty())
            graph.cameras.tokenRevoked(call.parameters["id"].orEmpty())
            call.respond(HttpStatusCode.NoContent)
          } else {
            call.respond(HttpStatusCode.NotFound, ApiError("no such live token"))
          }
        }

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

        // The picture the slicer saved of one plate, so a draft can be reviewed by eye.
        get("/imports/{id}/plates/{plate}/thumbnail") {
          val png = call.parameters["plate"]?.toIntOrNull()?.let { graph.imports.thumbnail(call.parameters["id"].orEmpty(), it) }
            ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("no picture of that plate"))
          call.respondBytes(png, ContentType.Image.PNG)
        }

        get("/projects/{id}/jobs/{job}/thumbnail") {
          val project = call.project(graph) ?: return@get
          val png = graph.projects.thumbnail(project, call.parameters["job"].orEmpty(), graph.files)
            ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("no picture of that plate"))
          call.respondBytes(png, ContentType.Image.PNG)
        }

        post("/imports/{id}/confirm") {
          val project = graph.projects.confirm(call.parameters["id"].orEmpty(), call.receive<ConfirmImport>())
            ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("no such import"))
          call.respond(HttpStatusCode.Created, project)
        }

        get("/projects") { call.respond(graph.projects.list()) }

        put("/projects/order") { call.respond(graph.projects.reorder(call.receive<SaveProjectOrder>())) }

        get("/projects/{id}") {
          val project = graph.projects.get(call.parameters["id"].orEmpty())
            ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("no such project"))
          call.respond(project)
        }

        // The filament catalog: a public list of makers, lines and colors, kept as a copy (D72).
        get("/catalog") { call.respond(graph.catalog.status()) }
        post("/catalog/refresh") { call.respond(withContext(Dispatchers.IO) { graph.catalog.refresh() }) }
        get("/catalog/brands") { call.respond(graph.catalog.brands(call.request.queryParameters["type"]?.takeIf { it.isNotBlank() })) }
        get("/catalog/types") { call.respond(graph.catalog.types(call.request.queryParameters["brand"]?.takeIf { it.isNotBlank() })) }
        get("/catalog/lines") {
          val query = call.request.queryParameters
          call.respond(graph.catalog.lines(query["brand"]?.takeIf { it.isNotBlank() }, query["type"]?.takeIf { it.isNotBlank() }, query["search"]))
        }
        get("/catalog/lines/{id}") {
          val plan = graph.catalog.plan(call.parameters["id"].orEmpty())
            ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("no such line in the catalog"))
          call.respond(plan)
        }
        post("/catalog/lines/{id}/colors") {
          val added = graph.catalog.add(call.parameters["id"].orEmpty(), call.receive<AddCatalogColors>())
            ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("no such line in the catalog"))
          call.respond(added)
        }

        get("/colors") { call.respond(graph.options.colors()) }

        post("/colors") { call.respond(HttpStatusCode.Created, graph.options.createColor(call.receive<SaveColor>())) }

        put("/colors/{id}") {
          val color = graph.options.saveColor(call.parameters["id"].orEmpty(), call.receive<SaveColor>())
            ?: return@put call.respond(HttpStatusCode.NotFound, ApiError("no such color"))
          call.respond(color)
        }

        delete("/colors/{id}") { call.deleted(graph.options.deleteColor(call.parameters["id"].orEmpty()), "color") }
        delete("/printers/{id}") { call.deleted(graph.settings.deletePrinter(call.parameters["id"].orEmpty()), "printer") }
        delete("/materials/{id}") { call.deleted(graph.settings.deleteMaterial(call.parameters["id"].orEmpty()), "material") }
        delete("/recipes/{id}") { call.deleted(graph.settings.deleteRecipe(call.parameters["id"].orEmpty()), "recipe") }

        get("/presets") { call.respond(graph.settings.presets()) }

        // The desktop app sends presets here after pulling them from a slicer. Same settings, no new version.
        post("/presets") {
          val saved = graph.settings.savePreset(call.receive<SavePreset>())
          call.respond(if (saved.newVersion) HttpStatusCode.Created else HttpStatusCode.OK, saved)
        }

        get("/presets/{id}/versions/{number}") {
          val version = call.parameters["number"]?.toIntOrNull()?.let { graph.settings.presetVersion(call.parameters["id"].orEmpty(), it) }
            ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("no such preset version"))
          call.respond(version)
        }

        get("/printers") { call.respond(graph.settings.printers()) }
        post("/printers") { call.respond(HttpStatusCode.Created, graph.settings.savePrinter(null, call.receive<SavePrinter>())!!) }
        put("/printers/{id}") {
          val printer = graph.settings.savePrinter(call.parameters["id"].orEmpty(), call.receive<SavePrinter>())
            ?: return@put call.respond(HttpStatusCode.NotFound, ApiError("no such printer"))
          call.respond(printer)
        }

        // Status of every machine of one printer, for a check before printing (D96).
        get("/printers/{id}/status") {
          val statuses = graph.machines.statusOfPrinter(call.parameters["id"].orEmpty())
            ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("no such printer"))
          call.respond(statuses)
        }

        get("/machines") { call.respond(graph.machines.list()) }
        post("/machines") { call.respond(HttpStatusCode.Created, graph.machines.save(null, call.receive<SaveMachine>())!!) }
        // For every machine at once, as a page that shows one shows them all (D117).
        get("/machines/ended-prints") {
          val limit = call.request.queryParameters["limit"]?.let { it.toIntOrNull() ?: throw InvalidException("limit must be a number") }
          call.respond(graph.printJobs.lastEnded(limit ?: PrintJobs.DEFAULT_ENDED))
        }
        // Stores nothing. A machine that cannot be read is a normal answer here.
        post("/machines/test") { call.respond(graph.machines.test(call.receive<TestMachine>())) }
        put("/machines/{id}") {
          val machine = graph.machines.save(call.parameters["id"].orEmpty(), call.receive<SaveMachine>())
            ?: return@put call.respond(HttpStatusCode.NotFound, ApiError("no such machine"))
          call.respond(machine)
        }
        delete("/machines/{id}") { call.deleted(graph.machines.delete(call.parameters["id"].orEmpty()), "machine") }
        get("/machines/{id}/status") {
          val status = graph.machines.status(call.parameters["id"].orEmpty())
            ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("no such machine"))
          call.respond(status)
        }

        get("/machines/{id}/lan-send") { call.respondLanSending(graph.lanSends.sending(call.parameters["id"].orEmpty())) }
        put("/machines/{id}/lan-send") { call.respondLanSending(graph.lanSends.switch(call.parameters["id"].orEmpty(), call.receive<SaveLanSending>().enabled)) }

        cameras(graph.cameras, graph.config.publicUrl)

        get("/materials") { call.respond(graph.settings.materials()) }
        post("/materials") { call.respond(HttpStatusCode.Created, graph.settings.saveMaterial(null, call.receive<SaveMaterial>())!!) }
        put("/materials/{id}") {
          val material = graph.settings.saveMaterial(call.parameters["id"].orEmpty(), call.receive<SaveMaterial>())
            ?: return@put call.respond(HttpStatusCode.NotFound, ApiError("no such material"))
          call.respond(material)
        }

        get("/recipes") { call.respond(graph.settings.recipes()) }
        post("/recipes") { call.respond(HttpStatusCode.Created, graph.settings.saveRecipe(null, call.receive<SaveRecipe>())!!) }
        put("/recipes/{id}") {
          val recipe = graph.settings.saveRecipe(call.parameters["id"].orEmpty(), call.receive<SaveRecipe>())
            ?: return@put call.respond(HttpStatusCode.NotFound, ApiError("no such recipe"))
          call.respond(recipe)
        }

        post("/projects/{id}/versions") {
          val project = call.project(graph) ?: return@post
          val updated = graph.projects.addVersion(project, call.receive<AddVersion>())
            ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("no such import"))
          call.respond(HttpStatusCode.Created, AddedVersion(updated, graph.options.audit(updated)))
        }

        put("/projects/{id}/name") {
          val project = call.project(graph) ?: return@put
          call.respond(graph.projects.rename(project, call.receive<SaveProjectName>()))
        }

        put("/projects/{id}/recipes") {
          val project = call.project(graph) ?: return@put
          graph.settings.saveJobRecipes(project, call.receive<SaveJobRecipes>())
          call.respond(graph.projects.get(project.id)!!)
        }

        // One object at a time, so that a choice left from an earlier version is never in the way of another.
        put("/projects/{id}/seams") {
          val project = call.project(graph) ?: return@put
          graph.seams.save(project, call.receive<SaveJobSeam>())
          call.respond(graph.projects.get(project.id)!!)
        }

        put("/projects/{id}/options") {
          val project = call.project(graph) ?: return@put
          graph.options.saveOptions(project, call.receive<SaveOptions>())
          call.respond(graph.projects.get(project.id)!!)
        }

        post("/projects/{id}/colorways") {
          val project = call.project(graph) ?: return@post
          call.respond(HttpStatusCode.Created, graph.options.createColorway(project, call.receive<SaveColorway>()))
        }

        put("/projects/{id}/colorways/{colorway}") {
          val project = call.project(graph) ?: return@put
          val updated = graph.options.updateColorway(project, call.parameters["colorway"].orEmpty(), call.receive<SaveColorway>())
            ?: return@put call.respond(HttpStatusCode.NotFound, ApiError("no such colorway"))
          call.respond(updated)
        }

        delete("/projects/{id}") { call.deleted(graph.deleteProject(call.parameters["id"].orEmpty()), "project") }

        delete("/projects/{id}/colorways/{colorway}") {
          val project = call.project(graph) ?: return@delete
          if (graph.options.deleteColorway(project, call.parameters["colorway"].orEmpty())) {
            call.respond(HttpStatusCode.NoContent)
          } else {
            call.respond(HttpStatusCode.NotFound, ApiError("no such colorway"))
          }
        }

        post("/projects/{id}/resolve") {
          val project = call.project(graph) ?: return@post
          call.respond(graph.options.resolve(project, call.receive<ResolveRequest>()))
        }

        post("/projects/{id}/estimates") {
          val project = call.project(graph) ?: return@post
          call.respond(graph.slicing.estimates(project, call.receive<EstimateRequest>()))
        }

        // Pictures drawn from the geometry in the colours of some choices; see Previews.
        post("/projects/{id}/preview") {
          val project = call.project(graph) ?: return@post
          val request = call.receive<PreviewRequest>()
          val png = graph.previews.renderProject(project, ResolveRequest(request.colorway, request.choices))
            ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("this project has no geometry to draw"))
          call.respondBytes(png, ContentType.Image.PNG)
        }

        post("/projects/{id}/jobs/{job}/preview") {
          val project = call.project(graph) ?: return@post
          val request = call.receive<PreviewRequest>()
          val face = when (request.face?.lowercase()) {
            null -> null
            "top" -> Face.TOP
            "bottom" -> Face.BOTTOM
            else -> return@post call.respond(HttpStatusCode.UnprocessableEntity, ApiError("face must be 'top' or 'bottom'"))
          }
          val png = graph.previews.render(project, call.parameters["job"].orEmpty(), face, ResolveRequest(request.colorway, request.choices))
            ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("there is nothing to draw for that plate"))
          call.respondBytes(png, ContentType.Image.PNG)
        }

        // A job's geometry with the slot of each part, for a client that draws it in three dimensions (D84).
        get("/projects/{id}/jobs/{job}/mesh") {
          val project = call.project(graph) ?: return@get
          val pack = graph.previews.mesh(project, call.parameters["job"].orEmpty(), call.request.queryParameters["only"]?.split(',')?.toSet())
            ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("there is no geometry for that plate"))
          call.respondBytes(pack, ContentType.Application.OctetStream)
        }

        // What the desktop app asks for before slicing: the job file and which presets to load with it.
        post("/projects/{id}/jobs/{job}/package") {
          val project = call.project(graph) ?: return@post
          val built = graph.packages.build(project, call.parameters["job"].orEmpty(), call.receive<ResolveRequest>())
            ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("no such plate"))
          call.respond(built)
        }

        // What can be set on top of the presets when slicing (D112). The apps name and explain them from here.
        get("/adjustments") { call.respond(Adjustments.all) }

        // Jobs in the glossary's sense (D105). The jobs under a project, above, are its plates.
        get("/jobs") {
          val query = call.request.queryParameters
          val active = query["active"]?.let {
            it.toBooleanStrictOrNull() ?: return@get call.respond(HttpStatusCode.UnprocessableEntity, ApiError("active must be 'true' or 'false'"))
          }
          val limit = query["limit"]?.let {
            it.toIntOrNull() ?: return@get call.respond(HttpStatusCode.UnprocessableEntity, ApiError("limit must be a number"))
          }
          call.respond(graph.printJobs.list(query["projectId"], active, limit ?: PrintJobs.DEFAULT_LIMIT, query["before"]))
        }
        post("/jobs") { call.respond(HttpStatusCode.Created, graph.printJobs.create(call.receive<CreatePrintJob>())) }
        get("/jobs/{id}") { call.respondJob(graph.printJobs.get(call.parameters["id"].orEmpty()), "job") }
        put("/jobs/{id}") { call.respondJob(graph.printJobs.saveDetails(call.parameters["id"].orEmpty(), call.receive<SavePrintJob>()), "job") }
        delete("/jobs/{id}") { call.deleted(graph.printJobs.delete(call.parameters["id"].orEmpty()), "job") }

        route("/jobs/{id}/prints/{print}") {
          // What a desktop slices the print with: as the job was made, not as the project is now (D107).
          get("/package") {
            val (job, print) = call.print(graph) ?: return@get
            call.respond(graph.packages.build(graph.projects.get(job.projectId)!!, job, print))
          }
          put("/machine") { call.changePrint { id, print -> graph.printJobs.saveMachine(id, print, receive<SavePrintMachine>()) } }
          put("/slice") { call.changePrint { id, print -> graph.printJobs.reportSlice(id, print, receive<ReportSlice>()) } }
          put("/slice-failure") { call.changePrint { id, print -> graph.printJobs.reportSliceFailure(id, print, receive<ReportSliceFailure>()) } }
          // Without `on` it is a desktop's from then on, as desktop apps from before the server could slice mean it.
          post("/reslice") {
            val on = when (val text = call.request.queryParameters["on"]?.lowercase()) {
              null, "desktop" -> SliceOn.DESKTOP
              "server" -> SliceOn.SERVER
              else -> return@post call.respond(HttpStatusCode.UnprocessableEntity, ApiError("on must be 'server' or 'desktop', not '$text'"))
            }
            val anyWeight = call.request.queryParameters["anyWeight"] == "true"
            call.changePrint { id, print -> graph.printJobs.sliceAgain(id, print, on, anyWeight) }
          }
          // What the slice was made from, for the check before sending.
          get("/slice") {
            val (job, print) = call.print(graph) ?: return@get
            val fingerprint = print.slice?.fingerprint ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("print ${print.code} is not sliced"))
            call.respond(graph.slicedFiles.record(fingerprint) ?: SliceRecord(graph.packages.build(graph.projects.get(job.projectId)!!, job, print), rearranged = false))
          }
          get("/sliced") {
            val (job, print) = call.print(graph) ?: return@get
            val file = print.slice?.let { graph.slicedFiles.find(it.fingerprint) }
              ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("the server has no sliced file of print ${print.code}"))
            val name = printFileName(job.projectName, print.plateForFile(), print.code)
            call.response.header(HttpHeaders.ContentDisposition, ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, name).toString())
            call.respond(LocalFileContent(file, ContentType.Application.OctetStream))
          }
          // A desktop that sliced a print sends the file after its report, so that it is not only there.
          put("/sliced") {
            val (_, print) = call.print(graph) ?: return@put
            val fingerprint = print.slice?.fingerprint ?: throw PrintNotReadyException("print ${print.code} is not sliced, so there is no file to expect")
            graph.slicedFiles.receive(fingerprint, call.receiveChannel())
            call.changePrint { id, _ -> graph.printJobs.get(id)?.also { graph.live.publish(LiveMessage.JobChanged(it.id, it.projectId)) } }
          }
          // Straight to the machine (D116). It goes on after this is answered; the job says how far it is.
          post("/send-lan") {
            val job = graph.lanSends.send(call.parameters["id"].orEmpty(), call.parameters["print"].orEmpty(), call.receive<SendOverLan>())
              ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("no such print"))
            call.respond(HttpStatusCode.Accepted, job)
          }
          // What that would do, without doing it.
          post("/send-lan/check") {
            val plan = graph.lanSends.plan(call.parameters["id"].orEmpty(), call.parameters["print"].orEmpty(), call.receive<SendOverLan>())
              ?: return@post call.respond(HttpStatusCode.NotFound, ApiError("no such print"))
            call.respond(plan)
          }
          post("/sent") { call.changePrint { id, print -> graph.printJobs.markSent(id, print) } }
          put("/status") { call.changePrint { id, print -> graph.printJobs.saveStatus(id, print, receive<SavePrintStatus>()) } }
        }

        get("/slicing") { call.respond(graph.slicing.state()) }
        put("/slicing") { call.respond(graph.slicing.save(call.receive<SaveSlicing>())) }

        get("/files/{hash}") {
          val bytes = graph.files.get(call.parameters["hash"].orEmpty())
            ?: return@get call.respond(HttpStatusCode.NotFound, ApiError("no such file"))
          call.respondBytes(bytes, ContentType.Application.OctetStream)
        }
      }
    }
  }
}

/** The project named in the path, or null after answering 404. */
private suspend fun ApplicationCall.project(graph: ServerGraph): Project? =
  graph.projects.get(parameters["id"].orEmpty()) ?: run {
    respond(HttpStatusCode.NotFound, ApiError("no such project"))
    null
  }

/** The print named in the path with its job, or null after answering 404. */
private suspend fun ApplicationCall.print(graph: ServerGraph): Pair<PrintJob, JobPrint>? {
  val job = graph.printJobs.get(parameters["id"].orEmpty())
  return job?.prints?.firstOrNull { it.id == parameters["print"] }?.let { job to it } ?: run {
    respond(HttpStatusCode.NotFound, ApiError("no such print"))
    null
  }
}

private suspend fun ApplicationCall.respondLanSending(sending: LanSending?) {
  if (sending == null) respond(HttpStatusCode.NotFound, ApiError("no such machine")) else respond(sending)
}

/** Answers the job, or not-found when there was no such [what]. */
private suspend fun ApplicationCall.respondJob(job: PrintJob?, what: String) {
  if (job == null) respond(HttpStatusCode.NotFound, ApiError("no such $what")) else respond(job)
}

/** Does something to the print named in the path, by its job's id and its own, and answers the whole job. */
private suspend fun ApplicationCall.changePrint(change: suspend ApplicationCall.(String, String) -> PrintJob?) =
  respondJob(change(parameters["id"].orEmpty(), parameters["print"].orEmpty()), "print")

/** Answers a delete: nothing to say when it happened, not-found when there was no such thing. */
private suspend fun ApplicationCall.deleted(found: Boolean, what: String) {
  if (found) respond(HttpStatusCode.NoContent) else respond(HttpStatusCode.NotFound, ApiError("no such $what"))
}

private fun ApplicationCall.caller(): Caller = principal<Caller>() ?: error("route is not behind authentication")

/** Tokens are made and revoked by a signed-in person, never by another token. Responds and returns false otherwise. */
private suspend fun ApplicationCall.requireSession(): Boolean {
  if (caller().via == Caller.Via.SESSION) return true
  respond(HttpStatusCode.Forbidden, ApiError("only a signed-in person can manage tokens; on the server, run 'printdesk create-token <name>'"))
  return false
}
