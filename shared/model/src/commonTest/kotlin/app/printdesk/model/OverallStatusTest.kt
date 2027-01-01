package app.printdesk.model

import app.printdesk.model.PrintStatus.ATTENTION
import app.printdesk.model.PrintStatus.CANCELLED
import app.printdesk.model.PrintStatus.DONE
import app.printdesk.model.PrintStatus.FAILED
import app.printdesk.model.PrintStatus.PRINTING
import app.printdesk.model.PrintStatus.READY
import app.printdesk.model.PrintStatus.SENT
import app.printdesk.model.PrintStatus.SLICING
import kotlin.test.Test
import kotlin.test.assertEquals

class OverallStatusTest {
  private val order = listOf(ATTENTION, FAILED, READY, SLICING, PRINTING, SENT, DONE, CANCELLED)

  @Test
  fun everyStatusHasAPlace() = assertEquals(PrintStatus.entries.toSet(), order.toSet())

  @Test
  fun eachStatusSpeaksForThoseAfterIt() {
    for ((at, status) in order.withIndex()) {
      assertEquals(status, overallStatus(listOf(status)))
      assertEquals(status, overallStatus(order.drop(at).reversed()), "$status should come before ${order.drop(at + 1)}")
    }
  }

  @Test
  fun doneNeedsOnlyOneDoneAmongCancelled() {
    assertEquals(DONE, overallStatus(listOf(CANCELLED, DONE, CANCELLED)))
    assertEquals(CANCELLED, overallStatus(listOf(CANCELLED, CANCELLED)))
  }

  @Test
  fun onlyDoneAndCancelledAreNotActive() =
    assertEquals(setOf(DONE, CANCELLED), PrintStatus.entries.filterNot { it.isActive }.toSet())
}
