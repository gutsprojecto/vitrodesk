package de.feldlicht.vitrodesk.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class ScrollingTest {
  private fun screen(vararg lines: String) = lines.map { l -> l.padEnd(20).map { it.toString() } }
  private fun text(from: Int, count: Int = 10) = Array(count) { "line ${from + it}" }

  @Test fun movesByPixelsAndCountsRows() {
    val at = RowOffset()
    assertEquals(0, at.move(7f, 20)); assertEquals(7, at.px)
    assertEquals(1, at.move(15f, 20)); assertEquals(2, at.px)
    assertEquals(-1, at.move(-3f, 20)); assertEquals(19, at.px)
    assertEquals(-1, at.move(-39f, 20)); assertEquals(0, at.px)
  }

  @Test fun partsOfPixelsAddUp() {
    val at = RowOffset()
    var rows = 0
    repeat(100) { rows += at.move(.5f, 20) }
    assertEquals(50, rows * 20 + at.px)
    repeat(100) { rows += at.move(-.5f, 20) }
    assertEquals(0, rows * 20 + at.px)
  }

  @Test fun comesToRest() {
    var left = 60f
    var frames = 0
    while (left != 0f) { left = ease(left, 16, 45f); frames++ }
    assertEquals(true, frames in 5..25)
  }

  @Test fun findsTextThatMovedUp() =
    assertEquals(Shift(0, 10, 0, 20, 3), findShift(screen(*text(0)), screen(*text(3)), 5, 4))

  @Test fun findsTextThatMovedDown() =
    assertEquals(Shift(0, 10, 0, 20, -2), findShift(screen(*text(4)), screen(*text(2)), 5, 4))

  @Test fun leavesTheStatusLineAlone() =
    assertEquals(Shift(0, 10, 0, 20, 2), findShift(screen(*text(0), "[main] 0:bash"), screen(*text(2), "[main] 0:bash"), 5, 4))

  @Test fun staysInsideThePane() {
    val before = screen(*Array(10) { "same $it".padEnd(9) + "│line $it" })
    val after = screen(*Array(10) { "same $it".padEnd(9) + "│line ${it + 2}" })
    assertEquals(Shift(0, 10, 10, 20, 2), findShift(before, after, 5, 14))
    assertNull(findShift(before, after, 5, 3))
  }

  @Test fun newTextIsNotScrolling() {
    assertNull(findShift(screen(*text(0)), screen(*text(100)), 5, 4))
    assertNull(findShift(screen(*text(0)), screen(*text(0)), 5, 4))
    assertNull(findShift(screen(*Array(10) { "~" }), screen(*Array(10) { "~" }), 5, 4))
  }

  @Test fun aLineThatChangesDoesNotTearTheText() {
    val before = text(0).also { it[6] = "clock 1" }
    val after = text(3).also { it[3] = "clock 2" }
    assertEquals(Shift(0, 10, 0, 20, 3), findShift(screen(*before), screen(*after), 8, 4))
  }

  @Test fun knowsOtherText() {
    val all = Shift(0, 10, 0, 20, 3)
    assertTrue(isOther(screen(*text(0)), screen(*text(100)), all))
    assertFalse(isOther(screen(*text(0)), screen(*text(0).also { it[2] = "clock" }), all))
  }

  @Test fun theFirstRowMovesUnderThePositionOfTmux() {
    fun over(from: Int, at: String) = text(from).also { it[0] = it[0].padEnd(14) + at }
    assertEquals(Shift(0, 10, 0, 20, 3, pinned = 14), findShift(screen(*over(0, "[9/99]")), screen(*over(3, "[6/99]")), 5, 4))
    assertEquals(Shift(0, 10, 0, 20, -3, pinned = 14), findShift(screen(*over(3, "[6/99]")), screen(*over(0, "[9/99]")), 5, 4))
  }

  @Test fun aTitleAboveTheTextStays() =
    assertEquals(Shift(1, 11, 0, 20, 2), findShift(screen("line title", *text(0)), screen("line title", *text(2)), 5, 4))
}
