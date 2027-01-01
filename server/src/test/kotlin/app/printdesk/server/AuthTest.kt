package app.printdesk.server

import app.printdesk.model.ApiToken
import app.printdesk.model.CreatedToken
import app.printdesk.model.Me
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.headersOf
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

class AuthTest {

  private suspend fun TestServer.me(client: HttpClient = anonymous) = client.get("/api/v1/me")

  @Test
  fun `every API route refuses a caller with no credentials`() = withServer {
    for (path in listOf("/api/v1/me", "/api/v1/projects", "/api/v1/imports", "/api/v1/tokens", "/api/v1/files/${"0".repeat(64)}")) {
      assertEquals(HttpStatusCode.Unauthorized, anonymous.get(path).status, path)
    }
    assertEquals(HttpStatusCode.Unauthorized, anonymous.post("/api/v1/imports?name=x.3mf") { setBody(byteArrayOf(1)) }.status)
    assertEquals(0L, graph.db.storedFileQueries.count().executeAsOne())
    assertEquals("ok", anonymous.get("/healthz").bodyAsText())
  }

  @Test
  fun `an API token identifies its caller, and a wrong or revoked one is refused`() = withServer {
    val created = graph.tokens.create("desktop")

    val me = Json.decodeFromString(Me.serializer(), anonymous.get("/api/v1/me") { bearerAuth(created.secret) }.bodyAsText())
    assertEquals(Me("desktop", "token"), me)
    assertEquals(HttpStatusCode.Unauthorized, anonymous.get("/api/v1/me") { bearerAuth("pd_wrong") }.status)
    assertEquals(HttpStatusCode.Unauthorized, anonymous.get("/api/v1/me") { bearerAuth(created.secret.drop(3)) }.status)

    assertTrue(graph.tokens.revoke(created.token.id))
    assertEquals(HttpStatusCode.Unauthorized, anonymous.get("/api/v1/me") { bearerAuth(created.secret) }.status)
  }

  @Test
  fun `the secret is not stored, and using a token records when`() = withServer {
    val created = graph.tokens.create("desktop")
    val dbBytes = File(graph.config.dataDir, "db/printdesk.db").readBytes().decodeToString(throwOnInvalidSequence = false)

    anonymous.get("/api/v1/me") { bearerAuth(created.secret) }

    assertTrue(created.secret !in dbBytes)
    assertEquals(TEST_NOW, graph.tokens.list().first { it.id == created.token.id }.lastUsedAtEpochMillis)
  }

  @Test
  fun `a token cannot make or revoke tokens`() = withServer {
    val made = client.post("/api/v1/tokens") {
      contentType(ContentType.Application.Json)
      setBody("""{"name":"sneaky"}""")
    }
    val revoked = client.delete("/api/v1/tokens/${graph.tokens.list().single().id}")

    assertEquals(HttpStatusCode.Forbidden, made.status)
    assertEquals(HttpStatusCode.Forbidden, revoked.status)
    assertEquals(listOf("test"), graph.tokens.list().map { it.name })
  }

  @Test
  fun `without a provider configured there is no browser sign-in`() = withServer {
    assertEquals(HttpStatusCode.NotFound, anonymous.get("/auth/login").status)
    assertEquals(HttpStatusCode.NotFound, anonymous.get("/auth/callback?code=good&state=x").status)
  }

  @Test
  fun `signing in sends the browser to the provider with a state and a PKCE challenge`() = withServer(oidcConfig, provider()) {
    val login = anonymous.get("/auth/login")

    assertEquals(HttpStatusCode.Found, login.status)
    val target = Url(login.headers[HttpHeaders.Location]!!)
    assertEquals("id.test", target.host)
    assertEquals("printdesk", target.parameters["client_id"])
    assertEquals("http://localhost/auth/callback", target.parameters["redirect_uri"])
    assertEquals("S256", target.parameters["code_challenge_method"])
    assertNotNull(target.parameters["state"])
    assertNotNull(target.parameters["code_challenge"])
  }

  @Test
  fun `an allowed person who signs in gets a session that works on the API`() = withServer(oidcConfig, provider()) {
    assertEquals(HttpStatusCode.Found, signIn())

    assertEquals(Me("Drew", "session"), Json.decodeFromString(Me.serializer(), me().bodyAsText()))
  }

  @Test
  fun `a signed-in person can make a token, see it listed, and revoke it`() = withServer(oidcConfig, provider()) {
    signIn()

    val response = anonymous.post("/api/v1/tokens") {
      contentType(ContentType.Application.Json)
      setBody("""{"name":"desktop"}""")
    }
    val created = Json.decodeFromString(CreatedToken.serializer(), response.bodyAsText())
    val listed = Json.decodeFromString(ListSerializer(ApiToken.serializer()), anonymous.get("/api/v1/tokens").bodyAsText())

    assertEquals(HttpStatusCode.Created, response.status)
    assertEquals("desktop", graph.tokens.authenticate(created.secret)?.name)
    assertTrue(listed.any { it.id == created.token.id && it.name == "desktop" && !it.revoked })
    assertTrue(created.secret !in anonymous.get("/api/v1/tokens").bodyAsText())

    assertEquals(HttpStatusCode.NoContent, anonymous.delete("/api/v1/tokens/${created.token.id}").status)
    assertEquals(HttpStatusCode.NotFound, anonymous.delete("/api/v1/tokens/${created.token.id}").status)
    assertEquals(null, graph.tokens.authenticate(created.secret))
  }

