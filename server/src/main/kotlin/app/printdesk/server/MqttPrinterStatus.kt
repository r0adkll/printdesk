package app.printdesk.server

import app.printdesk.status.PrinterStateMerger
import app.printdesk.status.ReportKind
import app.printdesk.status.StatusProblem
import app.printdesk.status.StatusProblem.Kind
import com.hivemq.client.mqtt.datatypes.MqttQos
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.Mqtt3Client
import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3ConnAckException
import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3SubAckException
import com.hivemq.client.mqtt.mqtt3.message.connect.connack.Mqtt3ConnAckReturnCode
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.Provider
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.naming.ldap.LdapName
import javax.net.ssl.ManagerFactoryParameters
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.TrustManagerFactorySpi
import javax.net.ssl.X509ExtendedTrustManager
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Reads status over the printer's own MQTT service on the local network.
 *
 * The one message published by itself asks the printer to send its full state, at most once per
 * reading, or per [follow]. If the printer closes the connection over it, a second connection only listens.
 * The only other one is the [StartCommand] of a print sent over the local network (D116).
 */
class MqttPrinterStatus(
  /** Applies to each step on its own: the socket, the TLS handshake, the sign-in, the subscription. */
  private val stepTimeout: Duration = 10.seconds,
  private val now: () -> Long = System::currentTimeMillis,
  /** Who may have issued the certificate of a printer met for the first time. */
  private val authorities: PrinterAuthorities = PrinterAuthorities.bundled,
) : PrinterStatusSource {

  override suspend fun read(target: PrinterTarget, listenFor: Duration, untilFull: Boolean): StatusReading {
    val address = addressOf(target) ?: return Session(target).reading(FullStateRequest.NOT_SENT, unknownHost(target))

    val first = Session(target)
    val problem = first.run(address, askForFullState = true) { first.listen(listenFor, untilFull) }
    if (!first.wasClosedAfterAsking || first.hasFullReport) {
      return first.reading(if (first.hasAsked) FullStateRequest.SENT else FullStateRequest.NOT_SENT, problem)
    }

    val second = Session(target)
    val secondProblem = second.run(address, askForFullState = false) { second.listen(listenFor, untilFull) }
    // Whatever little the first connection gave is still better than nothing.
    val best = if (second.state == null && first.state != null) first else second
    val refused = secondProblem?.takeIf { best.state == null }?.let(::requestRefused)
    return best.reading(FullStateRequest.CONNECTION_CLOSED, refused)
  }

  override suspend fun follow(target: PrinterTarget, fullWithin: Duration, heard: suspend (Heard) -> Unit): StatusProblem {
    val address = addressOf(target) ?: return unknownHost(target)
    val first = Session(target)
    val problem = first.run(address, askForFullState = true) { first.followReports(it, fullWithin, heard) }
    if (!first.wasClosedAfterAsking || first.hasFullReport) return checkNotNull(problem)

    val second = Session(target)
    val secondProblem = checkNotNull(second.run(address, askForFullState = false) { second.followReports(it, fullWithin, heard) })
    return if (first.state == null && second.state == null) requestRefused(secondProblem) else secondProblem
  }

  private suspend fun addressOf(target: PrinterTarget): InetAddress? = try {
    withContext(Dispatchers.IO) { InetAddress.getByName(target.host) }
  } catch (_: UnknownHostException) {
    null
  }

  private fun unknownHost(target: PrinterTarget) = StatusProblem(Kind.UNKNOWN_HOST, "There is no address for the name '${target.host}'.")

  private fun requestRefused(afterwards: StatusProblem) = StatusProblem(
    Kind.REQUEST_REFUSED,
    "The printer closed the connection when asked for its full state. It may refuse requests unless it is in " +
      "Developer Mode. Connecting again only to listen did not help: ${afterwards.message}",
  )

  /** One connection, from opening it to closing it. */
  private inner class Session(private val target: PrinterTarget) {
    private val trust = PrinterTrustManager(target, authorities)
    private val merger = PrinterStateMerger()
    private val reports = mutableListOf<ReceivedReport>()
    private val events = Channel<Event>(Channel.UNLIMITED)

    @Volatile private var tlsVersion: String? = null
    private var isSignedIn = false

    var hasAsked = false
      private set
    var wasClosedAfterAsking = false
      private set
    var hasFullReport = false
      private set
    val state get() = merger.state

    fun reading(request: FullStateRequest, problem: StatusProblem?) =
      StatusReading(trust.presented, tlsVersion, isSignedIn, request, reports.toList(), merger.state, problem)

    /** Signs in and then does [listening], unless it gets no further than a problem. */
    suspend fun run(address: InetAddress, askForFullState: Boolean, listening: suspend (Mqtt3AsyncClient) -> StatusProblem?): StatusProblem? {
      val client = client(address)
      try {
        try {
          client.connectWith()
            .cleanSession(true)
            .keepAlive(KEEP_ALIVE_SECONDS)
            .simpleAuth().username(USERNAME).password(target.accessCode.encodeToByteArray()).applySimpleAuth()
            .send()
            .await()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          return connectProblem(e)
        }
        isSignedIn = true

        subscribe(client)?.let { return it }
        if (askForFullState) ask(client)
        return listening(client)
      } finally {
        withContext(NonCancellable) { close(client) }
      }
    }

    private fun client(address: InetAddress): Mqtt3AsyncClient {
      // Named after the serial, so that no server name is sent: the TLS library leaves out names
      // without a dot, and would otherwise send whatever name the printer has on this network.
      val named = InetSocketAddress(InetAddress.getByAddress(target.serial, address.address), target.port)
      val timeout = stepTimeout.inWholeMilliseconds
      return Mqtt3Client.builder()
        .identifier("printdesk-" + UUID.randomUUID().toString().take(8))
        .transportConfig()
        .serverAddress(named)
        .socketConnectTimeout(timeout, TimeUnit.MILLISECONDS)
        .mqttConnectTimeout(timeout, TimeUnit.MILLISECONDS)
        .sslConfig()
        // Some printers never answer a client that offers TLS 1.3.
        .protocols(listOf("TLSv1.2"))
        .handshakeTimeout(timeout, TimeUnit.MILLISECONDS)
        .trustManagerFactory(FixedTrustManagerFactory(trust))
        // The certificate names the serial, not the address. The trust manager has checked that.
        .hostnameVerifier { _, session ->
          tlsVersion = session.protocol
          true
        }
        .applySslConfig()
        .applyTransportConfig()
        .addDisconnectedListener { events.trySend(Event.Closed) }
        .buildAsync()
    }

    private suspend fun subscribe(client: Mqtt3AsyncClient): StatusProblem? {
      val answer = try {
        withTimeoutOrNull(stepTimeout) {
          client.subscribeWith()
            .topicFilter("device/${target.serial}/report")
            .qos(MqttQos.AT_MOST_ONCE)
            .callback { events.trySend(Event.Message(it.payloadAsBytes.decodeToString())) }
            .send()
            .await()
        }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Mqtt3SubAckException) {
        return StatusProblem(Kind.NOT_ALLOWED_TO_LISTEN, "The printer accepted the sign-in but refused to send its reports.")
      } catch (_: Exception) {
        return closed("after the sign-in, before it agreed to send reports")
      }
      if (answer != null) return null
      return StatusProblem(Kind.NOT_ALLOWED_TO_LISTEN, "The printer accepted the sign-in but never agreed to send its reports.")
    }

    private suspend fun ask(client: Mqtt3AsyncClient) {
      hasAsked = true
      // Should the connection be gone, listening finds that out next.
      publish(client, FULL_STATE_REQUEST)
    }

    /** Sent once, without asking for a receipt, so that it can never arrive twice. */
    private suspend fun publish(client: Mqtt3AsyncClient, payload: String): Boolean = try {
      withTimeoutOrNull(stepTimeout) {
        client.publishWith()
          .topic("device/${target.serial}/request")
          .qos(MqttQos.AT_MOST_ONCE)
          .payload(payload.encodeToByteArray())
          .send()
          .await()
      } != null
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      false
    }

    private fun accept(message: Event.Message): ReportKind =
      merger.accept(message.text, now()).also { if (it == ReportKind.FULL) hasFullReport = true }

    suspend fun listen(listenFor: Duration, untilFull: Boolean): StatusProblem? {
      var isClosed = false
      withTimeoutOrNull(listenFor) {
        for (event in events) {
          when (event) {
            is Event.Message -> {
              val kind = accept(event)
              reports += ReceivedReport(event.text, kind)
              if (untilFull && kind == ReportKind.FULL) break
            }
            Event.Closed -> {
              isClosed = true
              break
            }
            Event.WaitedLongEnough -> Unit
          }
        }
      }
      wasClosedAfterAsking = isClosed && hasAsked
      return when {
        merger.state != null -> null
        isClosed -> closed("before sending a status report")
        reports.isNotEmpty() -> StatusProblem(
          Kind.NO_REPORT,
          "Signed in, and messages arrived within $listenFor, but none of them was a status report.",
        )
        else -> StatusProblem(Kind.NO_REPORT, "Signed in, but the printer sent no report within $listenFor.")
      }
    }

    /** Passes on each state until the connection ends. Keeps no reports, as this can go on for weeks. */
    suspend fun followReports(client: Mqtt3AsyncClient, fullWithin: Duration, heard: suspend (Heard) -> Unit): StatusProblem = coroutineScope {
      heard(Heard.Connected { command -> publish(client, command.json()) })
      // An event like the others, as a timeout around receiving could lose one that arrived just then.
      val timer = launch {
        delay(fullWithin)
        events.trySend(Event.WaitedLongEnough)
      }
      val started = TimeSource.Monotonic.markNow()
      var hasWaited = false
      var isFirst = true
      suspend fun pass() {
        val state = merger.state ?: return
        heard(Heard.State(state, isFirst, merger.control))
        isFirst = false
      }
      for (event in events) {
        when (event) {
          is Event.Message -> {
            val kind = accept(event)
            merger.answer?.let { heard(Heard.Answered(it)) }
            val isStatus = kind == ReportKind.FULL || kind == ReportKind.PARTIAL
            if (isStatus && (hasFullReport || hasWaited)) pass()
          }
          Event.WaitedLongEnough -> {
            hasWaited = true
            if (merger.state == null) {
              heard(Heard.Silence(StatusProblem(Kind.NO_REPORT, "Signed in, but the printer sent no report within $fullWithin.")))
            } else if (isFirst) {
              pass()
            }
          }
          Event.Closed -> {
            if (isFirst) pass()
            break
          }
        }
      }
      timer.cancel()
      // Later than this it is a connection that broke, not an answer to having been asked.
      wasClosedAfterAsking = hasAsked && started.elapsedNow() < OVER_ASKING
      closed(if (merger.state == null) "before sending a status report" else "while it was being read")
    }

    private fun closed(whenItWas: String) =
      StatusProblem(Kind.CONNECTION_CLOSED, "The printer closed the connection $whenItWas.")

    private fun connectProblem(error: Exception): StatusProblem {
      val causes = generateSequence<Throwable>(error) { it.cause }.take(MAX_CAUSES).toList()
      val where = "port ${target.port} of ${target.host}"
      causes.firstNotNullOfOrNull { it as? Mqtt3ConnAckException }?.let { return refusedSignIn(it.mqttMessage.returnCode) }
      trust.presented?.takeUnless { it.isForSerial }?.let {
        return StatusProblem(
          Kind.WRONG_PRINTER,
          "The certificate is for '${it.commonName ?: "no name"}', not for the serial given. This is another printer, " +
            "or the serial has a typo. The access code was not sent.",
        )
      }
      if (trust.isPinBroken) {
        return StatusProblem(
          Kind.CERTIFICATE_CHANGED,
          "This is not the printer that was added (its certificate changed). The access code was not sent.",
        )
      }
      trust.presented?.takeIf { trust.isIssuerRefused }?.let { return unknownIssuer(it) }
      if (causes.any { it is ConnectException || it is NoRouteToHostException }) {
        return if (causes.any { it.message.orEmpty().contains("refused", ignoreCase = true) }) {
          StatusProblem(
            Kind.PORT_CLOSED,
            "Connection refused at $where. What is at that address does not offer printer status, or a firewall turned " +
              "the connection away.",
          )
        } else {
          StatusProblem(
            Kind.UNREACHABLE,
            "Could not reach $where. The printer is off, the address is wrong, or the network does not let this " +
              "machine through to it.",
          )
        }
      }
      if (tlsVersion != null) {
        return StatusProblem(Kind.SIGN_IN_FAILED, "The secure connection was made, but the printer did not answer the sign-in.")
      }
      val detail = causes.lastOrNull { it is SSLException }?.message?.let { " ($it)" }.orEmpty()
      return StatusProblem(Kind.TLS_FAILED, "$where is open, but no secure connection could be made with TLS 1.2$detail.".capitalized())
    }

    private fun unknownIssuer(certificate: PresentedCertificate): StatusProblem {
      val now = Instant.now()
      val isOutOfDate = now < certificate.validFrom || now > certificate.validUntil
      return StatusProblem(
        Kind.UNKNOWN_ISSUER,
        "This device's certificate was not issued by a Bambu Lab authority this version of Printdesk knows. " +
          "It names '${certificate.issuer}' as its issuer" +
          (if (isOutOfDate) ", and is valid only from ${certificate.validFrom} to ${certificate.validUntil}" else "") +
          ". The access code was not sent.",
      )
    }

    private fun refusedSignIn(code: Mqtt3ConnAckReturnCode) = when (code) {
      Mqtt3ConnAckReturnCode.BAD_USER_NAME_OR_PASSWORD, Mqtt3ConnAckReturnCode.NOT_AUTHORIZED ->
        StatusProblem(Kind.NOT_AUTHORIZED, "The printer refused the access code.")
      else -> StatusProblem(Kind.SIGN_IN_FAILED, "The printer refused the sign-in: ${code.name.lowercase().replace('_', ' ')}.")
    }

    private suspend fun close(client: Mqtt3AsyncClient) {
      withTimeoutOrNull(CLOSE_TIMEOUT) {
        try {
          client.disconnect().await()
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          // Already closed, or never open.
        }
      }
    }
  }

  private sealed interface Event {
    class Message(val text: String) : Event
    data object Closed : Event
    data object WaitedLongEnough : Event
  }

  private companion object {
    const val USERNAME = "bblp"
    const val FULL_STATE_REQUEST = """{"pushing":{"sequence_id":"0","command":"pushall"}}"""
    const val KEEP_ALIVE_SECONDS = 30
    const val MAX_CAUSES = 10
    val CLOSE_TIMEOUT = 2.seconds
    val OVER_ASKING = 10.seconds
  }
}

