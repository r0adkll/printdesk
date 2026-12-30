package app.printdesk.threemf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PurgeVolumesTest {
  /** Values Bambu Studio 2.9 wrote for these pairs on a printer whose nozzle holds 110 mm3. */
  private val fromTheSlicer = listOf(
    Triple("#161616", "#FFFFFF", 635), Triple("#161616", "#C12E1F", 427), Triple("#161616", "#898989", 430),
    Triple("#161616", "#F930F3", 536), Triple("#FFFFFF", "#161616", 183), Triple("#FFFFFF", "#C12E1F", 288),
    Triple("#FFFFFF", "#898989", 170), Triple("#FFFFFF", "#F930F3", 313), Triple("#C12E1F", "#161616", 193),
    Triple("#C12E1F", "#FFFFFF", 614), Triple("#C12E1F", "#898989", 388), Triple("#C12E1F", "#F930F3", 397),
    Triple("#898989", "#161616", 170), Triple("#898989", "#FFFFFF", 436), Triple("#898989", "#F930F3", 292),
    Triple("#F930F3", "#161616", 218), Triple("#F930F3", "#FFFFFF", 568), Triple("#F930F3", "#C12E1F", 292),
    Triple("#F930F3", "#898989", 318),
    Triple("#FEC600", "#9D432C", 284), Triple("#FEC600", "#FFFFFF", 488), Triple("#FEC600", "#C12E1F", 281),
    Triple("#FEC600", "#FF00FF", 354), Triple("#FEC600", "#FF6A13", 214), Triple("#9D432C", "#FEC600", 505),
    Triple("#9D432C", "#FFFFFF", 579), Triple("#9D432C", "#C12E1F", 170), Triple("#9D432C", "#FF00FF", 373),
    Triple("#FFFFFF", "#FEC600", 349), Triple("#FFFFFF", "#9D432C", 245), Triple("#FFFFFF", "#FF00FF", 366),
    Triple("#FFFFFF", "#FF6A13", 342), Triple("#C12E1F", "#FEC600", 509), Triple("#C12E1F", "#9D432C", 172),
    Triple("#C12E1F", "#FF00FF", 375), Triple("#FF00FF", "#FEC600", 580), Triple("#FF00FF", "#9D432C", 282),
    Triple("#FF00FF", "#FFFFFF", 650), Triple("#FF00FF", "#C12E1F", 305), Triple("#FF00FF", "#FF6A13", 479),
    Triple("#FF6A13", "#FEC600", 355), Triple("#FF6A13", "#FFFFFF", 573), Triple("#FF6A13", "#FF00FF", 345),
    Triple("#000000", "#8E9089", 486), Triple("#000000", "#F930F3", 576), Triple("#8E9089", "#000000", 170),
    Triple("#8E9089", "#F930F3", 297), Triple("#F930F3", "#000000", 210), Triple("#F930F3", "#8E9089", 338),
  )

  @Test
  fun matchesTheSlicerForEveryKnownPair() {
    val wrong = fromTheSlicer.mapNotNull { (from, to, expected) ->
      val got = PurgeVolumes.between(from, to, 110)
      if (got == expected) null else "$from to $to: expected $expected, got $got"
    }
    assertEquals(emptyList(), wrong)
  }

  @Test
  fun goingLighterTakesMoreThanGoingDarker() {
    assertEquals(635, PurgeVolumes.between("#161616", "#FFFFFF", 110))
    assertEquals(183, PurgeVolumes.between("#FFFFFF", "#161616", 110))
  }

  @Test
  fun theNozzleVolumeIsAddedAndTheSameColourStillClearsTheNozzle() {
    assertEquals(PurgeVolumes.between("#161616", "#FFFFFF", 110) - 3, PurgeVolumes.between("#161616", "#FFFFFF", 107))
    assertEquals(60 + 107, PurgeVolumes.between("#123456", "#123456", 107))
  }

  @Test
  fun neverAboveTheCeiling() {
    assertEquals(900, PurgeVolumes.between("#000000", "#FFFFFF", 600))
  }

  @Test
  fun aFullyTransparentColourCountsAsWhite() {
    assertEquals(PurgeVolumes.between("#161616", "#FFFFFF", 110), PurgeVolumes.between("#161616", "#12345600", 110))
    assertEquals(PurgeVolumes.between("#161616", "#C12E1F", 110), PurgeVolumes.between("#161616FF", "#C12E1FFF", 110))
  }

  @Test
  fun aMatrixHasZeroOnItsDiagonalAndFromInRows() {
    assertEquals(
      listOf(listOf(0, 635, 427), listOf(183, 0, 288), listOf(193, 614, 0)),
      PurgeVolumes.matrix(listOf("#161616", "#FFFFFF", "#C12E1F"), 110),
    )
  }

  @Test
  fun somethingThatIsNotAColourIsRefused() {
    assertFailsWith<IllegalArgumentException> { PurgeVolumes.between("teal", "#FFFFFF", 110) }
  }
}
