package app.printdesk.server

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Base64
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * Four seconds of video of [DrawnScene]'s pictures 0 to 59, as raw H.264: 640 by 360, 15 a second, one in
 * 15 stands on its own, and two slices to each. Made once from the pictures with
 * `ffmpeg -framerate 15 -i f%03d.png -pix_fmt yuv420p -c:v libx264 -profile:v main -bf 0 -g 15
 * -x264-params slices=2:scenecut=0:repeat-headers=1 -crf 26 -bsf:v filter_units=remove_types=6 -f h264 drawn.h264`.
 */
object DrawnVideo {
  const val PER_SECOND = 15

  /** The pieces of each picture. */
  val pictures: List<List<ByteArray>> by lazy {
    val pictures = mutableListOf<MutableList<ByteArray>>()
    for (nal in nals(checkNotNull(javaClass.getResourceAsStream("/drawn.h264")).readBytes())) {
      val begins = nal.nalType == NAL_SPS || (nal.nalType == NAL_SLICE && nal[1].toInt() and 0x80 != 0)
      if (begins) pictures += mutableListOf<ByteArray>()
      pictures.last() += nal
    }
    pictures
  }
  val sps get() = pictures[0].first { it.nalType == NAL_SPS }
  val pps get() = pictures[0].first { it.nalType == NAL_PPS }

  private fun nals(bytes: ByteArray): List<ByteArray> {
    val starts = (0..bytes.size - 3).filter { bytes[it].toInt() == 0 && bytes[it + 1].toInt() == 0 && bytes[it + 2].toInt() == 1 }
    return starts.mapIndexed { at, start ->
      var end = starts.getOrNull(at + 1) ?: bytes.size
      while (bytes[end - 1].toInt() == 0) end--
      bytes.copyOfRange(start + 3, end)
    }
  }
}

/** [nals] as RTP packets, with what is longer than [most] in several. */
fun rtp(nals: List<ByteArray>, time: Long, firstNumber: Int, most: Int = 400, marks: Boolean = true): List<ByteArray> {
  val loads = nals.flatMap { nal ->
    if (nal.size <= most) return@flatMap listOf(nal)
    val parts = (1 until nal.size step most).map { it to minOf(it + most, nal.size) }
    parts.mapIndexed { at, (from, to) ->
      val head = nal.nalType or (if (at == 0) 0x80 else 0) or (if (at == parts.lastIndex) 0x40 else 0)
      byteArrayOf(((nal[0].toInt() and 0xE0) or 28).toByte(), head.toByte()) + nal.copyOfRange(from, to)
    }
  }
  return loads.mapIndexed { at, load ->
    val number = firstNumber + at
    byteArrayOf(
      0x80.toByte(), (96 or if (marks && at == loads.lastIndex) 0x80 else 0).toByte(), (number shr 8).toByte(), number.toByte(),
      (time shr 24).toByte(), (time shr 16).toByte(), (time shr 8).toByte(), time.toByte(), 0, 0, 0, 7,
    ) + load
  }
}

/**
 * Just enough of a P2S's or X1's camera to test against, on this machine only: RTSP inside TLS, a sign-in
 * with Digest, and [DrawnVideo] over and over in the same connection.
 */
