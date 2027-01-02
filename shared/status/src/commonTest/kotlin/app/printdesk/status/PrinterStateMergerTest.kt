package app.printdesk.status

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrinterStateMergerTest {

  private val merger = PrinterStateMerger()

  private fun read(message: String, at: Long = 1): PrinterState {
    merger.accept(message, at)
    return assertNotNull(merger.state)
  }

  private fun PrinterState.tray(unit: Int, position: Int) =
    amsUnits.single { it.id == unit }.trays.single { it.position == position }

  @Test
  fun aFullMessageIsRead() {
    assertEquals(ReportKind.FULL, merger.accept(P1_FULL, 1000))

    val expected = PrinterState(
      activity = PrinterActivity.PRINTING,
      activityName = "RUNNING",
      progressPercent = 42,
      remainingMinutes = 75,
      layer = 100,
      totalLayers = 240,
      jobName = "Pocket Case",
      nozzles = listOf(Nozzle(0, 0.4, "stainless_steel")),
      amsUnits = listOf(
        AmsUnit(
          id = 0,
          humidity = 4,
          temperatureCelsius = 25.5,
          trays = listOf(
            Tray(0, 0, false, "PLA", "#1A2B3C", "GFA00", "PLA Basic", 80),
            Tray(0, 1, false, "TPU", "#FFFFFF", "GFU01", null, null),
            Tray(0, 2, isEmpty = true),
            Tray(0, 3, isEmpty = true),
          ),
        ),
      ),
      externalSpools = listOf(Tray(null, 254, false, "PETG", "#00FF00", "GFG99", null, 0)),
      updatedAtEpochMillis = 1000,
    )
    assertEquals(expected, merger.state)
  }

  @Test
  fun theFileIsKeptBesideTheNameOfThePrint() {
    read(P1_FULL)
    assertNull(merger.state?.fileName)

    val state = read("""{"print":{"gcode_file":"/data/Metadata/plate_1.gcode","subtask_name":"Case PD-7K3F2A-3"}}""")

    assertEquals("Case PD-7K3F2A-3" to "/data/Metadata/plate_1.gcode", state.jobName to state.fileName)
  }

  @Test
  fun anEndingThatIsThereTwiceIsReadOnce() {
    // A P1S given a file by an app that added the ending to a name which had it, and the same from a P2S.
    val p1s = merger.apply {
      accept(P1_FULL, 1)
      accept("""{"print":{"gcode_file":"Some_Part_1h.gcode.3mf.3mf","subtask_name":"Some_Part_1h.gcode.3mf","msg":1}}""", 2)
    }.state
    assertEquals("Some_Part_1h.gcode.3mf" to "Some_Part_1h.gcode.3mf", p1s?.jobName to p1s?.fileName)
    val p2s = PrinterStateMerger().apply {
      accept(P2S_FULL, 1)
      accept("""{"print":{"gcode_file":"/data/Some_Part_1h_PD-7K3F2A-3.gcode.3mf.gcode.3mf","subtask_name":"Some_Part_1h_PD-7K3F2A-3.3mf.3MF"}}""", 2)
    }.state
    assertEquals("Some_Part_1h_PD-7K3F2A-3.3mf" to "/data/Some_Part_1h_PD-7K3F2A-3.gcode.3mf", p2s?.jobName to p2s?.fileName)

    // Anything else is left as it is said, also a project's own file that was sliced.
    for (name in listOf("Some_Part_1h", "Some_Part_1h.3mf.gcode.3mf", "Some.3mf.3mf part", "/data/Metadata/plate_1.gcode", ".3mf")) {
      assertEquals(name, read("""{"print":{"subtask_name":"$name"}}""").jobName)
    }
  }

  @Test
  fun temperaturesAreReadInWholeDegrees() {
    val heating = read("""{"print":{"nozzle_temper":183.6,"nozzle_target_temper":"220","bed_temper":"59.9"}}""")
    assertEquals(Temperature(184, 220) to Temperature(60, null), heating.nozzleTemperature to heating.bedTemperature)

    assertNull(read("""{"print":{"nozzle_temper":"nan"}}""").nozzleTemperature)

    val later = read("""{"print":{"nozzle_temper":220.2}}""")
    assertEquals(Temperature(220, 220), later.nozzleTemperature)
  }

  @Test
  fun anErrorIsReadAsThePrinterShowsItAndInWordsWhenKnown() {
    assertNull(read(P1_FULL).error)
    // 0x03008004, 0x07018011 and a code nobody knows.
    assertEquals(PrinterError("0300-8004", "The filament ran out."), read("""{"print":{"print_error":50364420}}""").error)
    assertEquals(PrinterError("0701-8011", "The filament in AMS 2 ran out."), read("""{"print":{"print_error":"117538833"}}""").error)
    assertEquals(PrinterError("0300-FFFF", null), read("""{"print":{"print_error":50397183}}""").error)
    assertNull(read("""{"print":{"print_error":0}}""").error)
    // 0x0500400E is the printer's word for a print that was cancelled.
    assertEquals("The print was cancelled.", read("""{"print":{"gcode_state":"FAILED","print_error":83902478}}""").error?.message)
    assertNull(read("""{"print":{"gcode_state":"IDLE"}}""").error)
  }

  @Test
  fun laterMessagesChangeOnlyWhatTheyMention() {
    val before = read(P1_FULL, 1000)

    val kind = merger.accept("""{"print":{"command":"push_status","mc_percent":43,"layer_num":101}}""", 2000)

    assertEquals(ReportKind.PARTIAL, kind)
    assertEquals(before.copy(progressPercent = 43, layer = 101, updatedAtEpochMillis = 2000), merger.state)
  }

  @Test
  fun aChangeToOneTrayLeavesTheOthersAndItsOwnOtherValues() {
    val before = read(P1_FULL)

    val after = read("""{"print":{"ams":{"ams":[{"id":"0","tray":[{"id":"0","remain":79}]}]}}}""")

    assertEquals(before.tray(0, 0).copy(remainingPercent = 79), after.tray(0, 0))
    assertEquals(before.tray(0, 1), after.tray(0, 1))
    assertEquals(before.amsUnits.single().humidity, after.amsUnits.single().humidity)
  }

  @Test
  fun aSecondUnitIsAddedBesideTheFirst() {
    read(P1_FULL)
    val after = read(
      """{"print":{"ams":{"tray_exist_bits":"13","ams":[{"id":"1","tray":[{"id":"0","tray_type":"ABS"}]}]}}}""",
    )

    assertEquals(listOf(0, 1), after.amsUnits.map { it.id })
    assertEquals("ABS", after.tray(1, 0).materialType)
    assertEquals("PLA", after.tray(0, 0).materialType)
  }

  @Test
  fun aTrayWithOnlyItsIdIsEmptiedAndForgotten() {
    read(P1_FULL)

    // The bits from the full message still say the tray is filled; the bare tray is the newer word.
    assertEquals(Tray(0, 0, isEmpty = true), read("""{"print":{"ams":{"ams":[{"id":"0","tray":[{"id":"0"}]}]}}}""").tray(0, 0))

    val refilled = read("""{"print":{"ams":{"ams":[{"id":"0","tray":[{"id":"0","tray_type":"ABS"}]}]}}}""").tray(0, 0)
    assertEquals(Tray(0, 0, isEmpty = false, materialType = "ABS"), refilled)
  }

  @Test
  fun aTrayWithoutItsBitIsEmptyEvenIfOldValuesRemain() {
    read(P1_FULL)
    assertEquals(Tray(0, 1, isEmpty = true), read("""{"print":{"ams":{"tray_exist_bits":"1"}}}""").tray(0, 1))
  }

  @Test
  fun aSpoolThePrinterCannotIdentifyIsLoadedButUnknown() {
    val state = read(
      """{"print":{"ams":{"tray_exist_bits":"1","ams":[{"id":"0","tray":[
        {"id":"0","tray_type":"","tray_color":"","tray_info_idx":""}]}]}}}""",
    )
    assertEquals(Tray(0, 0, isEmpty = false), state.tray(0, 0))
  }

  @Test
  fun aBareExternalSpoolIsEmptied() {
    read(P1_FULL)
    assertEquals(listOf(Tray(null, 254, isEmpty = true)), read("""{"print":{"vt_tray":{"id":"254"}}}""").externalSpools)
  }

  @Test
  fun newerFirmwareListsNozzlesAndExternalSpools() {
    assertEquals(ReportKind.FULL, merger.accept(P2S_FULL, 5))
    val state = assertNotNull(merger.state)

    assertEquals(PrinterActivity.IDLE, state.activity)
    assertEquals(listOf(Nozzle(0, 0.4, "HS01")), state.nozzles)
    assertEquals(listOf(Tray(null, 255, false, "PLA", "#ABCDEF", "GFL99", null, null)), state.externalSpools)
    assertEquals(Tray(0, 0, false, "PETG", "#112233", "GFG00", null, null), state.tray(0, 0))
    assertEquals(Tray(0, 1, isEmpty = true), state.tray(0, 1))
    assertNull(state.amsUnits.single().humidity)
    assertNull(state.remainingMinutes)
    assertNull(state.jobName)

    val emptied = read("""{"print":{"vir_slot":[{"id":"255"}]}}""")
    assertEquals(listOf(Tray(null, 255, isEmpty = true)), emptied.externalSpools)
  }

  @Test
  fun numbersMayBeStringsAndIdsMayBeNumbers() {
    val state = read(
      """{"print":{"mc_percent":"7","mc_remaining_time":"12","layer_num":"3","total_layer_num":"9","nozzle_diameter":0.6,
        "ams":{"ams":[{"id":0,"humidity":"2","temp":"30.1","tray":[{"id":1,"tray_type":"PLA","remain":"55"}]}]}}}""",
    )
    assertEquals(listOf<Any?>(7, 12, 3, 9), listOf(state.progressPercent, state.remainingMinutes, state.layer, state.totalLayers))
    assertEquals(listOf(Nozzle(0, 0.6, null)), state.nozzles)
    assertEquals(55, state.tray(0, 1).remainingPercent)

    // The same tray, now with a string id.
    val later = read("""{"print":{"ams":{"ams":[{"id":"0","tray":[{"id":"1","remain":54}]}]}}}""")
    assertEquals(54, later.amsUnits.single().trays.single().remainingPercent)
  }

  @Test
  fun valuesThatMakeNoSenseAreAbsent() {
    val state = read(
      """{"print":{"mc_percent":"soon","mc_remaining_time":-1,"nozzle_diameter":"","gcode_state":"DANCING",
        "ams":{"ams":[{"id":"0","tray":[{"id":"0","tray_type":"PLA","tray_color":"blue","remain":-1},"junk",{"no":"id"}]}]}}}""",
    )
    assertNull(state.progressPercent)
    assertNull(state.remainingMinutes)
    assertEquals(emptyList(), state.nozzles)
    assertEquals(PrinterActivity.OTHER, state.activity)
    assertEquals("DANCING", state.activityName)
    assertEquals(listOf(Tray(0, 0, isEmpty = false, materialType = "PLA")), state.amsUnits.single().trays)
  }

  @Test
  fun theFirstOfSeveralColorsIsUsedWhenThereIsNoSingleOne() {
    val state = read("""{"print":{"vt_tray":{"id":"254","tray_type":"PLA","cols":["aabbccff","00000000"]}}}""")
    assertEquals("#AABBCC", state.externalSpools.single().colorHex)
  }

  @Test
  fun unknownFieldsAreIgnored() {
    val before = read(P1_FULL)
    assertEquals(before, read("""{"extra":1,"print":{"new_thing":{"deep":[1,{"id":2}]},"ams":{"other":[[]]}}}"""))
  }

  @Test
  fun aMessageThatCannotBeReadLeavesTheStateAlone() {
    val before = read(P1_FULL, 1000)

    for (bad in listOf("", "not json", """{"print":{"mc_percent":99""", "[1]", "7", "null")) {
      assertEquals(ReportKind.UNREADABLE, merger.accept(bad, 2000), bad)
    }
    assertEquals(before, merger.state)
    assertEquals(43, read("""{"print":{"mc_percent":43}}""").progressPercent)
  }

  @Test
  fun aFieldOfTheWrongShapeDoesNotWipeWhatWasKnown() {
    val before = read(P1_FULL)
    assertEquals(before, read("""{"print":{"ams":"none","vt_tray":[]}}"""))
    assertEquals(before, read("""{"print":{"ams":{"ams":"none"}}}"""))
  }

  @Test
  fun messagesAboutOtherThingsAreNotStatus() {
    assertEquals(ReportKind.NOT_STATUS, merger.accept("""{"info":{"command":"get_version"}}""", 1))
    assertEquals(ReportKind.NOT_STATUS, merger.accept("""{"print":"hello"}""", 1))
    assertNull(merger.state)

    val before = read(P1_FULL)
    val answer = """{"print":{"command":"project_file","result":"success","subtask_name":"Something else"}}"""
    assertEquals(ReportKind.NOT_STATUS, merger.accept(answer, 9))
    assertEquals(before, merger.state)
  }

  @Test
  fun anEmptyListOfUnitsMeansNone() {
    assertTrue(read(P1_FULL).amsUnits.isNotEmpty())
    assertFalse(read("""{"print":{"ams":{"ams":[]}}}""").amsUnits.isNotEmpty())
  }
}

