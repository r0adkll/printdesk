package app.printdesk.server

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/*
 * The camera of the X1, P2 and H2 series (D121): RTSP inside TLS on port 322, with the video in the same
 * connection (RFC 2326, section 10.12). Written from the RFCs; the address, port and user are from
 * OpenBambuAPI's `video.md`.
 */

private const val PATH = "/streaming/live/1"
private const val USER = "bblp"

/** Passes on video until the connection ends. */
internal fun CameraConnection.video(seen: (CameraPart) -> Unit): CameraProblem = try {
  RtspSession(this).play(seen)
} catch (e: RtspEnd) {
  e.problem
}

private class RtspEnd(val problem: CameraProblem) : Exception(null, null, false, false)

private fun end(kind: CameraProblem.Kind, message: String): Nothing = throw RtspEnd(CameraProblem(kind, message))

private class RtspSession(private val connection: CameraConnection) {
  private class Answer(val status: Int, val headers: List<Pair<String, String>>, val body: String) {
    operator fun get(name: String) = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
    fun all(name: String) = headers.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }
  }

  private val target = connection.target
  private val socket = connection.open()
  private val input = DataInputStream(BufferedInputStream(socket.inputStream, 64 * 1024))
  private val output: OutputStream = socket.outputStream
  /** Without user and code, which belong in the sign-in only. */
  private val address = "rtsps://${target.host.let { if (':' in it) "[$it]" else it }}:${target.port}$PATH"
  private var number = 0
  private var session: String? = null
  private var signIn: SignIn? = null

  fun play(seen: (CameraPart) -> Unit): CameraProblem {
    val described = describe()
    connection.signedIn()
    val video = SdpVideo.of(described.body) ?: end(CameraProblem.Kind.NOT_SUPPORTED, "The camera offers no video.")
    if (video.codec != "H264") end(CameraProblem.Kind.NOT_SUPPORTED, "The camera sends ${video.codec.ifEmpty { "an unnamed kind of" }} video. Printdesk can only show H.264.")

    val base = described["Content-Base"] ?: described["Content-Location"] ?: address
    val setUp = ask("SETUP", video.address(base), "Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1")
    if (setUp.status != 200) refused(setUp)
    val channel = Regex("interleaved=(\\d+)").find(setUp["Transport"].orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val given = setUp["Session"].orEmpty()
    session = given.substringBefore(';').trim().ifEmpty { null }
    val timeout = Regex("timeout=(\\d+)").find(given)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 5..3600 } ?: 60
    val playing = ask("PLAY", base.takeIf { it.startsWith("rtsp") } ?: address, "Range" to "npt=0.000-")
    if (playing.status != 200) refused(playing)

    val pieces = VideoPieces(seen)
    pieces.parameters(video.parameters)
    var canShow = true
    val packets = H264Packets { unit ->
      connection.hasPicture()
      canShow = pieces.take(unit) && canShow
    }
    // The one who watches over the connection knows best how long a picture can take.
    socket.soTimeout = 0
    var spoke = TimeSource.Monotonic.markNow()
    while (canShow) {
      val first = input.read()
      when {
        first < 0 -> throw EOFException()
        first == '$'.code -> {
          val from = input.readUnsignedByte()
          val packet = ByteArray(input.readUnsignedShort()).also(input::readFully)
          if (from == channel) packets.take(packet)
        }
        // An answer to what keeps the session up, or something the printer asks, which can wait forever.
        first == '\r'.code || first == '\n'.code -> Unit
        else -> readAnswer(first)
      }
      if (spoke.elapsedNow() > (timeout / 2).seconds) {
        send("OPTIONS", address)
        spoke = TimeSource.Monotonic.markNow()
      }
    }
    return CameraProblem(CameraProblem.Kind.NOT_SUPPORTED, "The camera's video is described in a way Printdesk does not understand.")
  }

  /** Signs in on the way, as the printer asks for that once something is wanted of it. The access code is offered once. */
  private fun describe(): Answer {
    val first = try {
      ask("DESCRIBE", address, "Accept" to "application/sdp")
    } catch (_: EOFException) {
      end(CameraProblem.Kind.UNREACHABLE, "The printer closed the camera's connection at once.")
    }
    if (first.status == 200) return first
    if (first.status != 401) refused(first)
    signIn = SignIn.of(first.all("WWW-Authenticate"), USER, target.accessCode)
      ?: end(CameraProblem.Kind.NOT_SUPPORTED, "The camera asks for a kind of sign-in Printdesk does not know.")
    var answer = askSignedIn()
    // Only what was to be signed had expired. The code itself was fine.
    val again = answer.all("WWW-Authenticate").takeIf { answer.status == 401 && it.any { each -> Regex("stale=\"?true", RegexOption.IGNORE_CASE).containsMatchIn(each) } }
    if (again != null) {
      signIn = SignIn.of(again, USER, target.accessCode) ?: signIn
      answer = askSignedIn()
    }
    if (answer.status != 200) refused(answer)
    return answer
  }

  private fun askSignedIn(): Answer = try {
    ask("DESCRIBE", address, "Accept" to "application/sdp")
  } catch (e: IOException) {
    // In whatever way it says nothing, the code must not be sent again and again.
    if (connection.isGivenUp) throw e
    end(CameraProblem.Kind.TURNED_AWAY, "The printer ended the camera's connection right after the sign-in.")
  }

  private fun refused(answer: Answer): Nothing = when (answer.status) {
    401, 403 -> end(CameraProblem.Kind.REFUSED, "The printer refused the access code for its camera. It is not tried again by itself, as a printer can shut out whoever keeps sending a wrong code.")
    404 -> end(CameraProblem.Kind.NOT_SUPPORTED, "The printer has no video at the address that is known for it.")
    453, 503 -> end(CameraProblem.Kind.TURNED_AWAY, "The printer shows its camera to nobody else right now.")
    else -> end(CameraProblem.Kind.DROPPED, "The camera answered with error ${answer.status}.")
  }

  private fun ask(method: String, uri: String, vararg headers: Pair<String, String>): Answer {
    val sent = send(method, uri, *headers)
    while (true) {
      val first = input.read()
      when {
        first < 0 -> throw EOFException()
        // Video can already be on its way before the answer to PLAY.
        first == '$'.code -> {
          input.readUnsignedByte()
          input.skipNBytes(input.readUnsignedShort().toLong())
        }
        first == '\r'.code || first == '\n'.code -> Unit
        else -> readAnswer(first)?.let { if ((it["CSeq"]?.trim()?.toIntOrNull() ?: sent) == sent) return it }
      }
    }
  }

  private fun send(method: String, uri: String, vararg headers: Pair<String, String>): Int {
    val lines = mutableListOf("$method $uri RTSP/1.0", "CSeq: ${++number}", "User-Agent: Printdesk")
    signIn?.let { lines += "Authorization: ${it.header(method, uri)}" }
    session?.let { lines += "Session: $it" }
    headers.mapTo(lines) { (name, value) -> "$name: $value" }
    output.write(lines.joinToString("\r\n", postfix = "\r\n\r\n").encodeToByteArray())
    output.flush()
    return number
  }

  /** Null for what is no answer, such as a request. */
  private fun readAnswer(first: Int): Answer? {
    var left = MAX_HEADERS
    fun line(start: Int? = null): String {
      val text = StringBuilder()
      var byte = start ?: input.read()
      while (byte != '\n'.code) {
        if (byte < 0) throw EOFException()
        if (--left < 0) throw IOException("more headers than there can be")
        text.append(byte.toChar())
        byte = input.read()
      }
      return text.trimEnd('\r').toString()
    }
    val status = line(first)
    val headers = generateSequence { line().ifEmpty { null } }.map { it.substringBefore(':').trim() to it.substringAfter(':', "").trim() }.toList()
    val length = headers.firstOrNull { it.first.equals("Content-Length", ignoreCase = true) }?.second?.toIntOrNull() ?: 0
    if (length !in 0..MAX_BODY) throw IOException("more in an answer than there can be")
    val body = ByteArray(length).also(input::readFully).decodeToString()
    return if (status.startsWith("RTSP/")) Answer(status.split(' ').getOrNull(1)?.toIntOrNull() ?: 0, headers, body) else null
  }

  private companion object {
    const val MAX_HEADERS = 64 * 1024
    const val MAX_BODY = 256 * 1024
  }
}

