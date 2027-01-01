package app.printdesk.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class AdjustmentsTest {
  private val id = "route-layer-starts"
  private val avoids = JsonObject(mapOf("reduce_crossing_wall" to JsonPrimitive("1")))
  private val crosses = JsonObject(mapOf("reduce_crossing_wall" to JsonPrimitive("0")))
  private val set = JsonObject(mapOf("farthest_point_timelapse" to JsonPrimitive("1")))

  private val bare = JsonObject(emptyMap())
  private val crossing = "Avoid crossing walls is off in this recipe"

  private fun settle(process: JsonObject, chosen: Map<String, AdjustmentValue> = emptyMap(), machine: JsonObject = bare, engine: SlicerId = SlicerId.BAMBU) =
    Adjustments.settle(process, machine, engine, chosen)

  @Test
  fun itIsOnlyForProcessesThatAvoidCrossingWalls() {
    val each = Adjustments.all.single { it.id == id }
    assertNull(each.idle(SlicerId.BAMBU, avoids, bare))
    assertNull(each.idle(SlicerId.BAMBU, JsonObject(mapOf("reduce_crossing_wall" to JsonArray(listOf(JsonPrimitive("1"))))), bare))
    assertEquals(crossing, each.idle(SlicerId.BAMBU, crosses, bare))
    assertEquals(crossing, each.idle(SlicerId.ORCA, bare, bare))
  }

  @Test
  fun withOrcaItIsNotNeededUnlessThePrinterPresetHasItOff() {
    assertEquals(listOf(PackageAdjustment(id, AdjustmentOutcome.NOT_APPLICABLE, reason = "Not needed: Orca's printer presets already do this")), settle(avoids, machine = set, engine = SlicerId.ORCA))
    val off = JsonObject(mapOf("farthest_point_timelapse" to JsonPrimitive("0")))
    assertEquals(listOf(PackageAdjustment(id, AdjustmentOutcome.APPLIED, set)), settle(avoids, machine = off, engine = SlicerId.ORCA))
  }

  @Test
  fun itIsAppliedByDefaultAndLeftAloneWhenOffOrNotApplicable() {
    val off = mapOf(id to AdjustmentValue.OFF)
    val on = mapOf(id to AdjustmentValue.ON)
    assertEquals(listOf(PackageAdjustment(id, AdjustmentOutcome.APPLIED, set)), settle(avoids))
    assertEquals(listOf(PackageAdjustment(id, AdjustmentOutcome.APPLIED, set)), settle(avoids, on))
    assertEquals(listOf(PackageAdjustment(id, AdjustmentOutcome.OFF)), settle(avoids, off))
    assertEquals(listOf(PackageAdjustment(id, AdjustmentOutcome.NOT_APPLICABLE, reason = crossing)), settle(crosses, on))
    assertEquals(set, settle(avoids).machineSettings)
    assertEquals(JsonObject(emptyMap()), settle(avoids, off).machineSettings)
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
