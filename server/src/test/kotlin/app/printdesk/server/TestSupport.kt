package app.printdesk.server

import app.printdesk.engine.SlicerEngines
import app.printdesk.model.SaveSlicing
import app.printdesk.status.CameraKind
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.request.bearerAuth
import io.ktor.server.testing.testApplication
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A running test server. [client] carries a valid API token; [anonymous] carries nothing but keeps cookies. [listening] is [client] for the live connection. */
class TestServer(val graph: ServerGraph, val client: HttpClient, val anonymous: HttpClient, val listening: HttpClient)

/** Fails whoever connects. */
object NoPrinters : PrinterStatusSource {
  override suspend fun read(target: PrinterTarget, listenFor: Duration, untilFull: Boolean) = error("this test has no printers")
  override suspend fun follow(target: PrinterTarget, fullWithin: Duration, heard: suspend (Heard) -> Unit) = error("this test has no printers")
}

/** Fails whoever sends. */
object NoPrinterFiles : PrinterFiles {
  override suspend fun upload(target: PrinterTarget, name: String, file: File, sent: (Long) -> Unit) = error("this test has no printers")
  override suspend fun delete(target: PrinterTarget, name: String) = error("this test has no printers")
}

/** Fails whoever looks. */
object NoCameras : CameraSource {
  override suspend fun watch(target: PrinterTarget, kind: CameraKind, seen: (CameraPart) -> Unit) = error("this test has no cameras")
}

/** A watch in a hurry. */
val QUICK = WatchTiming(
  fullWithin = 700.milliseconds, retryFirst = 50.milliseconds, retryAtMost = 200.milliseconds, retryRefused = 200.milliseconds,
  pushEvery = 20.milliseconds, pushProgressEvery = 40.milliseconds, firstAnswerWithin = 5.seconds,
)

const val TEST_NOW = 1_700_000_000_000

fun withServer(
  oidc: OidcConfig? = null,
  providerHttp: HttpClient? = null,
  clock: () -> Long = { TEST_NOW },
  /** Stands in for the download of the filament catalog. */
  catalog: (() -> ByteArray)? = null,
  secrets: Secrets = Secrets.fromText(null),
  /** Left out, reading a printer fails the test: nothing here may reach a real network. */
  printers: PrinterStatusSource = NoPrinters,
  /** Given, every machine is watched from the start. */
  watch: WatchTiming? = null,
  live: LiveHub = LiveHub(clock),
  /** Given, the server slices with these from the start (D115). */
  slicers: SlicerEngines? = null,
  /** Left out, sending a file to a printer fails the test. */
  printerFiles: PrinterFiles = NoPrinterFiles,
  lanTiming: LanTiming = LanTiming(),
  /** Left out, looking through a camera fails. */
  cameras: CameraSource = NoCameras,
  cameraTiming: CameraTiming = CameraTiming(),
  cameraLimits: CameraLimits = CameraLimits(),
  block: suspend TestServer.() -> Unit,
) {
  val dir = Files.createTempDirectory("printdesk-test").toFile()
  val graph = ServerGraph(Config(dir, 0, publicUrl = "http://localhost", oidc = oidc, secrets = secrets), clock, providerHttp, catalog, printers, watch ?: WatchTiming(), live, slicers, printerFiles, lanTiming, cameras, cameraTiming, cameraLimits)
  val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  try {
    if (watch != null) graph.machines.startWatching()
    if (slicers != null) {
      graph.slicing.save(SaveSlicing(enabled = true, concurrency = 1))
      graph.slicing.start(background)
    }
    val secret = graph.tokens.create("test").secret
    testApplication {
      application { printdesk(graph) }
      val authed = createClient { defaultRequest { bearerAuth(secret) } }
      // Apart from the other, as with this plugin a client writes what it sends to its log.
      val listening = createClient {
        install(WebSockets)
        defaultRequest { bearerAuth(secret) }
      }
      val anonymous = createClient {
        install(WebSockets)
        followRedirects = false
        install(HttpCookies)
      }
      TestServer(graph, authed, anonymous, listening).block()
    }
  } finally {
    graph.close()
    dir.deleteRecursively()
  }
}

/** What [look] finds once it finds something. */
suspend fun <T : Any> eventually(look: suspend () -> T?): T = withContext(Dispatchers.Default) {
  withTimeoutOrNull(10.seconds) {
    var found = look()
    while (found == null) {
      delay(10)
      found = look()
    }
    found
  } ?: throw AssertionError("it did not happen within ten seconds")
}
