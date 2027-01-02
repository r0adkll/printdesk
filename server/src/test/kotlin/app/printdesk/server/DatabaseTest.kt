package app.printdesk.server

import app.cash.sqldelight.db.SqlDriver
import app.printdesk.model.PresetKind
import app.printdesk.model.SavePreset
import app.printdesk.server.db.PrintdeskDb
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Several writing at once, as requests, machines and slicers do (D119). */
class DatabaseTest {
  private fun inFolder(block: (File) -> Unit) {
    val dir = Files.createTempDirectory("printdesk-test").toFile()
    try {
      block(dir)
    } finally {
      dir.deleteRecursively()
    }
  }

  private fun preset(name: String, value: String) = JsonObject(mapOf("layer_height" to JsonPrimitive(value))).let { SavePreset(PresetKind.PROCESS, name, "bambu", "1", it, it) }

  @Test
  fun `saving something that has to be looked up first waits for whoever is writing`() = inFolder { dir ->
    val graph = ServerGraph(Config(dir, 0), { TEST_NOW })
    val isWriting = CountDownLatch(1)
    val other = thread {
      graph.db.transaction {
        graph.db.slicedFileQueries.saveSetting("a", "b")
        isWriting.countDown()
        Thread.sleep(300)
      }
    }
    isWriting.await()

    assertEquals("Case", graph.settings.savePreset(preset("Case", "0.2")).preset.name)

    other.join()
    graph.close()
  }

  @Test
  fun `many that read and then write at once are all served, and nothing is lost`() = inFolder { dir ->
    val graph = ServerGraph(Config(dir, 0), { TEST_NOW })
    val failures = AtomicInteger()
    List(8) { who ->
      thread {
        repeat(40) { turn ->
          try {
            // Each adds a version to the same preset, whose number goes by the last one.
            graph.settings.savePreset(preset("Shared", "$who.$turn"))
          } catch (_: Exception) {
            failures.incrementAndGet()
          }
        }
      }
    }.forEach { it.join() }

    assertEquals(0, failures.get())
    assertEquals(320, graph.settings.presets().single().latestVersion)
    graph.close()
  }

  @Test
  fun `a transaction that never got its turn leaves nothing behind on its thread`() = inFolder { dir ->
    val file = File(dir, "db/printdesk.db")
    val driver: SqlDriver = openDatabase(file, patience = 50.milliseconds)
    val db = PrintdeskDb(driver)
    fun save(value: String) = db.transaction { db.slicedFileQueries.saveSetting("a", value) }
    DriverManager.getConnection("jdbc:sqlite:${file.path}").use { other ->
      other.createStatement().use { it.execute("BEGIN IMMEDIATE") }
      assertTrue(assertFailsWith<Exception> { save("1") }.isDatabaseBusy)
    }

    save("2")

    // Seen by another, so it was really saved.
    var seen: String? = null
    thread { seen = db.slicedFileQueries.setting("a").executeAsOne() }.join()
    assertEquals("2", seen)
  }
}