class FakeVideoCamera(
  serial: String = TEST_SERIAL,
  certificate: String = "first",
  issued: Issued = Issued.BY_ROOT,
  private val every: Long = 1000L / DrawnVideo.PER_SECOND,
) : AutoCloseable {
  @Volatile var behaviour = Behaviour.SHOWS
  /** Ends each connection after that many pictures. */
  @Volatile var endsAfter: Int? = null
  @Volatile var signIn = Ask.DIGEST
  /** Whether the parameters are in the description as well as in the video. */
  @Volatile var describesParameters = true
  @Volatile var sessionTimeout = 60

  enum class Behaviour { SHOWS, CLOSES_AT_ONCE, REFUSES_CODE, HANGS_UP_ON_CODE, SENDS_H265, HAS_NO_VIDEO, IS_FULL, SAYS_NOTHING, STALLS, CLOCK_STANDS_STILL, LOSES_A_PACKET, SENDS_NONSENSE }
  enum class Ask { NOTHING, BASIC, DIGEST, DIGEST_WITH_QUALITY, STALE_ONCE }

  /** The first line of each request, and the sign-ins among them. */
  val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())
  val signIns: MutableList<String> = Collections.synchronizedList(mutableListOf())
  val connections = AtomicInteger()
  val open = AtomicInteger()
  val mostOpen = AtomicInteger()

  private val tls = TestCertificates.tls(serial, certificate, issued).socketFactory
  private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
  val port: Int = server.localPort

  fun source(patience: CameraPatience = CameraPatience(), framesPort: Int = PrinterCameras.FRAMES_PORT): CameraSource =
    HereOnly(PrinterCameras(patience, TestCertificates.authorities, framesPort, videoPort = port))

  init {
    thread(isDaemon = true, name = "fake-video-camera") {
      while (!server.isClosed) {
        val plain = try {
          server.accept()
        } catch (_: IOException) {
          break
        }
        thread(isDaemon = true, name = "fake-video-camera-connection") {
          connections.incrementAndGet()
          mostOpen.accumulateAndGet(open.incrementAndGet(), ::maxOf)
          try {
            plain.use { if (behaviour != Behaviour.CLOSES_AT_ONCE) (tls.createSocket(it, null, it.port, true) as SSLSocket).use { socket -> Session(socket).serve() } }
          } catch (_: IOException) {
            // The client went away; the test looks at its side.
          } finally {
            open.decrementAndGet()
          }
        }
      }
    }
  }

  override fun close() = server.close()

  private inner class Session(private val socket: SSLSocket) {
    private val input by lazy { BufferedInputStream(socket.inputStream) }
    private val output: OutputStream by lazy { socket.outputStream }
    private var staleSent = false

    fun serve() {
      socket.useClientMode = false
      socket.soTimeout = 20_000
      socket.startHandshake()
      while (true) {
        val lines = generateSequence { line()?.ifEmpty { null } }.toList()
        val first = lines.firstOrNull() ?: return
        requests += first
        val (method, uri) = first.split(' ')
        val headers = lines.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        fun answer(status: String, vararg more: String, body: String = "") = synchronized(output) {
          output.write((listOf("RTSP/1.0 $status", "CSeq: ${headers["cseq"]}") + more).joinToString("\r\n", postfix = "\r\n\r\n$body").encodeToByteArray())
          output.flush()
        }
        val said = headers["authorization"]
        if (said != null) signIns += said
        if (said != null && behaviour == Behaviour.HANGS_UP_ON_CODE) return
        if (signIn != Ask.NOTHING && (said == null || !isRight(said, method, uri) || behaviour == Behaviour.REFUSES_CODE)) {
          answer("401 Unauthorized", *asks())
          continue
        }
        if (said != null && signIn == Ask.STALE_ONCE && !staleSent) {
          staleSent = true
          answer("401 Unauthorized", """WWW-Authenticate: Digest realm="camera", nonce="fresh", stale=TRUE""")
          continue
        }
        when (method) {
          "DESCRIBE" -> description().let { answer("200 OK", "Content-Base: $uri/", "Content-Type: application/sdp", "Content-Length: ${it.length}", body = it) }
          "SETUP" -> if (behaviour == Behaviour.IS_FULL) answer("453 Not Enough Bandwidth") else answer("200 OK", "Transport: RTP/AVP/TCP;unicast;interleaved=0-1", "Session: 4711;timeout=$sessionTimeout")
          "PLAY" -> {
            answer("200 OK", "Session: 4711")
            thread(isDaemon = true, name = "fake-video") {
              try {
                show()
              } catch (_: IOException) {
                // It is not watched any more.
              }
            }
          }
          else -> answer("200 OK")
        }
      }
    }

    private fun asks() = when (signIn) {
      Ask.BASIC -> arrayOf("""WWW-Authenticate: Basic realm="camera"""")
      Ask.DIGEST_WITH_QUALITY -> arrayOf("""WWW-Authenticate: Basic realm="camera"""", """WWW-Authenticate: Digest realm="camera", qop="auth,auth-int", nonce="abc", opaque="xyz", algorithm=MD5""")
      else -> arrayOf("""WWW-Authenticate: Digest realm="camera", nonce="abc"""")
    }

    private fun isRight(said: String, method: String, uri: String): Boolean {
      if (signIn == Ask.BASIC) return said == "Basic " + Base64.getEncoder().encodeToString("bblp:$TEST_CODE".encodeToByteArray())
      fun part(name: String) = Regex("""\b$name="?([^",]*)""").find(said)?.groupValues?.get(1).orEmpty()
      val who = md5("bblp:camera:$TEST_CODE")
      val what = md5("$method:$uri")
      val quality = if (signIn == Ask.DIGEST_WITH_QUALITY) ":${part("nc")}:${part("cnonce")}:auth" else ""
      return part("uri") == uri && part("response") == md5("$who:${part("nonce")}$quality:$what")
    }

    private fun description() = buildString {
      append("v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\ns=camera\r\nt=0 0\r\n")
      if (behaviour == Behaviour.HAS_NO_VIDEO) return@buildString
      val codec = if (behaviour == Behaviour.SENDS_H265) "H265" else "H264"
      append("m=video 0 RTP/AVP 96\r\na=rtpmap:96 $codec/90000\r\n")
      if (describesParameters) append("a=fmtp:96 packetization-mode=1;sprop-parameter-sets=${listOf(DrawnVideo.sps, DrawnVideo.pps).joinToString(",") { Base64.getEncoder().encodeToString(it) }}\r\n")
      append("a=control:track1\r\n")
    }

    private fun show() {
      if (behaviour == Behaviour.SAYS_NOTHING) return
      var number = 65_500
      var at = 0
      while (true) {
        val nals = DrawnVideo.pictures[at % DrawnVideo.pictures.size]
        val time = if (behaviour == Behaviour.CLOCK_STANDS_STILL) 5_000L else at * 90_000L / DrawnVideo.PER_SECOND
        val packets = rtp(nals, time, number)
        number = (number + packets.size) and 0xFFFF
        for ((which, packet) in packets.withIndex()) {
          if (behaviour == Behaviour.LOSES_A_PACKET && at % 15 == 3 && which == 0) continue
          val sent = if (behaviour == Behaviour.SENDS_NONSENSE) ByteArray(packet.size) { 7 } else packet
          synchronized(output) { output.write(byteArrayOf('$'.code.toByte(), 0, (sent.size shr 8).toByte(), sent.size.toByte()) + sent) }
        }
        synchronized(output) { output.flush() }
        if (++at == endsAfter) return socket.close()
        if (behaviour == Behaviour.STALLS && at == 3) return
        Thread.sleep(every)
      }
    }

    private fun line(): String? {
      val text = ByteArrayOutputStream()
      while (true) {
        val byte = input.read()
        if (byte < 0) return null
        if (byte == '\n'.code) return text.toString().trimEnd('\r')
        text.write(byte)
      }
    }

    private fun md5(text: String) = MessageDigest.getInstance("MD5").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
  }
}
