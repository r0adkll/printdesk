package app.printdesk.status

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class LoadedFilamentsTest {

  private fun tray(position: Int, type: String?, color: String?, id: String? = null, brand: String? = null) =
    Tray(unit = 0, position = position, isEmpty = false, materialType = type, colorHex = color, filamentId = id, subBrand = brand)

  private fun empty(position: Int) = Tray(unit = 0, position = position, isEmpty = true)

  private fun state(vararg trays: Tray, external: List<Tray> = emptyList()) = PrinterState(
    activity = null, activityName = null, progressPercent = null, remainingMinutes = null, layer = null, totalLayers = null,
    jobName = null, nozzles = emptyList(),
    amsUnits = if (trays.isEmpty()) emptyList() else listOf(AmsUnit(0, null, null, trays.toList())),
    externalSpools = external, updatedAtEpochMillis = 1,
  )

  private fun fit(type: String, color: String, state: PrinterState, id: String? = null) =
    compareFilaments(listOf(NeededFilament(type, color, id)), state).single()

  private fun assertMatches(position: Int, fit: FilamentFit) = assertEquals(position, assertIs<FilamentFit.Match>(fit).tray.position)

  @Test
  fun theSameHexMatchesHoweverItIsWritten() {
    val loaded = state(tray(0, "PETG", "#FFFFFF"), tray(1, "PLA", "#1A2B3C"))

    for (color in listOf("#1A2B3C", "#1a2b3c", "1A2B3C", "#1A2B3CFF")) assertMatches(1, fit("PLA", color, loaded))
  }

  @Test
  fun aCloseColorMatchesAndAnotherDoesNot() {
    assertMatches(0, fit("PLA", "#0078BF", state(tray(0, "PLA", "#0A7EC2"))))
    assertMatches(0, fit("PLA", "#FFFFFF", state(tray(0, "PLA", "#F5F5F0"))))

    for ((needed, loaded) in listOf("#FFFFFF" to "#E8DBB7", "#000000" to "#333333", "#FF0000" to "#FF6A13", "#0D6284" to "#057748")) {
      assertIs<FilamentFit.SameMaterialOtherColor>(fit("PLA", needed, state(tray(0, "PLA", loaded))), "$needed and $loaded")
    }
  }

  @Test
  fun theClosestOfSeveralIsGiven() {
    assertMatches(1, fit("PLA", "#0078BF", state(tray(0, "PLA", "#0A7EC2"), tray(1, "PLA", "#0078BF"))))
  }

  @Test
  fun otherColorsAreListedClosestFirstAndUnreadableOnesLast() {
    val fit = fit("PLA", "#FFFFFF", state(tray(0, "PLA", null), tray(1, "PLA", "#000000"), tray(2, "PLA", "#E8DBB7"), tray(3, "PETG", "#FFFFFF")))

    assertEquals(listOf(2, 1, 0), assertIs<FilamentFit.SameMaterialOtherColor>(fit).trays.map { it.position })
  }

  @Test
  fun aColorThatCannotBeReadNeverMatches() {
    assertIs<FilamentFit.SameMaterialOtherColor>(fit("PLA", "white", state(tray(0, "PLA", "#FFFFFF"))))
    assertIs<FilamentFit.SameMaterialOtherColor>(fit("PLA", "white", state(tray(0, "PLA", "white"))))
  }

  @Test
  fun subTypesAreTheSameMaterial() {
    val loaded = state(tray(0, "PLA", "#FFFFFF", brand = "PLA Matte"))

    for (type in listOf("PLA", "pla", " PLA ", "PLA Matte", "PLA Basic", "PLA+", "PLA (Silk)")) assertMatches(0, fit(type, "#FFFFFF", loaded))
    assertMatches(0, fit("PLA", "#FFFFFF", state(tray(0, "PLA Matte", "#FFFFFF"))))
  }

  @Test
  fun otherPlasticsAreNot() {
    for ((needed, loaded) in listOf("PETG" to "PLA", "PLA" to "PETG", "PLA" to "PLA-CF", "PLA CF" to "PLA", "PA" to "PLA", "PET-CF" to "PETG")) {
      assertEquals(FilamentFit.NotFound, fit(needed, "#FFFFFF", state(tray(0, loaded, "#FFFFFF"))), "$needed and $loaded")
    }
    assertMatches(0, fit("PLA CF", "#FFFFFF", state(tray(0, "PLA-CF", "#FFFFFF"))))
  }

  @Test
  fun theFilamentIdMakesItSurerButIsNeitherNeededNorEnough() {
    val white = state(tray(0, "PLA", "#FFFFFF", "GFA00"), tray(1, "PLA", "#FCFCFC", "GFA01"))

    assertEquals(false, assertIs<FilamentFit.Match>(fit("PLA", "#FFFFFF", white)).isSameFilament)
    assertEquals(false, assertIs<FilamentFit.Match>(fit("PLA", "#FFFFFF", white, id = "GFA99")).isSameFilament)
    val same = assertIs<FilamentFit.Match>(fit("PLA", "#FFFFFF", white, id = "GFA01"))
    assertEquals(true, same.isSameFilament)
    assertEquals(1, same.tray.position)
    // The same product in another color, and an id that contradicts the material.
    assertIs<FilamentFit.SameMaterialOtherColor>(fit("PLA", "#FF0000", white, id = "GFA00"))
    assertEquals(FilamentFit.NotFound, fit("PETG", "#FFFFFF", white, id = "GFA00"))
  }

  @Test
  fun anExternalSpoolCountsToo() {
    val spool = Tray(unit = null, position = 254, isEmpty = false, materialType = "PETG", colorHex = "#00FF00")

    assertMatches(254, fit("PETG", "#00FF00", state(tray(0, "PLA", "#FFFFFF"), external = listOf(spool))))
  }

  @Test
  fun twoFilamentsCanMatchOneTray() {
    val needed = listOf(NeededFilament("PLA", "#FFFFFF"), NeededFilament("PETG", "#FFFFFF"), NeededFilament("PLA", "#FEFEFE"))
    val fits = compareFilaments(needed, state(tray(2, "PLA", "#FFFFFF")))

    assertMatches(2, fits[0])
    assertEquals(FilamentFit.NotFound, fits[1])
    assertMatches(2, fits[2])
  }

  @Test
  fun noTraysIsUnknownButEmptyTraysAreNot() {
    assertEquals(FilamentFit.Unknown, fit("PLA", "#FFFFFF", state()))
    assertEquals(FilamentFit.NotFound, fit("PLA", "#FFFFFF", state(empty(0), empty(1))))
  }

  @Test
  fun aLoadedTrayThatDoesNotSayWhatItHoldsLeavesItOpen() {
    assertEquals(FilamentFit.Unknown, fit("PLA", "#FFFFFF", state(tray(0, null, null), tray(1, "PETG", "#FFFFFF"))))
    assertMatches(1, fit("PLA", "#FFFFFF", state(tray(0, null, null), tray(1, "PLA", "#FFFFFF"))))
  }

  @Test
  fun aFilamentWithNoTypeMatchesNothing() {
    assertEquals(FilamentFit.NotFound, fit("", "#FFFFFF", state(tray(0, "PLA", "#FFFFFF"))))
    assertEquals(FilamentFit.NotFound, fit("+", "#FFFFFF", state(tray(0, "PLA", "#FFFFFF"))))
  }
}
