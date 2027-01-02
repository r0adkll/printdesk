package app.printdesk.desktop.app.screens

import app.printdesk.model.JobPrint
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintSlice
import app.printdesk.model.PrintStatus
import app.printdesk.model.StatusSource
import app.printdesk.status.MachineStatus
import app.printdesk.status.PrinterActivity
import app.printdesk.status.PrinterState
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TimesTest {
  private val locale = Locale.getDefault()
  private val zone = TimeZone.getDefault()

  @BeforeTest
  fun somewhere() {
    Locale.setDefault(Locale.US)
    TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
  }

  @AfterTest
  fun back() {
    Locale.setDefault(locale)
    TimeZone.setDefault(zone)
  }

  private fun at(day: Int, hour: Int, minute: Int, month: Int = 6, year: Int = 2026) = LocalDateTime.of(year, month, day, hour, minute).atZone(ZoneId.of("America/New_York")).toInstant().toEpochMilli()
  private val now = at(10, 14, 28)

  private fun machine(activity: PrinterActivity, left: Int?, percent: Int = 42, readAt: Long = now) =
    MachineStatus("m", "Heron", readAt, PrinterState(activity, activity.name, percent, left, null, null, null, emptyList(), emptyList(), emptyList(), readAt), null)

  private fun says(activity: PrinterActivity, left: Int?, percent: Int = 42, readAt: Long = now, live: Boolean = true, slice: Long? = null) = machine(activity, left, percent, readAt).endWords(now, live, slice)

  @Test
  fun `a clock time has its day unless that is today`() {
    assertEquals("at 3:40 PM", moment(at(10, 15, 40), now))
    assertEquals("tomorrow at 9:15 AM", moment(at(11, 9, 15), now))
    assertEquals("yesterday at 9:15 AM", moment(at(9, 9, 15), now))
    assertEquals("Fri, Jun 12 at 9:15 AM", moment(at(12, 9, 15), now))
    assertEquals("Dec 30, 2025 at 9:15 AM", moment(at(30, 9, 15, 12, 2025), now))
  }

  @Test
  fun `a clock time is as the reader's own country writes it`() {
    Locale.setDefault(Locale.GERMANY)
    assertEquals("at 15:40", moment(at(10, 15, 40), now))
  }

  @Test
  fun `a print under way ends when its machine says`() {
    assertEquals("Finishes at 3:40 PM · 1h 12m left", says(PrinterActivity.PRINTING, 72))
    assertEquals("Finishes tomorrow at 9:15 AM · 18h 47m left", says(PrinterActivity.PRINTING, 18 * 60 + 47))
    // What was said a while ago counts from then.
    assertEquals("Finishes at 3:40 PM · 1h 12m left", says(PrinterActivity.PRINTING, 82, readAt = now - 10 * 60_000, live = false))
    assertEquals("Finishes any minute now", says(PrinterActivity.PRINTING, 0, percent = 99))
    assertEquals("Was due to finish at 2:18 PM", says(PrinterActivity.PRINTING, 10, readAt = now - 20 * 60_000, live = false))
  }

  @Test
  fun `no time is made up when the machine gives none`() {
    assertNull(says(PrinterActivity.PRINTING, null))
    assertNull(says(PrinterActivity.PRINTING, 0, percent = 1), "it has not worked it out yet")
    assertEquals("Paused · 1h 12m left once it resumes", says(PrinterActivity.PAUSED, 72))
    assertEquals("Getting ready · takes about 2h 05m once it starts", says(PrinterActivity.PREPARING, null, slice = 7500))
    assertEquals("Getting ready", says(PrinterActivity.PREPARING, null))
    assertNull(says(PrinterActivity.IDLE, null))
  }

  private fun print(n: Int, status: PrintStatus, slice: Long? = 7500, sent: Long? = null, started: Long? = null, finished: Long? = null) = JobPrint(
    "p$n", "PD-7KX2MQ-$n", "j", "Case", n, "p1s", "P1S", "m$n", "Heron", status, StatusSource.MACHINE, null, null,
    slice?.let { PrintSlice(it, 10.0, listOf(10.0), "a".repeat(64), "the server", null) }, sent, started, finished,
  )

  @Test
  fun `a print that has not begun has a length and no end`() {
    assertEquals("Takes about 2h 05m", print(1, PrintStatus.READY).timing(null, now, live = true))
    assertEquals("Sent at 1:00 PM, not started · takes about 2h 05m", print(1, PrintStatus.SENT, sent = at(10, 13, 0)).timing(null, now, live = true))
    assertEquals("Started at 1:05 PM · takes about 2h 05m", print(1, PrintStatus.PRINTING, started = at(10, 13, 5)).timing(null, now, live = true))
    assertEquals("Finished yesterday at 9:15 AM", print(1, PrintStatus.DONE, finished = at(9, 9, 15)).timing(null, now, live = true))
    assertNull(print(1, PrintStatus.SLICING, slice = null).timing(null, now, live = true))
  }

  @Test
  fun `a job says when what is printing ends apart from what has not begun`() {
    fun job(vararg prints: JobPrint) = PrintJob("j", "7KX2MQ", "p", "Pocket Case", "v", 1, "Shop", null, null, 4, null, null, emptyMap(), emptyList(), prints.toList(), now, now)
    val left = mapOf("p1" to machine(PrinterActivity.PRINTING, 72), "p2" to machine(PrinterActivity.PRINTING, 162))
    fun PrintJob.says() = timing(now) { left[it.id] }
    val first = print(1, PrintStatus.PRINTING)
    val second = print(2, PrintStatus.PRINTING)
    assertEquals("Printing now finishes at 3:40 PM", job(first).says())
    assertEquals("The 2 printing now finish by 5:10 PM · 2h 05m of printing still to start · 1 print not sliced yet", job(first, second, print(3, PrintStatus.READY), print(4, PrintStatus.SLICING, slice = null)).says())
    assertEquals("2h 05m of printing still to start", job(first, print(3, PrintStatus.PRINTING), print(4, PrintStatus.SENT)).says(), "with one of them unknown there is no last")
    assertNull(job(print(1, PrintStatus.DONE)).says())
  }
}