  @Test
  fun `a callback with the wrong state, or with no sign-in started, is refused`() = withServer(oidcConfig, provider()) {
    assertEquals(HttpStatusCode.BadRequest, anonymous.get("/auth/callback?code=good&state=made-up").status)

    anonymous.get("/auth/login")
    assertEquals(HttpStatusCode.BadRequest, anonymous.get("/auth/callback?code=good&state=made-up").status)

    assertEquals(HttpStatusCode.Unauthorized, me().status)
  }

  @Test
  fun `a sign-in attempt cannot be replayed`() = withServer(oidcConfig, provider()) {
    val login = anonymous.get("/auth/login")
    val state = Url(login.headers[HttpHeaders.Location]!!).parameters["state"]!!
    anonymous.get("/auth/callback?code=good&state=$state")
    anonymous.post("/auth/logout")

    assertEquals(HttpStatusCode.BadRequest, anonymous.get("/auth/callback?code=good&state=$state").status)
  }

  @Test
  fun `a code the provider rejects does not sign anyone in`() = withServer(oidcConfig, provider()) {
    assertEquals(HttpStatusCode.BadGateway, signIn(code = "bad"))
    assertEquals(HttpStatusCode.Unauthorized, me().status)
  }

  @Test
  fun `someone the provider knows but this server does not allow is refused`() = withServer(oidcConfig, provider(email = "stranger@example.com")) {
    assertEquals(HttpStatusCode.Forbidden, signIn())
    assertEquals(HttpStatusCode.Unauthorized, me().status)
  }

  @Test
  fun `signing out ends the session`() = withServer(oidcConfig, provider()) {
    signIn()

    assertEquals(HttpStatusCode.NoContent, anonymous.post("/auth/logout").status)
    assertEquals(HttpStatusCode.Unauthorized, me().status)
  }

  @Test
  fun `a session stops working after thirty days`() {
    var now = TEST_NOW
    withServer(oidcConfig, provider(), clock = { now }) {
      signIn()
      now += 29L * 24 * 60 * 60 * 1000
      assertEquals(HttpStatusCode.OK, me().status)

      now += 2L * 24 * 60 * 60 * 1000
      assertEquals(HttpStatusCode.Unauthorized, me().status)
    }
  }

  @Test
  fun `configuration demands an allow-list whenever a provider is set`() {
    val base = mapOf(
      "PRINTDESK_OIDC_ISSUER" to "https://id.test",
      "PRINTDESK_OIDC_CLIENT_ID" to "printdesk",
      "PRINTDESK_OIDC_CLIENT_SECRET" to "s3cret",
    )

    assertFailsWith<IllegalStateException> { Config.fromEnv(base) }
    assertFailsWith<IllegalStateException> { Config.fromEnv(base + ("PRINTDESK_OIDC_ALLOWED" to " , ")) }
    assertEquals(setOf("drew@example.com", "sam"), Config.fromEnv(base + ("PRINTDESK_OIDC_ALLOWED" to "Drew@Example.com, sam")).oidc!!.allowed)
    assertEquals(null, Config.fromEnv(emptyMap()).oidc)
  }

  @Test
  fun `the session key is readable by its owner only and survives a restart`() = withServer {
    val file = File(graph.config.dataDir, "session.key")
    val permissions = java.nio.file.Files.getPosixFilePermissions(file.toPath()).map { it.name }.toSet()

    val restarted = ServerGraph(graph.config)
    try {
      assertEquals(setOf("OWNER_READ", "OWNER_WRITE"), permissions)
      assertTrue(graph.sessionKey.contentEquals(restarted.sessionKey))
    } finally {
      restarted.close()
    }
  }

  /** Signing in through a stand-in provider, for other tests too. */
  companion object {
    internal val oidcConfig = OidcConfig("https://id.test", "printdesk", "s3cret", setOf("drew@example.com"))
    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    /** A stand-in sign-in provider: the code "good" belongs to [email]; any other code is refused. */
    internal fun provider(email: String = "drew@example.com") = HttpClient(
      MockEngine { request ->
        when (request.url.encodedPath) {
          "/.well-known/openid-configuration" -> respond(
            """{"authorization_endpoint":"https://id.test/authorize","token_endpoint":"https://id.test/token","userinfo_endpoint":"https://id.test/userinfo"}""",
            headers = json,
          )
          "/token" -> {
            val form = (request.body as FormDataContent).formData
            val ok = form["code"] == "good" && form["client_secret"] == "s3cret" && !form["code_verifier"].isNullOrEmpty() &&
              form["redirect_uri"] == "http://localhost/auth/callback"
            if (ok) respond("""{"access_token":"at-1"}""", headers = json) else respond("no", HttpStatusCode.BadRequest)
          }
          "/userinfo" ->
            if (request.headers[HttpHeaders.Authorization] == "Bearer at-1") {
              respond("""{"sub":"u1","name":"Drew","email":"$email","preferred_username":"drew"}""", headers = json)
            } else {
              respond("no", HttpStatusCode.Unauthorized)
            }
          else -> respond("not found", HttpStatusCode.NotFound)
        }
      },
    )

    internal suspend fun TestServer.signIn(code: String = "good"): HttpStatusCode {
      val login = anonymous.get("/auth/login")
      val state = Url(login.headers[HttpHeaders.Location]!!).parameters["state"]!!
      return anonymous.get("/auth/callback?code=$code&state=$state").status
    }
  }
}
