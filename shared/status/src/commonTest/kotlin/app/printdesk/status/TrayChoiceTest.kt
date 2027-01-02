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

  private fun plan(state: PrinterState, vararg needed: PrintFilament, byHand: Map<Int, TrayPlace> = emptyMap()) = planFilaments(needed.toList(), chooseTrays(needed.toList(), state, byHand), state)

  private fun PlannedFilament.reasons() = options.associate { it.name to it.reason }

  @Test
  fun aTrayThatCannotBeUsedSaysWhy() {
    val state = state(tray(0), tray(1, color = "#FFFFFF"), tray(2, "PETG"), Tray(0, 3, isEmpty = true), external = listOf(tray(254, unit = null)))
    assertEquals(
      mapOf("A1" to null, "A2" to "A2 is taken by filament 2.", "A3" to "A3 holds PETG, not PLA.", "A4" to "A4 is empty.", "the external spool" to "The external spool can only be used by a print with one filament."),
      plan(state, black, white).first().reasons(),
    )
    assertEquals(listOf(true, false, false, false, false), plan(state, black, white).first().options.map { it.canUse })
    // Alone it has them all to itself, and two that are alike can share.
    assertEquals(null, plan(state, black).single().reasons()["A2"])
    assertEquals(null, plan(state, black, black.copy(number = 2)).first().reasons()["A1"])
  }

  @Test
  fun twoFilamentsCanSwapTraysWhenEachCanUseTheOthers() {
    val two = state(tray(0), tray(1, color = "#FFFFFF"))
    assertEquals(listOf(null, 2), plan(two, black, white).first().options.map { it.swapWith })
    assertEquals(listOf(1, null), plan(two, black, white).last().options.map { it.swapWith })
    // Nothing to give in exchange.
    val gold = PrintFilament(3, NeededFilament("PLA", "#C9A24A"))
    assertEquals(listOf(null, null), plan(two, black, white, gold).last().options.map { it.swapWith })
    // White may take black's tray, which a third one like black would still be in.
    val also = black.copy(number = 3)
    assertEquals(listOf(null, null), plan(two, black, white, also).first().options.map { it.swapWith })
    assertEquals(listOf("A2", "A1"), choose(two, black, white, byHand = mapOf(1 to TrayPlace(0, 1), 2 to TrayPlace(0, 0))).map { it.substringBefore(" ") })
  }

  @Test
  fun aTrayChosenByHandIsKeptFromOneThatIsNot() {
    val near = PrintFilament(2, NeededFilament("PLA", "#1A1A1A"))
    val choices = choose(state(tray(0, color = "#151515")), black, near, byHand = mapOf(1 to TrayPlace(0, 0)))
    assertEquals(listOf("A1", "Filament 2 (PLA #1A1A1A) and filament 1 (PLA #101010) would both come from A1."), choices)
    assertEquals(2, choose(state(tray(0, color = "#151515")), black, near, byHand = mapOf(1 to TrayPlace(0, 0), 2 to TrayPlace(0, 0))).count { "would both come" in it })
  }

  @Test
  fun aFilamentNeedsLoadingWhenNoTrayIsLeftForIt() {
    val gold = PrintFilament(3, NeededFilament("PLA", "#C9A24A"))
    val petg = PrintFilament(4, NeededFilament("PETG", "#101010"))
    fun toLoad(state: PrinterState, vararg needed: PrintFilament) = plan(state, *needed).filter { it.needsLoading }.map { it.number }
    val two = state(tray(0), tray(1, color = "#FFFFFF"))
    assertEquals(emptyList(), toLoad(two, black, white))
    assertEquals(listOf(3), toLoad(two, black, white, gold))
    assertEquals(listOf(3), toLoad(two, gold, black, white))
    assertEquals(listOf(4), toLoad(two, black, petg))
    // Another color is there to be chosen.
    assertEquals(emptyList(), toLoad(two, black, gold))
    // One tray, and neither has it by itself.
    assertEquals(listOf(3), toLoad(state(tray(0, color = "#FF0000")), black, gold))
    // Alike ones share, and the external spool is not for several.
    assertEquals(emptyList(), toLoad(state(tray(0)), black, black.copy(number = 2)))
    assertEquals(listOf(2), toLoad(state(tray(0), external = listOf(tray(254, color = "#FFFFFF", unit = null))), black, white))
    // Without a machine there is nothing to say.
    assertEquals(listOf(false to 0), planFilaments(listOf(black), emptyList(), null).map { it.needsLoading to it.options.size })
  }

  @Test
  fun whatIsLoadedIsListedAsItStandsInTheMachine() {
    val state = state(
      tray(0).copy(subBrand = "PLA Basic", remainingPercent = 64), Tray(0, 1, isEmpty = true), tray(0, null, null, null, unit = 1), tray(0, "PETG", unit = 128), tray(0, unit = 64), external = listOf(tray(254, unit = null)),
    )
    val units = loadedUnits(state) { hex -> "Coal".takeIf { hex == "#101010" } }
    assertEquals(listOf(0 to "AMS 1", 1 to "AMS 2", 128 to "AMS HT 1", null to "External spool"), units.map { it.unit to it.name })
    assertEquals(
      listOf(LoadedSlot(TrayPlace(0, 0), "A1", "PLA Basic", "#101010", "Coal", 64, false), LoadedSlot(TrayPlace(0, 1), "A2", null, null, null, null, true)), units.first().slots,
    )
    assertEquals(listOf(null, "PETG", "PLA"), units.drop(1).map { it.slots.single().material })
  }

  @Test
  fun everyTrayIsAnOptionWithWhatSpeaksAgainstIt() {
    val state = state(tray(0), tray(1, color = "#FF0000"), tray(2, "PETG"), tray(3, null, null), external = listOf(tray(254, unit = null)))
    fun options(count: Int) = plan(state, *listOf(black, white).take(count).toTypedArray()).first().options.map { Triple(it.name, it.canUse, it.warning) }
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
    assertEquals(listOf(false to null), plan(empty, black).single().options.map { it.canUse to it.material })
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
