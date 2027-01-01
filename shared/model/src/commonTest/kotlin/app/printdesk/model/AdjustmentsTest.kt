package app.printdesk.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class AdjustmentsTest {
  private val id = "route-layer-starts"
  private val avoids = JsonObject(mapOf("reduce_crossing_wall" to JsonPrimitive("1")))
  private val crosses = JsonObject(mapOf("reduce_crossing_wall" to JsonPrimitive("0")))
  private val set = JsonObject(mapOf("farthest_point_timelapse" to JsonPrimitive("1")))

  @Test
  fun itIsOnlyForProcessesThatAvoidCrossingWalls() {
    val each = Adjustments.all.single { it.id == id }
    assertTrue(each.isFor(avoids))
    assertTrue(each.isFor(JsonObject(mapOf("reduce_crossing_wall" to JsonArray(listOf(JsonPrimitive("1")))))))
    assertFalse(each.isFor(crosses))
    assertFalse(each.isFor(JsonObject(emptyMap())))
  }

  @Test
  fun itIsAppliedByDefaultAndLeftAloneWhenOffOrNotApplicable() {
    val off = mapOf(id to AdjustmentValue.OFF)
    assertEquals(listOf(PackageAdjustment(id, AdjustmentOutcome.APPLIED, set)), Adjustments.settle(avoids))
    assertEquals(listOf(PackageAdjustment(id, AdjustmentOutcome.APPLIED, set)), Adjustments.settle(avoids, mapOf(id to AdjustmentValue.ON)))
    assertEquals(listOf(PackageAdjustment(id, AdjustmentOutcome.OFF)), Adjustments.settle(avoids, off))
    assertEquals(listOf(PackageAdjustment(id, AdjustmentOutcome.NOT_APPLICABLE)), Adjustments.settle(crosses, mapOf(id to AdjustmentValue.ON)))
    assertEquals(set, Adjustments.settle(avoids).machineSettings)
    assertEquals(JsonObject(emptyMap()), Adjustments.settle(avoids, off).machineSettings)
  }

  @Test
  fun aJobCanOnlyKeepWhatThereIs() {
    assertNull(Adjustments.problem(mapOf(id to AdjustmentValue.OFF)))
    assertEquals("there is no adjustment 'nope'", Adjustments.problem(mapOf("nope" to AdjustmentValue.ON)))
    assertEquals("adjustment '$id' can be ON or OFF, not '12'", Adjustments.problem(mapOf(id to AdjustmentValue("12"))))
  }

  @Test
  fun aValueIsSentAsPlainText() = assertEquals("\"ON\"", Json.encodeToString(AdjustmentValue.serializer(), AdjustmentValue.ON))
}