/** The video in a session's description (RFC 4566). */
internal class SdpVideo(val codec: String, private val control: String?, val parameters: List<ByteArray>) {
  fun address(base: String): String = when {
    control == null || control == "*" -> base
    control.startsWith("rtsp", ignoreCase = true) -> control
    else -> base.trimEnd('/') + "/" + control.trimStart('/')
  }

  companion object {
    fun of(text: String): SdpVideo? {
      val lines = text.lines().map { it.trim() }
      val start = lines.indexOfFirst { it.startsWith("m=video") }
      if (start < 0) return null
      val own = lines.drop(start + 1).takeWhile { !it.startsWith("m=") }
      val type = lines[start].split(' ').getOrNull(3).orEmpty()
      fun about(name: String) = own.firstOrNull { it.startsWith("a=$name:$type ") }?.substringAfter(' ')
      val sets = about("fmtp").orEmpty().split(';').map { it.trim() }.firstOrNull { it.startsWith("sprop-parameter-sets=") }?.substringAfter('=').orEmpty()
      val parameters = sets.split(',').mapNotNull { set ->
        try {
          Base64.getDecoder().decode(set.trim()).takeIf { it.isNotEmpty() }
        } catch (_: IllegalArgumentException) {
          null
        }
      }
      return SdpVideo(about("rtpmap").orEmpty().substringBefore('/').uppercase().filter { it.isLetterOrDigit() || it == '-' }.take(20), own.firstOrNull { it.startsWith("a=control:") }?.substringAfter(':')?.trim(), parameters)
    }
  }
}

