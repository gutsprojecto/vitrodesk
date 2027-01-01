package de.feldlicht.vitrodesk.terminal

/**
 * Finds a web address under a tapped cell.
 */
internal object LinkFinder {
  private val URL = Regex(
    "(?:https?|ftp)://[^\\s<>\"'`{}|\\\\^\u2500-\u259F]+|www\\.[^\\s<>\"'`{}|\\\\^\u2500-\u259F]+",
    RegexOption.IGNORE_CASE
  )

  private val START = Regex("(?:https?|ftp)://|www\\.", RegexOption.IGNORE_CASE)

  // Punctuation that usually ends a sentence, not the address.
  private const val TRAILING = ".,;:!?'\")]}>"

  /**
   * [cells] holds each cell's text: " " for a blank cell and "" for the second half of a wide
   * character. Returns the address covering [col], or null.
   */
  fun find(cells: List<String>, col: Int): String? {
    if (col < 0 || col >= cells.size) return null
    val text = StringBuilder()
    val cellOfChar = ArrayList<Int>()
    for ((i, cell) in cells.withIndex()) {
      for (ch in cell) cellOfChar.add(i)
      text.append(cell)
    }
    for (match in URL.findAll(text)) {
      var end = match.range.last
      while (end > match.range.first && TRAILING.indexOf(text[end]) >= 0 && !keepsBracket(text, match.range.first, end)) {
        end--
      }
      val first = cellOfChar[match.range.first]
      var last = cellOfChar[end]
      // A wide last character also covers its spacer cell.
      while (last + 1 < cells.size && cells[last + 1].isEmpty()) last++
      if (col in first..last) {
        val url = text.substring(match.range.first, end + 1)
        return if (url.startsWith("www.", ignoreCase = true)) "https://$url" else url
      }
    }
    return null
  }

  /**
   * [find] across soft wrapped rows: a long address that fills a row to the last column goes on
   * at the start of the next one. [rowAt] gives the cells of a row, null when unknown, and is only
   * asked for those around [row]. Rows with a tmux pane border are never joined, the next row may
   * belong to another pane.
   */
  fun findWrapped(rowCount: Int, row: Int, col: Int, rowAt: (Int) -> List<String>?): String? {
    val cache = HashMap<Int, List<String>?>()
    val rows = { r: Int -> cache.getOrPut(r) { rowAt(r) } }
    val here = rows(row) ?: return null
    var first = row
    while (first > 0 && row - first < MAX_WRAP_ROWS && joins(rows(first - 1), rows(first))) first--
    var last = row
    while (last + 1 < rowCount && last - row < MAX_WRAP_ROWS && joins(rows(last), rows(last + 1))) last++
    if (first == last) return find(here, col)
    val cells = ArrayList<String>()
    var offset = col
    for (r in first..last) {
      val cellsOfRow = rows(r)!!
      if (r < row) offset += cellsOfRow.size
      cells.addAll(cellsOfRow)
    }
    return find(cells, offset)
  }

  private const val MAX_WRAP_ROWS = 8
  private const val PANE_BORDER = '│'

  private fun joins(upper: List<String>?, lower: List<String>?): Boolean {
    if (upper.isNullOrEmpty() || lower.isNullOrEmpty()) return false
    // "" is the second half of a wide character, so the row is still full.
    if (upper.last() == " " || lower.first() == " " || lower.first().isEmpty()) return false
    if (upper.any { PANE_BORDER in it } || lower.any { PANE_BORDER in it }) return false
    // A full row does not go on when a new address starts in the next one.
    return START.matchAt(lower.joinToString(""), 0) == null
  }

  // Keeps a closing bracket that matches one inside the address, like a wiki link.
  private fun keepsBracket(text: CharSequence, start: Int, end: Int): Boolean {
    val open = when (text[end]) {
      ')' -> '('
      ']' -> '['
      '}' -> '{'
      else -> return false
    }
    var opens = 0
    var closes = 0
    for (i in start..end) {
      if (text[i] == open) opens++
      if (text[i] == text[end]) closes++
    }
    return opens >= closes
  }
}
