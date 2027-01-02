package app.printdesk.server

import app.printdesk.status.CameraKind
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

private val HASTY = CameraPatience(step = 700.milliseconds, picture = 600.milliseconds)

class FrameCameraTest {
  private fun target(code: String = TEST_CODE, serial: String = TEST_SERIAL, pin: String? = null) = PrinterTarget("127.0.0.1", serial, code, pinnedSha256 = pin)

  private fun FakeFrameCamera.watch(target: PrinterTarget = target(), seen: (CameraPart) -> Unit = {}): CameraProblem =
    runBlocking { source(HASTY).watch(target, CameraKind.FRAMES, seen) }.also {
      for (secret in listOf(TEST_CODE, TEST_SERIAL, "127.0.0.1")) assertTrue(secret !in it.message, it.message)
    }

  @Test
  fun `the sign-in is the 80 bytes a printer expects`() {
    val packet = signInPacket(TEST_CODE)
    assertEquals(80, packet.size)
    assertContentEquals(byteArrayOf(0x40, 0, 0, 0, 0, 0x30, 0, 0) + ByteArray(8), packet.copyOf(16))
    assertContentEquals("bblp".encodeToByteArray() + ByteArray(28), packet.copyOfRange(16, 48))
    assertContentEquals(TEST_CODE.encodeToByteArray() + ByteArray(24), packet.copyOfRange(48, 80))
  }

  @Test
  fun `pictures are passed on whole until the printer ends it`() = FakeFrameCamera().use { camera ->
    camera.endsAfter = 3
    val seen = mutableListOf<ByteArray>()
    assertEquals(CameraProblem.Kind.DROPPED, camera.watch { seen += it.bytes }.kind)
    assertEquals(3, seen.size)
    seen.forEachIndexed { at, picture -> assertContentEquals(DrawnScene.jpeg(at + 1), picture) }
  }

  @Test
  fun `a wrong code is told from a connection that broke`() = FakeFrameCamera().use { camera ->
    assertEquals(CameraProblem.Kind.TURNED_AWAY, camera.watch(target(code = "87654321")).kind)
    camera.behaviour = FakeFrameCamera.Behaviour.BREAKS_WITHIN_ONE
    assertEquals(CameraProblem.Kind.DROPPED, camera.watch().kind)
  }

  @Test
  fun `a code that fits in no sign-in is not sent`() = FakeFrameCamera().use { camera ->
    assertEquals(CameraProblem.Kind.REFUSED, camera.watch(target(code = "1".repeat(33))).kind)
    assertEquals(0, camera.connections.get())
  }

  @Test
  fun `the access code goes only to the printer that was added`() {
    FakeFrameCamera(serial = "01P00A000000001").use { camera ->
      assertEquals(CameraProblem.Kind.NOT_TRUSTED, camera.watch().kind)
      assertEquals(0, camera.signIns.size)
    }
    FakeFrameCamera(issued = Issued.BY_STRANGER).use { camera ->
      assertEquals(CameraProblem.Kind.NOT_TRUSTED, camera.watch().kind)
      assertEquals(0, camera.signIns.size)
    }
    FakeFrameCamera().use { camera ->
      assertEquals(CameraProblem.Kind.NOT_TRUSTED, camera.watch(target(pin = "ab".repeat(32))).kind)
      assertEquals(0, camera.signIns.size)
    }
  }

  @Test
  fun `a camera that goes quiet is given up`() = FakeFrameCamera().use { camera ->
    for (behaviour in listOf(FakeFrameCamera.Behaviour.SAYS_NOTHING, FakeFrameCamera.Behaviour.STALLS_AFTER_ONE)) {
      camera.behaviour = behaviour
      lateinit var problem: CameraProblem
      assertTrue(measureTime { problem = camera.watch() } < 5.seconds, "$behaviour")
      assertEquals(CameraProblem.Kind.DROPPED, problem.kind, "$behaviour")
      assertTrue("stopped sending" in problem.message, problem.message)
    }
  }

  @Test
  fun `what is no picture is not passed on`() = FakeFrameCamera().use { camera ->
    for (behaviour in listOf(FakeFrameCamera.Behaviour.SENDS_NONSENSE, FakeFrameCamera.Behaviour.CLAIMS_A_HUGE_ONE)) {
      camera.behaviour = behaviour
      assertEquals(CameraProblem.Kind.NOT_SUPPORTED, camera.watch { error("nothing to see") }.kind, "$behaviour")
    }
  }

  @Test
  fun `a port without a camera is unreachable, and says which port`() {
    val closed = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
    val problem = runBlocking { PrinterCameras(HASTY, TestCertificates.authorities, framesPort = closed).watch(target(), CameraKind.FRAMES) {} }
    assertEquals(CameraProblem.Kind.UNREACHABLE, problem.kind)
    assertTrue("$closed" in problem.message)
    FakeFrameCamera().use { camera ->
      for (behaviour in listOf(FakeFrameCamera.Behaviour.NO_TLS, FakeFrameCamera.Behaviour.NO_HANDSHAKE)) {
        camera.behaviour = behaviour
        assertEquals(CameraProblem.Kind.UNREACHABLE, camera.watch().kind, "$behaviour")
      }
    }
  }

  @Test
  fun `the connection is closed by the time a watch is cancelled`() = FakeFrameCamera().use { camera ->
    for (behaviour in listOf(FakeFrameCamera.Behaviour.SHOWS, FakeFrameCamera.Behaviour.SAYS_NOTHING)) {
      camera.behaviour = behaviour
      runBlocking {
        val before = camera.signIns.size
        val watching = launch(Dispatchers.Default) { camera.source().watch(target(), CameraKind.FRAMES) {} }
        eventually { true.takeIf { camera.signIns.size > before } }
        assertTrue(measureTime { watching.cancelAndJoin() } < 2.seconds)
        eventually { true.takeIf { camera.open.get() == 0 } }
      }
    }
  }
}
