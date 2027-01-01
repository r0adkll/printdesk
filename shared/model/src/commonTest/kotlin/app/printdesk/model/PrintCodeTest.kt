package app.printdesk.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PrintCodeTest {

  @Test
  fun aCodeIsFoundWhateverIsAroundIt() {
    for (name in listOf(
      "PD-7K3F2A-3",
      "Pocket Case PD-7K3F2A-3",
      "Pocket Case - PD-7K3F2A-3.gcode.3mf",
      "pocket case pd-7k3f2a-3.3MF",
      "/data/Metadata/Case_PD-7K3F2A-3.gcode",
      "C:\\prints\\Case (PD-7K3F2A-3).gcode.3mf",
      "Case_PD-7K3F2A-3_plate_1",
      "Case PD-7K3F2A-3 (1)",
      "Hülle–PD-7K3F2A-3",
    )) {
      assertEquals("PD-7K3F2A-3", printCodeIn(name), name)
    }
  }

  @Test
  fun aNumberIsReadToItsEnd() {
    assertEquals("PD-7K3F2A-12", printCodeIn("Case PD-7K3F2A-12.gcode.3mf"))
    assertEquals("PD-7K3F2A-1", printCodeIn("Case PD-7K3F2A-1.gcode.3mf"))
    assertEquals("PD-7K3F2A-150", printCodeIn("PD-7K3F2A-150"))
  }

  @Test
  fun theLastOfSeveralCounts() {
    assertEquals("PD-9XY8ZW-2", printCodeIn("Again PD-7K3F2A-3 PD-9XY8ZW-2.3mf"))
    assertEquals("PD-7K3F2A-3", printCodeIn("PD-7K3F2A-3 xPD-9XY8ZW-2"))
  }

  @Test
  fun whatOnlyLooksLikeACodeIsNone() {
    for (name in listOf(
      "", "Pocket Case", "plate_1.gcode",
      "PD-7K3F2A", // a job's, not a print's
      "PD-7K3F2A-", "PD-7K3F2A-0", "PD-7K3F2A-03", "PD-7K3F2A-3a", "PD-7K3F2A-3é", "PD-7K3F2A-1234567",
      "XPD-7K3F2A-3", "1PD-7K3F2A-3",
      "PD-7K3F2-3", "PD-7K3F2AB-3",
      "PD-7K3F2O-3", "PD-7K3F21-3", // letters and digits that codes leave out
      "PD 7K3F2A 3",
    )) {
      assertNull(printCodeIn(name), name)
    }
  }
}
