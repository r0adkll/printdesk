package app.printdesk.server

import app.printdesk.model.JobPrint
import app.printdesk.model.PrintSlice
import app.printdesk.model.PrintStatus
import app.printdesk.model.PrintStatus.ATTENTION
import app.printdesk.model.PrintStatus.CANCELLED
import app.printdesk.model.PrintStatus.DONE
import app.printdesk.model.PrintStatus.FAILED
import app.printdesk.model.PrintStatus.PRINTING
import app.printdesk.model.PrintStatus.READY
import app.printdesk.model.PrintStatus.SENT
import app.printdesk.model.PrintStatus.SLICING
import app.printdesk.model.SliceOn
import app.printdesk.model.StatusSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PrintStepsTest {
  private val slice = PrintSlice(3600, 12.5, listOf(10.0, 2.5), "a".repeat(64), "desk")
  private val other = PrintTarget("p2s", "P2S", "right", "Right")

  /** A print with [status] and everything set that one could have by then, and more. */
  private fun print(status: PrintStatus) = JobPrint(
    id = "1", code = "PD-ABCDEF-1", plateId = "plate", plateName = "Case", copy = 1,
    printerId = "p1s", printerName = "P1S", machineId = "left", machineName = "Left",
    status = status, statusSource = StatusSource.MACHINE, progress = 40, message = "before", slice = slice,
    sentAtEpochMillis = 10, startedAtEpochMillis = 20, finishedAtEpochMillis = 30,
  )

  private fun JobPrint.times() = listOf(sentAtEpochMillis, startedAtEpochMillis, finishedAtEpochMillis)

  /** Checks that [step] is allowed from [allowed] and refused from every other status. */
  private fun allowedOnlyFrom(vararg allowed: PrintStatus, step: (JobPrint) -> JobPrint) {
    for (status in PrintStatus.entries) {
      if (status in allowed) step(print(status)) else assertFailsWith<PrintNotReadyException>("$status") { step(print(status)) }
    }
  }

  @Test
  fun `each step is allowed only from some statuses, and setting one by hand from all`() {
    allowedOnlyFrom(SLICING) { it.sliced("p1s", slice) }
    allowedOnlyFrom(SLICING) { it.sliceFailed("p1s", "no") }
    allowedOnlyFrom(READY, FAILED, DONE, CANCELLED) { it.sliceAgain() }
    allowedOnlyFrom(READY, FAILED, DONE, CANCELLED, SLICING) { it.sliceAgain(SliceOn.SERVER) }
    allowedOnlyFrom(READY, SENT) { it.sent(99) }
    allowedOnlyFrom(SLICING, READY, FAILED) { it.movedTo(other) }
    for (from in PrintStatus.entries) for (to in PrintStatus.entries) {
      val set = print(from).setByHand(to, "after", 99)
      assertEquals(listOf(to, StatusSource.MANUAL, "after", null), listOf(set.status, set.statusSource, set.message, set.progress), "$from to $to")
    }
  }

  @Test
  fun `a refusal names the print and what it is`() {
    assertEquals("print PD-ABCDEF-1 cannot be sent: its status is slicing", assertFailsWith<PrintNotReadyException> { print(SLICING).sent(99) }.message)
  }

  @Test
  fun `a slice makes it ready, and a failure says why`() {
    val waiting = print(SLICING).copy(slice = null)

    val ready = waiting.sliced("p1s", slice)
    assertEquals(listOf(READY, StatusSource.DESKTOP, null, slice), listOf(ready.status, ready.statusSource, ready.message, ready.slice))

    val failed = waiting.sliceFailed("p1s", "too tall")
    assertEquals(listOf(FAILED, StatusSource.DESKTOP, "too tall", null), listOf(failed.status, failed.statusSource, failed.message, failed.slice))
  }

  @Test
  fun `a slice for the printer it was on before it was moved is refused`() {
    val moved = print(SLICING).movedTo(other)

    assertFailsWith<PrintNotReadyException> { moved.sliced("p1s", slice) }
    assertFailsWith<PrintNotReadyException> { moved.sliceFailed("p1s", "no") }
    assertEquals(READY, moved.sliced("p2s", slice).status)
  }

  @Test
  fun `the server's slice counts only while the print is its own to slice, and a desktop's always does`() {
    val waiting = print(SLICING).copy(sliceOn = SliceOn.SERVER)

    assertEquals(listOf(READY, SliceOn.SERVER), waiting.sliced("p1s", slice, SliceOn.SERVER).let { listOf(it.status, it.sliceOn) })
    assertEquals(listOf(READY, SliceOn.DESKTOP), waiting.sliced("p1s", slice).let { listOf(it.status, it.sliceOn) })
    val taken = waiting.sliceAgain(SliceOn.DESKTOP)
    assertFailsWith<PrintNotReadyException> { taken.sliced("p1s", slice, SliceOn.SERVER) }
    assertFailsWith<PrintNotReadyException> { taken.sliceFailed("p1s", "no", SliceOn.SERVER) }
  }

  @Test
  fun `slicing again forgets the slice`() {
    val again = print(FAILED).sliceAgain()

    assertEquals(listOf(SLICING, null, null, null), listOf(again.status, again.slice, again.message, again.progress))
    assertEquals(listOf(null, null, null), again.times())
  }

  @Test
  fun `sending, and sending again, starts its times over`() {
    for (status in listOf(READY, SENT)) {
      val sent = print(status).sent(99)
      assertEquals(listOf(SENT, StatusSource.DESKTOP, slice, null, null), listOf(sent.status, sent.statusSource, sent.slice, sent.progress, sent.message))
      assertEquals(listOf(99L, null, null), sent.times())
    }
  }

  @Test
  fun `moved to another machine of its printer it stays as it is, and to another printer it is sliced again`() {
    val beside = print(READY).movedTo(PrintTarget("p1s", "P1S", "middle", "Middle"))
    // But for why it was not sent to the one before (D116).
    assertEquals(print(READY).copy(machineId = "middle", machineName = "Middle", message = null), beside)
    assertEquals(print(FAILED).message, print(FAILED).movedTo(PrintTarget("p1s", "P1S", "middle", "Middle")).message)

    val elsewhere = print(READY).movedTo(other)
    assertEquals(listOf("p2s", "P2S", "right", "Right"), listOf(elsewhere.printerId, elsewhere.printerName, elsewhere.machineId, elsewhere.machineName))
    assertEquals(listOf(SLICING, StatusSource.DESKTOP, null), listOf(elsewhere.status, elsewhere.statusSource, elsewhere.slice))
  }

  @Test
  fun `set by hand, its times follow`() {
    fun from(status: PrintStatus, to: PrintStatus) = print(status).setByHand(to, null, 99)

    for (to in listOf(SLICING, FAILED, READY)) assertEquals(listOf(null, null, null), from(DONE, to).times(), "$to")
    assertEquals(listOf(null, null, slice), listOf(from(DONE, SLICING).slice, from(DONE, FAILED).slice, from(DONE, READY).slice))
    assertEquals(listOf(99L, null, null), from(ATTENTION, SENT).times())
    assertEquals(listOf(10L, 20L, null), from(ATTENTION, PRINTING).times())
    assertEquals(listOf(10L, 20L, 30L), from(ATTENTION, DONE).times())

    val fresh = print(READY).copy(sentAtEpochMillis = null, startedAtEpochMillis = null, finishedAtEpochMillis = null)
    assertEquals(listOf(null, 99L, null), fresh.setByHand(PRINTING, null, 99).times())
    for (to in listOf(DONE, ATTENTION, CANCELLED)) assertEquals(listOf(null, null, 99L), fresh.setByHand(to, null, 99).times(), "$to")
  }
}
