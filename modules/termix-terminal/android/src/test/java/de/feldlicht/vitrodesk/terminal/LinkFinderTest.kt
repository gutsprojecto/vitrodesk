package de.feldlicht.vitrodesk.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinkFinderTest {
  private fun inText(line: String, col: Int) = LinkFinder.find(line.map { it.toString() }, col)
  private fun inRows(rows: List<List<String>>, row: Int, col: Int) = LinkFinder.findWrapped(rows.size, row, col) { rows[it] }

  @Test
  fun findsTheAddressUnderTheTap() {
    val line = "see https://termix.site/docs for more"
    assertEquals("https://termix.site/docs", inText(line, 4))
    assertEquals("https://termix.site/docs", inText(line, 27))
    assertNull(inText(line, 2))
    assertNull(inText(line, 29))
  }

  @Test
  fun dropsSentencePunctuation() {
    assertEquals("http://a.b/c", inText("go to http://a.b/c.", 8))
    assertEquals("http://a.b/c", inText("(http://a.b/c)", 3))
  }

  @Test
  fun keepsBracketsThatBelongToTheAddress() {
    val url = "https://en.wikipedia.org/wiki/Bash_(Unix_shell)"
    assertEquals(url, inText(url, 5))
  }

  @Test
  fun addsHttpsToWww() {
    assertEquals("https://www.termix.site", inText("www.termix.site", 0))
  }

  @Test
  fun wideCharactersTakeTwoColumns() {
    // "日" fills columns 0 and 1, so the address starts at column 3.
    val cells = listOf("日", "", " ") + "https://x.y".map { it.toString() }
    assertEquals("https://x.y", LinkFinder.find(cells, 3))
    assertNull(LinkFinder.find(cells, 1))
  }

  private fun row(text: String) = text.map { it.toString() }

  @Test
  fun joinsAddressesWrappedOverRows() {
    val rows = listOf(row("see https://ex"), row("ample.org/a/b "), row("next line     "))
    assertEquals("https://example.org/a/b", inRows(rows, 0, 6))
    assertEquals("https://example.org/a/b", inRows(rows, 1, 2))
    assertNull(inRows(rows, 2, 1))
  }

  @Test
  fun keepsRowsApartWhenTheRowIsNotFull() {
    val rows = listOf(row("https://a.b/c "), row("def           "))
    assertEquals("https://a.b/c", inRows(rows, 0, 3))
  }

  @Test
  fun neverJoinsAcrossTmuxPanes() {
    val rows = listOf(row("x │ https://a.b"), row("y │ cdef       "))
    assertEquals("https://a.b", inRows(rows, 0, 6))
  }

  private fun screen(width: Int, vararg lines: String) =
    lines.map { line -> line.padEnd(width).map { it.toString() } }

  @Test
  fun followsALongAddressOverTheRows() {
    val rows = screen(20, "$ echo https://a.b/c", "defghijklmnopqrstuvw", "?q=1 done")
    val url = "https://a.b/cdefghijklmnopqrstuvw?q=1"
    assertEquals(url, inRows(rows, 0, 10))
    assertEquals(url, inRows(rows, 1, 5))
    assertEquals(url, inRows(rows, 2, 3))
    assertNull(inRows(rows, 2, 6))
    assertNull(inRows(rows, 0, 2))
  }

  @Test
  fun anAddressEndsWhereTheRowDoes() {
    assertEquals("http://a.b/c", inRows(screen(20, "http://a.b/c", "next"), 0, 3))
    val two = screen(12, "http://a.b/c", "http://d.e/f")
    assertEquals("http://a.b/c", inRows(two, 0, 3))
    assertEquals("http://d.e/f", inRows(two, 1, 3))
  }

  @Test
  fun aFrameAroundTheTextIsNotPartOfTheAddress() {
    val rows = screen(14, "│http://a.b/c│", "│more         │")
    assertEquals("http://a.b/c", inRows(rows, 0, 3))
  }
}
