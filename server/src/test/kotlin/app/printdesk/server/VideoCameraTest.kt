package app.printdesk.server

import app.printdesk.status.CameraKind
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

private val HASTY = CameraPatience(step = 700.milliseconds, picture = 600.milliseconds)

class VideoCameraTest {
  private fun target(code: String = TEST_CODE, pin: String? = null) = PrinterTarget("127.0.0.1", TEST_SERIAL, code, pinnedSha256 = pin)

  private fun FakeVideoCamera.watch(target: PrinterTarget = target(), seen: (CameraPart) -> Unit = {}): CameraProblem =
    runBlocking { source(HASTY).watch(target, CameraKind.VIDEO, seen) }.also {
      for (secret in listOf(TEST_CODE, TEST_SERIAL, "127.0.0.1")) assertTrue(secret !in it.message, it.message)
    }

  // ---- The connection ----

  @Test
  fun `video is passed on as it was sent, in pieces a player takes`() = FakeVideoCamera(every = 5).use { camera ->
    camera.endsAfter = 40
    val seen = mutableListOf<CameraPart>()
    assertEquals(CameraProblem.Kind.DROPPED, camera.watch { seen += it }.kind)
    val start = seen.first() as CameraPart.VideoStart
    assertEquals(Triple("avc1.4D4016", 640, 360), Triple(start.codec, start.width, start.height))
    val pictures = seen.drop(1).map { it as CameraPart.VideoPicture }
    // The last is held back, as how long it is shown is never known.
    assertEquals(39, pictures.size)
    assertEquals(listOf(0, 15, 30), pictures.indices.filter { pictures[it].isKey })
    pictures.forEachIndexed { at, picture -> assertContentEquals(Mp4.sample(DrawnVideo.pictures[at]), picture.bytes.box("mdat"), "picture $at") }
    assertEquals(listOf("DESCRIBE", "DESCRIBE", "SETUP", "PLAY"), camera.requests.map { it.substringBefore(' ') })
    assertTrue(camera.requests.none { TEST_CODE in it }, "the code is in no address")
  }

  @Test
  fun `every way a printer may ask for the sign-in is understood, and the better one taken`() = FakeVideoCamera(every = 5).use { camera ->
    camera.endsAfter = 3
    for (ask in FakeVideoCamera.Ask.entries) {
      camera.signIn = ask
      camera.signIns.clear()
      var count = 0
      assertEquals(CameraProblem.Kind.DROPPED, camera.watch { count++ }.kind, "$ask")
      assertTrue(count > 1, "$ask")
      assertTrue(camera.signIns.all { it.startsWith(if (ask == FakeVideoCamera.Ask.BASIC) "Basic" else "Digest") }, "$ask")
    }
  }

  @Test
  fun `a wrong code is offered once`() = FakeVideoCamera().use { camera ->
    val refused = camera.watch(target(code = "87654321"))
    assertEquals(CameraProblem.Kind.REFUSED, refused.kind)
    assertEquals(1, camera.signIns.size)
    camera.behaviour = FakeVideoCamera.Behaviour.HANGS_UP_ON_CODE
    assertEquals(CameraProblem.Kind.TURNED_AWAY, camera.watch().kind)
    assertEquals(2, camera.signIns.size)
  }

  @Test
  fun `the access code goes only to the printer that was added`() {
    FakeVideoCamera(issued = Issued.BY_STRANGER).use { camera ->
      assertEquals(CameraProblem.Kind.NOT_TRUSTED, camera.watch().kind)
      assertEquals(0, camera.requests.size)
    }
    FakeVideoCamera().use { camera ->
      assertEquals(CameraProblem.Kind.NOT_TRUSTED, camera.watch(target(pin = "ab".repeat(32))).kind)
      assertEquals(0, camera.requests.size)
    }
  }

  @Test
  fun `what keeps the video from showing is told apart`() = FakeVideoCamera(every = 5).use { camera ->
    for ((behaviour, kind) in mapOf(
      FakeVideoCamera.Behaviour.CLOSES_AT_ONCE to CameraProblem.Kind.UNREACHABLE,
      FakeVideoCamera.Behaviour.SENDS_H265 to CameraProblem.Kind.NOT_SUPPORTED,
      FakeVideoCamera.Behaviour.HAS_NO_VIDEO to CameraProblem.Kind.NOT_SUPPORTED,
      FakeVideoCamera.Behaviour.IS_FULL to CameraProblem.Kind.TURNED_AWAY,
      FakeVideoCamera.Behaviour.SAYS_NOTHING to CameraProblem.Kind.DROPPED,
      FakeVideoCamera.Behaviour.STALLS to CameraProblem.Kind.DROPPED,
      FakeVideoCamera.Behaviour.SENDS_NONSENSE to CameraProblem.Kind.DROPPED,
    )) {
      camera.behaviour = behaviour
      lateinit var problem: CameraProblem
      assertTrue(measureTime { problem = camera.watch() } < 5.seconds, "$behaviour")
      assertEquals(kind, problem.kind, "$behaviour: ${problem.message}")
    }
    camera.behaviour = FakeVideoCamera.Behaviour.SENDS_H265
    assertTrue("H265" in camera.watch().message)
  }

