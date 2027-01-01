package de.feldlicht.vitrodesk

import org.junit.Assert.assertEquals
import org.junit.Test

class LettersTest {
  @Test fun twoLettersEach() = assertEquals(listOf("St", "Oa", "Ku"), lettersFor(listOf("Stadt", "oase", "Kurve")))

  @Test fun numbersWhereTwoLookTheSame() =
    assertEquals(listOf("S1", "S2", "Oa"), lettersFor(listOf("Stadt", "Statusbar", "Oase")))

  @Test fun signsDoNotCount() = assertEquals(listOf("Pw", "?"), lettersFor(listOf("~pw@host", "---")))
}
