package app.printdesk.status

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PrinterControlTest {
  private val merger = PrinterStateMerger()

  private fun control(fields: String): PrinterControl {
    val fresh = PrinterStateMerger()
    fresh.accept("""{"print":{"command":"push_status","gcode_state":"IDLE",$fields}}""", 0)
    return fresh.control
  }

  @Test
  fun developerModeIsReadFromWhicheverSignThereIs() {
    assertEquals(false, control(""""fun":"20004183"""").acceptsCommands)
    assertEquals(true, control(""""fun":"4183"""").acceptsCommands)
    assertEquals(true, control(""""fun":"3EC18FFF9CFF"""").acceptsCommands)
    assertEquals(false, control(""""fun":"","flag3":65552""").acceptsCommands)
    assertEquals(true, control(""""flag3":"65536"""").acceptsCommands)
    assertNull(control(""""flag3":0""").acceptsCommands)
    assertNull(control(""""mc_percent":0""").acceptsCommands)
  }

  @Test
  fun aPrinterThatHasJustRefusedACommandIsNotTakingAny() {
    assertEquals(false, control(""""fun":"4183","hms":[{"attr":83887360,"code":65543}]""").acceptsCommands)
    assertEquals(false, control(""""hms":[{"attr":"05000500","code":"00010007"}]""").acceptsCommands)
    assertEquals(true, control(""""fun":"4183","hms":[{"attr":83887360,"code":65536}]""").acceptsCommands)
  }

  @Test
  fun storageTaskAndFaultAreRead() {
    assertEquals(PrinterControl(null, true, "77", "0500-4004"), control(""""sdcard":true,"subtask_id":"77","print_error":83902468"""))
    assertEquals(PrinterControl(null, false, null, null), control(""""sdcard":"NO_SDCARD","subtask_id":"0","print_error":0"""))
    assertEquals(true, control(""""sdcard":"HAS_SDCARD_NORMAL"""").hasStorage)
  }

  @Test
  fun anAnswerToACommandIsKeptApartFromTheState() {
    merger.accept("""{"print":{"command":"project_file","sequence_id":"5","result":"FAIL","reason":"mqtt message verify failed"}}""", 0)
    assertEquals(CommandAnswer("project_file", "5", false, "mqtt message verify failed"), merger.answer)
    assertNull(merger.state)
    merger.accept("""{"print":{"command":"push_status","gcode_state":"IDLE"}}""", 0)
    assertNull(merger.answer)
  }
}