  @Test
  fun `after a lost packet it goes on with a picture that stands on its own`() = FakeVideoCamera(every = 2).use { camera ->
    camera.behaviour = FakeVideoCamera.Behaviour.LOSES_A_PACKET
    camera.endsAfter = 32
    val pictures = mutableListOf<CameraPart.VideoPicture>()
    camera.watch { if (it is CameraPart.VideoPicture) pictures += it }
    // 0 to 2, 15 to 17, and 30, as 31 is held back.
    assertEquals(listOf(true, false, false, true, false, false, true), pictures.map { it.isKey })
  }

  @Test
  fun `a clock that stands still does not hold the video up`() = FakeVideoCamera(every = 20).use { camera ->
    camera.behaviour = FakeVideoCamera.Behaviour.CLOCK_STANDS_STILL
    camera.describesParameters = false
    camera.endsAfter = 20
    val times = mutableListOf<Long>()
    camera.watch { if (it is CameraPart.VideoPicture) times += it.time }
    assertEquals(19, times.size)
    assertTrue(times.zipWithNext().all { (a, b) -> b > a })
    assertTrue(times.last() - times.first() in 18 * 90L * 15..18 * 90L * 200, "it goes by when they came: ${times.last() - times.first()}")
  }

  @Test
  fun `a long session is kept up`() = FakeVideoCamera().use { camera ->
    camera.sessionTimeout = 5
    runBlocking {
      val watching = launch(Dispatchers.Default) { camera.source().watch(target(), CameraKind.VIDEO) {} }
      eventually { true.takeIf { camera.requests.any { it.startsWith("OPTIONS") } } }
      assertTrue(measureTime { watching.cancelAndJoin() } < 2.seconds)
      eventually { true.takeIf { camera.open.get() == 0 } }
    }
  }

  // ---- The video itself ----

  @Test
  fun `pictures are put together however they were packed`() {
    fun taken(vararg packets: List<ByteArray>): List<AccessUnit> = mutableListOf<AccessUnit>().also { units -> H264Packets { units += it }.run { packets.forEach { it.forEach(::take) } } }
    val (first, second, third) = DrawnVideo.pictures
    fun same(expected: List<List<ByteArray>>, units: List<AccessUnit>) =
      assertEquals(expected.map { nals -> nals.map { it.toList() } }, units.map { unit -> unit.nals.map { it.toList() } })

    val one = rtp(first, 1_000, 10)
    same(listOf(first), taken(one))
    // Nothing marks the end, but the clock moves on.
    same(listOf(first), taken(rtp(first, 1_000, 10, marks = false), rtp(second, 7_000, 10 + one.size, marks = false)))
    // Neither, so only that a slice begins another picture tells.
    val two = rtp(second, 1_000, 10 + one.size, marks = false)
    same(listOf(first, second), taken(rtp(first, 1_000, 10, marks = false), two, rtp(third, 1_000, 10 + one.size + two.size, marks = false)))
    // Several in one packet.
    val small = first.filter { it.nalType != NAL_IDR }
    val together = byteArrayOf(24) + small.map { byteArrayOf((it.size shr 8).toByte(), it.size.toByte()) + it }.reduce(ByteArray::plus)
    same(listOf(first), taken(rtp(listOf(together), 1_000, 1, most = 10_000, marks = false), rtp(first - small.toSet(), 1_000, 2)))
    // What is cut short or makes no sense is passed over.
    same(emptyList(), taken(listOf(ByteArray(0), ByteArray(12), byteArrayOf(0x80.toByte(), 96) + ByteArray(10) + byteArrayOf(24, 0x7F, 0x7F, 1), one[0].copyOf(13))))
  }

  @Test
  fun `the picture's size is read, and what makes no sense is not`() {
    val shape = assertNotNull(VideoShape.of(DrawnVideo.sps))
    assertEquals(640 to 360, shape.width to shape.height)
    // High profile, 1920 by 1080, as in the examples of many encoders.
    val high = VideoShape.of(hex("6764002aacd940780227e5c05a808080a0000003002000000781e3068490"))
    assertEquals(Triple("avc1.64002A", 1920, 1080), high?.let { Triple(it.codec, it.width, it.height) })
    for (size in 0 until 8) assertNull(VideoShape.of(DrawnVideo.sps.copyOf(size)), "$size bytes")
    assertNull(VideoShape.of(ByteArray(40)))
  }

  private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}

/** What is in the first box of that [type], at the top or within a fragment's. */
internal fun ByteArray.box(type: String): ByteArray = boxes().firstOrNull { it.first == type }?.second ?: error("no $type")

private fun ByteArray.boxes(): List<Pair<String, ByteArray>> {
  val all = mutableListOf<Pair<String, ByteArray>>()
  var at = 0
  while (at + 8 <= size) {
    val length = java.nio.ByteBuffer.wrap(this, at, 4).getInt()
    val type = copyOfRange(at + 4, at + 8).decodeToString()
    val inside = copyOfRange(at + 8, at + length)
    all += type to inside
    if (type in setOf("moof", "traf")) all += inside.boxes()
    at += length
  }
  return all
}

/** When it is shown, in ninety-thousandths of a second. */
internal val CameraPart.VideoPicture.time get() = java.nio.ByteBuffer.wrap(bytes.box("tfdt"), 4, 8).getLong()