/** HTTP's ways to sign in, which RTSP borrows (RFC 2617). Digest never sends the code itself. */
internal class SignIn private constructor(private val user: String, private val code: String, private val digest: Map<String, String>?) {
  private var uses = 0

  fun header(method: String, uri: String): String {
    if (digest == null) return "Basic " + Base64.getEncoder().encodeToString("$user:$code".encodeToByteArray())
    val realm = digest["realm"].orEmpty()
    val nonce = digest["nonce"].orEmpty()
    val who = md5("$user:$realm:$code")
    val what = md5("$method:$uri")
    val isQuality = digest["qop"].orEmpty().split(',').any { it.trim().equals("auth", ignoreCase = true) }
    val count = "%08x".format(++uses)
    val own = UUID.randomUUID().toString().take(8)
    val response = md5(if (isQuality) "$who:$nonce:$count:$own:auth:$what" else "$who:$nonce:$what")
    return buildString {
      append("""Digest username="$user", realm="$realm", nonce="$nonce", uri="$uri", response="$response"""")
      if (isQuality) append(""", qop=auth, nc=$count, cnonce="$own"""")
      digest["opaque"]?.let { append(""", opaque="$it"""") }
      digest["algorithm"]?.let { append(", algorithm=$it") }
    }
  }

  companion object {
    /** Takes the better of the ways that are [offered]; null when none is known. */
    fun of(offered: List<String>, user: String, code: String): SignIn? {
      val digest = offered.filter { it.startsWith("Digest", ignoreCase = true) }.map(::parts).firstOrNull { (it["algorithm"] ?: "MD5").equals("MD5", ignoreCase = true) && "nonce" in it }
      if (digest != null) return SignIn(user, code, digest)
      return if (offered.any { it.startsWith("Basic", ignoreCase = true) }) SignIn(user, code, null) else null
    }

    private fun parts(header: String) =
      Regex("""(\w+)=(?:"([^"]*)"|([^\s,"]+))""").findAll(header).associate { it.groupValues[1].lowercase() to it.groupValues[2].ifEmpty { it.groupValues[3] } }

    private fun md5(text: String) = MessageDigest.getInstance("MD5").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
  }
}
