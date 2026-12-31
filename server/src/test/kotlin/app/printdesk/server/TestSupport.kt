package app.printdesk.server

import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.bearerAuth
import io.ktor.server.testing.testApplication
import java.nio.file.Files

/** A running test server. [client] carries a valid API token; [anonymous] carries nothing but keeps cookies. */
class TestServer(val graph: ServerGraph, val client: HttpClient, val anonymous: HttpClient)

const val TEST_NOW = 1_700_000_000_000

fun withServer(
  oidc: OidcConfig? = null,
  providerHttp: HttpClient? = null,
  clock: () -> Long = { TEST_NOW },
  /** Stands in for the download of the filament catalog. */
  catalog: (() -> ByteArray)? = null,
  secrets: Secrets = Secrets.fromText(null),
  /** Left out, reading a printer fails the test: nothing here may reach a real network. */
  printers: PrinterStatusSource = PrinterStatusSource { _, _, _ -> error("this test has no printers") },
  block: suspend TestServer.() -> Unit,
) {
  val dir = Files.createTempDirectory("printdesk-test").toFile()
  val graph = ServerGraph(Config(dir, 0, publicUrl = "http://localhost", oidc = oidc, secrets = secrets), clock, providerHttp, catalog, printers)
  try {
    val secret = graph.tokens.create("test").secret
    testApplication {
      application { printdesk(graph) }
      val authed = createClient { defaultRequest { bearerAuth(secret) } }
      val anonymous = createClient {
        followRedirects = false
        install(HttpCookies)
      }
      TestServer(graph, authed, anonymous).block()
    }
  } finally {
    graph.close()
    dir.deleteRecursively()
  }
}
