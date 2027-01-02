package app.printdesk.desktop.app.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.printdesk.model.JobPrint
import app.printdesk.model.PrintJob
import app.printdesk.model.PrintStatus
import app.printdesk.status.MachineStatus
import app.printdesk.status.PrinterActivity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay

// How times are said: what ends, when, and how that is known (D117). `web/src/lib/times.ts` says the same.
//
// A clock time is only ever given for a print that is under way, from what its machine says is left.
// One that has not begun has a length, from its slice.

/** The time, again every 20 seconds: what is left gets less also while nobody says anything. */
@Composable
internal fun ticking(clock: () -> Long): Long {
  var tick by remember { mutableIntStateOf(0) }
  LaunchedEffect(Unit) {
    while (true) {
      delay(20.seconds)
      tick++
    }
  }
  // Asked for anew whenever this is drawn again, so that it is never older than what it is compared with.
  return tick.let { clock() }
}

private fun local(epochMillis: Long) = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault())
private fun day(epochMillis: Long): LocalDate = local(epochMillis).toLocalDate()

/** The locale's time of day. Java puts a narrow space before AM and PM that nobody could type or search for. */
internal fun timeOf(epochMillis: Long): String = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(local(epochMillis)).replace('\u202F', ' ')

private fun dateOf(day: LocalDate, pattern: String) = DateTimeFormatter.ofLocalizedPattern(pattern).withLocale(Locale.getDefault(Locale.Category.FORMAT)).format(day)

/** A time of day, with its day when that is not today. */
internal fun moment(epochMillis: Long, now: Long = System.currentTimeMillis()): String {
  val day = day(epochMillis)
  val today = day(now)
  val named = when {
    day == today -> ""
    day == today.plusDays(1) -> "tomorrow "
    day == today.minusDays(1) -> "yesterday "
    day.year == today.year -> dateOf(day, "MMMEd") + " "
    else -> dateOf(day, "yMMMd") + " "
  }
  return "${named}at ${timeOf(epochMillis)}"
}

/** How long ago something was, as it would be said. */
internal fun ago(then: Long, now: Long): String {
  val minutes = (now - then) / 60_000
  val days = day(then).until(day(now)).days
  return when {
    minutes < 1 -> "just now"
    minutes < 60 -> "$minutes min ago"
    day(then) == day(now) || minutes < 6 * 60 -> "${minutes / 60} h ago"
    day(then).plusDays(1) == day(now) -> "yesterday"
    day(then).plusDays(7) > day(now) -> "$days days ago"
    else -> dateOf(day(then), "MMMd")
  }
}

internal fun duration(seconds: Long): String {
  val minutes = (seconds + 30) / 60
  return if (minutes >= 60) "${minutes / 60}h ${"%02d".format(Locale.ROOT, minutes % 60)}m" else "${minutes}m"
}

/** When what a machine is printing ends, or null when it does not say or is not printing. */
internal fun MachineStatus.endsAt(): Long? {
  val state = state?.takeIf { it.activity == PrinterActivity.PRINTING } ?: return null
  val left = state.remainingMinutes ?: return null
  // None left at the start of a print means that the printer has not worked it out yet.
  if (left == 0 && (state.progressPercent ?: 0) < NEARLY_DONE) return null
  return readAtEpochMillis + left * 60_000L
}

/**
 * When a machine's print ends, in words; null when nothing is known of it. [sliceSeconds] is what the
 * slicer said the print takes. What was heard a while ago, without a [live] connection, can have come true since.
 */
internal fun MachineStatus.endWords(now: Long, live: Boolean, sliceSeconds: Long?): String? {
  val left = state?.remainingMinutes?.takeIf { it > 0 }?.let { it * 60L }
  return when (state?.activity) {
    PrinterActivity.PREPARING -> "Getting ready" + sliceSeconds?.let { " · takes about ${duration(it)} once it starts" }.orEmpty()
    PrinterActivity.PAUSED -> "Paused" + left?.let { " · ${duration(it)} left once it resumes" }.orEmpty()
    PrinterActivity.PRINTING -> endsAt()?.let { ends ->
      when {
        ends - now >= 60_000 -> "Finishes ${moment(ends, now)} · ${duration((ends - now) / 1000)} left"
        live || ends > now -> "Finishes any minute now"
        else -> "Was due to finish ${moment(ends, now)}"
      }
    }
    else -> null
  }
}

/** When a print ends or how long it takes. [machine] is what its machine says, once it is at this print. */
internal fun JobPrint.timing(machine: MachineStatus?, now: Long, live: Boolean): String? {
  val takes = slice?.let { "about ${duration(it.seconds)}" }
  return when (status) {
    PrintStatus.READY -> takes?.let { "Takes $it" }
    // The server only counts it as sent once the machine has begun (D116).
    PrintStatus.SENT -> if (sentOverLan) sentFromServer(now) + takes?.let { " · takes $it" }.orEmpty() else (sentAtEpochMillis?.let { "Sent ${moment(it, now)}, not started" } ?: "Not started") + takes?.let { " · takes $it" }.orEmpty()
    PrintStatus.PRINTING -> machine?.endWords(now, live, slice?.seconds)
      ?: startedAtEpochMillis?.let { started -> "Started ${moment(started, now)}" + takes?.let { " · takes $it" }.orEmpty() }
    PrintStatus.DONE -> finishedAtEpochMillis?.let { "Finished ${moment(it, now)}" }
    PrintStatus.SLICING, PrintStatus.FAILED, PrintStatus.ATTENTION, PrintStatus.CANCELLED -> null
  }
}

/** Who sent it and when, for a print the server sent; null for any other. */
internal fun JobPrint.sentFromServer(now: Long): String? = if (sentOverLan) "Sent from the server" + sentAtEpochMillis?.let { " ${moment(it, now)}" }.orEmpty() else null

/** What is left of a job: when what is printing ends, and how much has not begun. Null when there is nothing left, or nothing known. */
internal fun PrintJob.timing(now: Long, machineOf: (JobPrint) -> MachineStatus?): String? {
  val printing = prints.filter { it.status == PrintStatus.PRINTING }
  val ends = printing.mapNotNull { machineOf(it)?.endsAt() }.filter { it > now }
  // With one of them unknown, the last of the others is not when they are all done.
  val first = if (ends.isEmpty() || ends.size < printing.size) null else if (ends.size == 1) "Printing now finishes ${moment(ends.single(), now)}" else "The ${ends.size} printing now finish by ${moment(ends.max(), now).removePrefix("at ")}"
  val waiting = prints.filter { it.status == PrintStatus.READY || it.status == PrintStatus.SENT }.mapNotNull { it.slice?.seconds }
  val unsliced = count(PrintStatus.SLICING)
  return listOfNotNull(
    first,
    "${duration(waiting.sum())} of printing still to start".takeIf { waiting.isNotEmpty() },
    "${count(unsliced, "print")} not sliced yet".takeIf { unsliced > 0 },
  ).joinToString(" · ").ifEmpty { null }
}

private const val NEARLY_DONE = 95