private fun String.capitalized() = replaceFirstChar(Char::uppercase)

/**
 * Accepts only a certificate whose common name is the serial, and keeps what was presented. Once a
 * fingerprint is pinned no other certificate is accepted, and the issuer no longer matters. Until
 * then a known authority must have issued it, or a person must have accepted this very one (D101).
 *
 * Refusing here ends the TLS handshake, and the sign-in that carries the access code is only sent
 * over a finished one.
 */
internal class PrinterTrustManager(private val target: PrinterTarget, private val authorities: PrinterAuthorities) : X509ExtendedTrustManager() {
  @Volatile var presented: PresentedCertificate? = null
    private set
  val isPinBroken get() = target.pinnedSha256 != null && presented?.let { it.sha256 != target.pinnedSha256 } == true
  val isIssuerRefused get() = presented?.let { it.isIssuerKnown == false && it.sha256 != target.acceptedSha256 } == true

  private fun check(chain: Array<out X509Certificate>) {
    val leaf = chain.firstOrNull() ?: throw CertificateException("no certificate was presented")
    val commonName = LdapName(leaf.subjectX500Principal.name).rdns
      .firstOrNull { it.type.equals("CN", ignoreCase = true) }?.value as? String
    val isForSerial = commonName == target.serial
    val certificate = PresentedCertificate(
      commonName = commonName,
      issuer = leaf.issuerX500Principal.name.take(MAX_NAME),
      validFrom = leaf.notBefore.toInstant(),
      validUntil = leaf.notAfter.toInstant(),
      sha256 = leaf.sha256(),
      isForSerial = isForSerial,
      sentCount = chain.size,
      isIssuerKnown = if (isForSerial && target.pinnedSha256 == null) authorities.issued(leaf, chain.drop(1)) else null,
    )
    presented = certificate
    if (!certificate.isForSerial) throw CertificateException("the certificate is for another serial")
    if (isPinBroken) throw CertificateException("the certificate is not the pinned one")
    if (isIssuerRefused) throw CertificateException("no known authority issued the certificate")
  }

  override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = check(chain)
  override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String, socket: Socket) = check(chain)
  override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String, engine: SSLEngine) = check(chain)

  private fun refuseClients(): Nothing = throw CertificateException("this side is never the server")
  override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = refuseClients()
  override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String, socket: Socket) = refuseClients()
  override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String, engine: SSLEngine) = refuseClients()

  override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

  private companion object {
    /** A name is whatever the other side says it is, so a very long one is cut. */
    const val MAX_NAME = 200
  }
}

/** The MQTT library takes a factory, not a trust manager. */
private class FixedTrustManagerFactory(manager: TrustManager) : TrustManagerFactory(
  object : TrustManagerFactorySpi() {
    override fun engineInit(keyStore: KeyStore?) = Unit
    override fun engineInit(parameters: ManagerFactoryParameters?) = Unit
    override fun engineGetTrustManagers() = arrayOf(manager)
  },
  object : Provider("printdesk", "1", "") {},
  "fixed",
)
