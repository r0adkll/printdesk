package app.printdesk.server

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.printdesk.server.db.PrintdeskDb
import java.io.File
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class SnapshotTest {

  private fun tokenNames(database: File): List<String> {
    val driver = JdbcSqliteDriver("jdbc:sqlite:${database.path}", Properties())
    try {
      return PrintdeskDb(driver).apiTokenQueries.newestFirst().executeAsList().map { it.name }.sorted()
    } finally {
      driver.close()
    }
  }

  @Test
  fun `a snapshot is a complete database that opens on its own`() = withServer {
    graph.tokens.create("desktop")

    val file = graph.snapshots.take()

    assertEquals(File(graph.config.dataDir, "backup/printdesk.db"), file)
    assertEquals(listOf("desktop", "test"), tokenNames(file))
    assertEquals(TEST_NOW, file.lastModified())
  }

  @Test
  fun `a new snapshot replaces the old one and leaves no partial file behind`() = withServer {
    graph.snapshots.take()
    graph.tokens.create("later")

    val file = graph.snapshots.take()

    assertEquals(listOf("later", "test"), tokenNames(file))
    assertEquals(listOf("printdesk.db"), file.parentFile.list()!!.toList())
  }

  @Test
  fun `a partial file left by an interrupted run does not block the next snapshot`() = withServer {
    File(graph.config.dataDir, "backup").mkdirs()
    File(graph.config.dataDir, "backup/printdesk.db.partial").writeText("junk")

    assertEquals(listOf("test"), tokenNames(graph.snapshots.take()))
  }

  @Test
  fun `the wait runs to the next time the clock reads the chosen time`() {
    val at = LocalTime.of(2, 30)
    fun wait(now: String) = Snapshots.untilNext(LocalDateTime.parse(now), at)

    assertEquals(Duration.ofMinutes(90), wait("2026-12-29T01:00:00"))
    assertEquals(Duration.ofHours(23).plusMinutes(30), wait("2026-12-29T03:00:00"))
    assertEquals(Duration.ofDays(1), wait("2026-12-29T02:30:00"))
    assertEquals(Duration.ofMinutes(150), wait("2026-12-31T00:00:00"))
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun `the schedule takes one snapshot each night and stops when cancelled`() {
    val dir = java.nio.file.Files.createTempDirectory("printdesk-test").toFile()
    val graph = ServerGraph(Config(dir, 0))
    try {
      schedule(graph)
    } finally {
      graph.close()
      dir.deleteRecursively()
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  private fun schedule(graph: ServerGraph) {
    runTest {
      // The fake clock starts at 01:00 and follows the test's virtual time.
      val start = LocalDateTime.parse("2026-12-29T01:00:00")
      val job = graph.snapshots.schedule(this, LocalTime.of(2, 30)) { start.plusNanos(testScheduler.currentTime * 1_000_000) }

      advanceTimeBy(Duration.ofMinutes(89).toMillis()); runCurrent()
      assertFalse(graph.snapshots.file.exists())

      advanceTimeBy(Duration.ofMinutes(2).toMillis()); runCurrent()
      assertTrue(graph.snapshots.file.exists())

      graph.snapshots.file.delete()
      advanceTimeBy(Duration.ofHours(24).toMillis()); runCurrent()
      assertTrue(graph.snapshots.file.exists())

      job.cancel()
      graph.snapshots.file.delete()
      advanceTimeBy(Duration.ofHours(48).toMillis()); runCurrent()
      assertFalse(graph.snapshots.file.exists())
    }
  }

  @Test
  fun `the snapshot time defaults to half past two, can be changed or turned off, and nonsense is refused`() {
    assertEquals(LocalTime.of(2, 30), Config.fromEnv(emptyMap()).snapshotAt)
    assertEquals(LocalTime.of(1, 15), Config.fromEnv(mapOf("PRINTDESK_SNAPSHOT_AT" to "01:15")).snapshotAt)
    assertEquals(null, Config.fromEnv(mapOf("PRINTDESK_SNAPSHOT_AT" to "OFF")).snapshotAt)
    assertFailsWith<IllegalStateException> { Config.fromEnv(mapOf("PRINTDESK_SNAPSHOT_AT" to "late")) }
  }
}