/** Made up in the shape a P1-series printer sends first. */
private const val P1_FULL = """
{"print":{"command":"push_status","msg":0,"sequence_id":"1","gcode_state":"RUNNING","mc_percent":42,
"mc_remaining_time":75,"layer_num":100,"total_layer_num":240,"subtask_name":"Pocket Case",
"nozzle_diameter":"0.4","nozzle_type":"stainless_steel","wifi_signal":"-50dBm",
"ams":{"ams_exist_bits":"1","tray_exist_bits":"3","tray_now":"0","ams":[{"id":"0","humidity":"4","temp":"25.5","tray":[
{"id":"0","tray_type":"PLA","tray_color":"1a2b3cFF","cols":["1A2B3CFF"],"tray_info_idx":"GFA00","tray_sub_brands":"PLA Basic",
"remain":80,"tag_uid":"0000000000000000","tray_uuid":"00000000000000000000000000000000"},
{"id":"1","tray_type":"TPU","tray_color":"FFFFFFFF","tray_info_idx":"GFU01","tray_sub_brands":"","remain":-1},
{"id":"2"},{"id":"3"}]}]},
"vt_tray":{"id":"254","tray_type":"PETG","tray_color":"00FF00FF","tray_info_idx":"GFG99","tray_sub_brands":"","remain":0}}}
"""

/** Made up in the shape newer firmware sends, with several usual fields left out. */
private const val P2S_FULL = """
{"print":{"command":"push_status","gcode_state":"IDLE","mc_percent":0,"subtask_name":"",
"device":{"nozzle":{"exist":1,"info":[{"id":0,"diameter":0.4,"type":"HS01","wear":0}]}},
"ams":{"ams":[{"id":"0","tray":[{"id":"0","tray_type":"PETG","tray_color":"112233FF","tray_info_idx":"GFG00"},{"id":"1"}]}]},
"vir_slot":[{"id":"255","tray_type":"PLA","tray_color":"ABCDEFFF","tray_info_idx":"GFL99","remain":-1}]}}
"""
