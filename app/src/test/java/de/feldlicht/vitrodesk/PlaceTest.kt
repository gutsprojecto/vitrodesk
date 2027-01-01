package de.feldlicht.vitrodesk

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import de.feldlicht.vitrodesk.ui.placeAt
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaceTest {
  private val area = IntSize(1000, 800)
  private val window = IntSize(300, 200)

  @Test fun opensRightBelowThePress() =
    assertEquals(IntOffset(108, 108), placeAt(IntOffset(100, 100), window, area, 8))

  @Test fun turnsAroundNearTheEdges() =
    assertEquals(IntOffset(642, 542), placeAt(IntOffset(950, 750), window, area, 8))

  @Test fun staysInsideWhenItFitsNeitherWay() =
    assertEquals(IntOffset(8, 8), placeAt(IntOffset(500, 400), IntSize(990, 790), area, 8))
}
