package de.feldlicht.vitrodesk

import de.feldlicht.vitrodesk.screens.Move
import de.feldlicht.vitrodesk.screens.Seen
import de.feldlicht.vitrodesk.screens.Way
import de.feldlicht.vitrodesk.screens.movesFor
import org.junit.Assert.assertEquals
import org.junit.Test

class TurnsTest {
  private fun tabs(ids: String, fresh: String = "") = ids.map { Seen("$it", it in fresh) }
  private fun set(ids: String) = ids.map { "$it" }.toSet()

  @Test fun aNewTerminalGrowsOverTheOldOne() =
    assertEquals(mapOf("b" to Move(Way.GROW), "a" to Move(Way.STAY)), movesFor(set("a"), set("b"), "a", "b", null, null, tabs("ab", "b"), true))

  @Test fun switchingFollowsTheOrderInTheDock() {
    assertEquals(mapOf("c" to Move(Way.SLIDE, 1), "a" to Move(Way.STAY, 1)), movesFor(set("a"), set("c"), "a", "c", null, null, tabs("abc"), true))
    assertEquals(mapOf("a" to Move(Way.SLIDE, -1), "c" to Move(Way.STAY, -1)), movesFor(set("c"), set("a"), "c", "a", null, null, tabs("abc"), true))
  }

  @Test fun aClosedOneGoesBackToTheDock() {
    assertEquals(mapOf("b" to Move(Way.STAY), "a" to Move(Way.SHRINK)), movesFor(set("a"), set("b"), "a", "b", null, null, tabs("b"), true))
    assertEquals(mapOf("a" to Move(Way.SHRINK)), movesFor(set("a"), set(""), "a", null, null, null, tabs(""), false))
  }

  @Test fun otherPagesFade() {
    assertEquals(mapOf("a" to Move(Way.FADE)), movesFor(set("a"), set(""), "a", "a", null, null, tabs("ab"), false))
    assertEquals(mapOf("a" to Move(Way.FADE)), movesFor(set(""), set("a"), "a", "a", null, null, tabs("ab"), true))
  }

  @Test fun theSecondHalfComesFromItsSide() {
    val pair = SideBySide("a", "b")
    assertEquals(mapOf("b" to Move(Way.SIDE, 1)), movesFor(set("a"), set("ab"), "a", "a", null, pair, tabs("ab"), true))
    assertEquals(mapOf("b" to Move(Way.SIDE, 1)), movesFor(set("ab"), set("a"), "a", "a", pair, null, tabs("ab"), true))
  }

  @Test fun theOtherHalfTakingTheKeysMovesNothing() {
    val pair = SideBySide("a", "b")
    assertEquals(emptyMap<String, Move>(), movesFor(set("ab"), set("ab"), "a", "b", pair, pair, tabs("ab"), true))
  }
}
