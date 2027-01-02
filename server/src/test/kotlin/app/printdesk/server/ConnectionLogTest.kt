package app.printdesk.server

import app.printdesk.model.SavePrinter
import app.printdesk.status.CameraState
import app.printdesk.status.SaveMachine
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import io.ktor.client.plugins.websocket.webSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import org.slf4j.LoggerFactory

private const val HOST = "192.0.2.10"

/** What [of] has logged, as it does. None of it may name what is nobody's business. */
class LogOf(of: Class<*>) : AppenderBase<ILoggingEvent>(), AutoCloseable {
  private val logger = LoggerFactory.getLogger(of) as Logger
  val lines = CopyOnWriteArrayList<String>()

  init {
    start()
    logger.addAppender(this)
  }

  override fun append(event: ILoggingEvent) {
    lines += event.formattedMessage
  }

  suspend fun says(vararg expected: String) {
    eventually { true.takeIf { lines.size >= expected.size } }
    assertEquals(expected.toList(), lines.toList())
    lines.clear()
  }

  override fun close() {
    logger.detachAppender(this)
  }
}

/** Each connection that is made, breaks or is refused is one line in the server's log, with the machine's name and nothing else of it. */
class ConnectionLogTest {
  @Test
  fun `a machine that goes, comes back and is given another code or certificate`() = FakePrinter(onRequest = listOf(FULL_REPORT)).use { printer ->
    FakePrinter(certificate = "another", onRequest = listOf(FULL_REPORT)).use { other ->
      val network = FakeNetwork(HOST to printer)
      LogOf(MachineWatch::class.java).use { log ->
        withServer(secrets = Secrets.fromText(Secrets.newKey()), printers = network, watch = QUICK) {
          val printerId = graph.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!.id
          graph.machines.save(null, SaveMachine("Left", printerId, HOST, TEST_SERIAL, TEST_CODE))
          val reads = "machine 'Left' is connected and being read"
          val broke = "the connection to machine 'Left' broke (the connection was closed), connecting again"
          log.says(reads)
          eventually { true.takeIf { printer.listenerCount == 1 } }
          printer.hangUp()
          log.says(broke, reads)

          eventually { true.takeIf { printer.listenerCount == 1 } }
          printer.code = "87654321"
          printer.hangUp()
          log.says(broke, "machine 'Left' cannot be read: the access code was refused")
          // Trying again and being refused again is nothing new.
          val tries = printer.passwords.size
          eventually { true.takeIf { printer.passwords.size > tries + 1 } }
          log.says()
          printer.code = TEST_CODE
          log.says(reads)

          eventually { true.takeIf { printer.listenerCount == 1 } }
          network.move(other, HOST)
          printer.hangUp()
          log.says(broke, "machine 'Left' cannot be read: its certificate is not the one it was added with")
        }
      }
    }
  }

  @Test
  fun `a camera that breaks off and comes back while it is watched`() = FakeFrameCamera().use { camera ->
    val key = Secrets.fromText(Secrets.newKey())
    val timing = CameraTiming(held = 10.milliseconds, retrySoon = 10.milliseconds, linger = 10.milliseconds)
    LogOf(Cameras::class.java).use { log ->
      withServer(secrets = key, cameras = camera.source(), cameraTiming = timing) {
        val printerId = graph.settings.savePrinter(null, SavePrinter("P1S", "Bambu Lab P1S"))!!.id
        graph.db.machineQueries.insertMachine("left", "Left", printerId, HOST, TEST_SERIAL, TestCertificates.fingerprint(TEST_SERIAL), key.seal(TEST_CODE, "left"), TEST_NOW, 1)
        graph.cameras.machinesChanged()
        graph.cameras.switch("left", true)
        listening.webSocket("/api/v1/machines/left/camera/live") {
          eventually { true.takeIf { graph.cameras.camera("left")?.state == CameraState.LIVE } }
          log.says("the camera of machine 'Left' is now live")
          delay(50.milliseconds)
          camera.hangUp()
          log.says("the connection to the camera of machine 'Left' broke, connecting again", "the camera of machine 'Left' is now live")
        }
      }
    }
    assertTrue(camera.signIns.size == 2)
  }
}
