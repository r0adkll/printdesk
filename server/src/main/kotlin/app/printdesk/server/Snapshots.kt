package app.printdesk.server

import app.cash.sqldelight.db.SqlDriver
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

/**
 * Writes a consistent copy of the database to `backup/printdesk.db` in the data folder (D17). A
 * file-level backup of the live database can catch it mid-write; the copy is always whole, so it
 * is the file to restore from. One copy is kept: the backup tool keeps the history.
 */
class Snapshots(private val driver: SqlDriver, dataDir: File, private val clock: () -> Long) {
  private val log = LoggerFactory.getLogger(Snapshots::class.java)
  private val folder = File(dataDir, "backup")

  val file = File(folder, "printdesk.db")

  /** Replaces the snapshot. The old one stays in place until the new one is complete. */
  @Synchronized
  fun take(): File {
    folder.mkdirs()
    val partial = File(folder, "printdesk.db.partial")
    partial.delete()
    driver.execute(null, "VACUUM INTO ?", 1) { bindString(0, partial.path) }
    Files.move(partial.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    file.setLastModified(clock())
    return file
  }

  /** Takes a snapshot every day at [at], in the server's time zone, until the scope is cancelled. */
  fun schedule(scope: CoroutineScope, at: LocalTime, now: () -> LocalDateTime = LocalDateTime::now): Job = scope.launch {
    while (isActive) {
      delay(untilNext(now(), at).toMillis())
      try {
        val taken = take()
        log.info("database snapshot written: {} ({} bytes)", taken, taken.length())
      } catch (e: Exception) {
        // Keep the schedule alive: a failed night should not stop every night after it.
        log.error("database snapshot failed", e)
      }
    }
  }

  companion object {
    /** How long from [now] until the clock next reads [at]. Never zero: at [at] exactly, it is a day away. */
    fun untilNext(now: LocalDateTime, at: LocalTime): Duration {
      val today = now.toLocalDate().atTime(at)
      return Duration.between(now, if (today.isAfter(now)) today else today.plusDays(1))
    }

    /** Reads `PRINTDESK_SNAPSHOT_AT`: a time such as `02:30`, or `off`. Null means no schedule. */
    fun parseTime(value: String?): LocalTime? = when {
      value.isNullOrBlank() -> LocalTime.of(2, 30)
      value.trim().equals("off", ignoreCase = true) -> null
      else -> try {
        LocalTime.parse(value.trim())
      } catch (e: Exception) {
        throw IllegalStateException("PRINTDESK_SNAPSHOT_AT must be a time like 02:30, or 'off'; got '$value'")
      }
    }
  }
}
