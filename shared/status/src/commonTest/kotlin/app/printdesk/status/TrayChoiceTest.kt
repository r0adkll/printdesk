package app.printdesk.status

import kotlin.test.Test
import kotlin.test.assertEquals

class TrayChoiceTest {
  private val black = PrintFilament(1, NeededFilament("PLA", "#101010", "GFA00"))
  private val white = PrintFilament(2, NeededFilament("PLA", "#FFFFFF", "GFA00"))

  private fun tray(position: Int, type: String? = "PLA", color: String? = "#101010", id: String? = "GFA00", unit: Int? = 0) = Tray(unit, position, isEmpty = false, materialType = type, colorHex = color, filamentId = id)

  private fun state(vararg trays: Tray, external: List<Tray> = emptyList()) = PrinterState(
    activity = PrinterActivity.IDLE, activityName = "IDLE", progressPercent = null, remainingMinutes = null, layer = null, totalLayers = null, jobName = null, nozzles = emptyList(),
    amsUnits = trays.groupBy { it.unit!! }.map { (unit, own) -> AmsUnit(unit, null, null, own) }, externalSpools = external, updatedAtEpochMillis = 0,
  )

  /** The name of the tray chosen for each, or the reason there is none. */
  private fun choose(state: PrinterState, vararg needed: PrintFilament, byHand: Map<Int, TrayPlace> = emptyMap()) = chooseTrays(needed.toList(), state, byHand).map {
    when (it) {
      is TrayChoice.Chosen -> it.tray.place.label + it.warning?.let { warning -> " ($warning)" }.orEmpty()
      is TrayChoice.Refused -> it.reason
    }
  }

  @Test
  fun eachFilamentGetsTheTrayWithItsPlasticAndColor() {
    assertEquals(listOf("A2", "B1"), choose(state(tray(0, color = "#FF0000"), tray(1), tray(0, color = "#FAFAFA", unit = 1)), black, white))
    assertEquals(listOf("HT-A"), choose(state(tray(0, "PETG"), tray(0, unit = 128)), black))
  }

  @Test
  fun theSameFilamentGoesBeforeOneThatOnlyLooksTheSame() {
    assertEquals(listOf("A2"), choose(state(tray(0, id = "GFL99"), tray(1, color = "#151515")), black))
  }

  @Test
  fun everyTrayIsAnOptionWithWhatSpeaksAgainstIt() {
    val state = state(tray(0), tray(1, color = "#FF0000"), tray(2, "PETG"), tray(3, null, null), external = listOf(tray(254, unit = null)))
    fun options(count: Int) = trayOptions(black, count, state).map { Triple(it.name, it.canUse, it.warning) }
    assertEquals(
      listOf(
        Triple("A1", true, null), Triple("A2", true, "A2 is another color: #FF0000."), Triple("A3", false, null),
        Triple("A4", true, "The machine does not know what is in A4."), Triple("the external spool", true, null),
      ),
      options(1),
    )
    assertEquals(Triple("the external spool", false, null), options(2).last())
    val empty = PrinterState(
      PrinterActivity.IDLE, null, null, null, null, null, null, emptyList(), listOf(AmsUnit(0, null, null, listOf(Tray(0, 0, isEmpty = true)))), emptyList(), 0,
    )
    assertEquals(listOf(false to null), trayOptions(black, 1, empty).map { it.canUse to it.material })
  }

  @Test
  fun spoolsThatAreAlikeWillBothDoAndTheFirstIsTaken() {
    assertEquals(listOf("A1"), choose(state(tray(0), tray(1)), black))
  }

  @Test
  fun nothingIsGuessedBetweenSpoolsThatAreNotAlike() {
    assertEquals(listOf("Filament 1 (PLA #101010) could be A1 or A2. Say which."), choose(state(tray(0, color = "#1A1A1A"), tray(1, color = "#1C1C1C")), black))
    // Unless one is the very color.
    assertEquals(listOf("A1"), choose(state(tray(0), tray(1, color = "#1C1C1C")), black))
  }

  @Test
  fun anotherPlasticColorOrAnUnknownSpoolIsNoMatch() {
    assertEquals(listOf("Filament 1 (PLA #101010) is not loaded."), choose(state(tray(0, "PETG"), tray(1, "PLA-CF")), black))
    assertEquals(listOf("Filament 1 (PLA #101010) is in another color: #FF0000 in A1, no color in A2."), choose(state(tray(0, color = "#FF0000"), tray(1, color = null)), black))
    assertEquals(listOf("Filament 1 (PLA #101010) is nowhere known: A3 does not say what it holds."), choose(state(tray(2, null, null, null)), black))
    assertEquals(listOf("Filament 1 (PLA #101010) is not loaded."), choose(state(Tray(0, 0, isEmpty = true)), black))
  }

  @Test
  fun twoDifferentFilamentsNeverShareASpool() {
    val near = PrintFilament(2, NeededFilament("PLA", "#1A1A1A"))
    val reasons = choose(state(tray(0, color = "#151515")), black, near)
    assertEquals("Filament 1 (PLA #101010) and filament 2 (PLA #1A1A1A) would both come from A1.", reasons.first())
    assertEquals(2, reasons.count { "would both come" in it })
    // Two that are the same may.
    assertEquals(listOf("A1", "A1"), choose(state(tray(0)), black, black.copy(number = 2)))
  }

  @Test
  fun theExternalSpoolIsOnlyForAPrintWithOneFilament() {
    val external = tray(254, unit = null)
    assertEquals(listOf("the external spool"), choose(state(external = listOf(external)), black))
    assertEquals(listOf("A1"), choose(state(tray(0), external = listOf(external)), black))
    val petg = PrintFilament(1, NeededFilament("PETG", "#101010"))
    assertEquals(listOf("Filament 1 (PETG #101010) is not loaded.", "A1"), choose(state(tray(0, color = "#FFFFFF"), external = listOf(tray(254, "PETG", unit = null))), petg, white))
  }

  @Test
  fun aPersonCanChooseAnotherColorOrAnUnknownSpoolButNotAnotherPlastic() {
    val state = state(tray(0, color = "#FF0000"), tray(1, null, null, null), tray(2, "PETG"), Tray(0, 3, isEmpty = true), external = listOf(tray(254, unit = null)))
    fun chosen(unit: Int?, position: Int) = choose(state, black, byHand = mapOf(1 to TrayPlace(unit, position))).single()
    assertEquals("A1 (A1 is another color: #FF0000.)", chosen(0, 0))
    assertEquals("A2 (The machine does not know what is in A2.)", chosen(0, 1))
    assertEquals("Filament 1 (PLA #101010) is to come from A3, which holds PETG.", chosen(0, 2))
    assertEquals("Filament 1 (PLA #101010) is to come from A4, which is empty.", chosen(0, 3))
    assertEquals("Filament 1 (PLA #101010) is to come from B1, which the machine does not have.", chosen(1, 0))
    assertEquals("the external spool", chosen(null, 254))
  }

  @Test
  fun traysAreNumberedAsThePrinterDoes() {
    assertEquals(listOf(0, 7, 15, 129, null), listOf(TrayPlace(0, 0), TrayPlace(1, 3), TrayPlace(3, 3), TrayPlace(129, 0), TrayPlace(null, 254)).map { it.wireNumber })
  }
}
