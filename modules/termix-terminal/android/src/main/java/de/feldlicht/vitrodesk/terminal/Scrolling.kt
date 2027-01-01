package de.feldlicht.vitrodesk.terminal

import kotlin.math.abs
import kotlin.math.exp

/** How far the text stands between two rows, in whole pixels, so that nothing is ever blurred. */
internal class RowOffset {
  /** Pixels of the first row that are above the edge: 0 until one less than a row. */
  var px = 0
    private set
  private var rest = 0f

  /** Moves by [by] pixels, down is positive, and returns how many whole rows that crosses. */
  fun move(by: Float, rowHeight: Int): Int {
    val whole = (rest + by).toInt()
    rest += by - whole
    val sum = px + whole
    px = Math.floorMod(sum, rowHeight)
    return Math.floorDiv(sum, rowHeight)
  }

  fun reset() { px = 0; rest = 0f }
}

/** What is left of a way of [left] pixels after [ms]: fast at first, then ever slower. */
internal fun ease(left: Float, ms: Long, tau: Float): Float = (left * exp(-ms / tau)).let { if (abs(it) < .5f) 0f else it }

/**
 * A block of the screen whose text moved up by [by] rows, or down when negative. Ends are not part
 * of it. From column [pinned] on, its first row does not move: there tmux shows the position.
 */
internal data class Shift(val top: Int, val bottom: Int, val left: Int, val right: Int, val by: Int, val pinned: Int = right) {
  fun sameBlock(other: Shift) = top == other.top && bottom == other.bottom && left == other.left && right == other.right
}

/**
 * Programs like tmux scroll by drawing everything again. This finds what they moved: the block
 * around [row] and [col] whose lines were on the screen before, a few rows higher or lower.
 */
internal fun findShift(before: List<List<String>>, after: List<List<String>>, row: Int, col: Int): Shift? {
  val rows = after.size
  if (before.size != rows || row !in 0 until rows) return null
  val (left, right) = paneAround(after, row, col)
  fun lines(of: List<List<String>>) = of.map { cells -> cells.subList(left.coerceAtMost(cells.size), right.coerceAtMost(cells.size)).joinToString("").trimEnd() }
  val old = lines(before)
  val new = lines(after)
  var best: Shift? = null
  var most = 0
  for (by in -(rows - 2)..rows - 2) {
    if (by == 0) continue
    var start = maxOf(0, -by)
    val end = minOf(rows, rows - by)
    while (start < end) {
      if (new[start] != old[start + by]) { start++; continue }
      var stop = start
      var moved = 0
      while (stop < end) {
        if (new[stop] == old[stop + by]) { if (new[stop].isNotBlank() && new[stop] != old[stop]) moved++; stop++; continue }
        // A line that changed as it moved, like a clock, does not tear the text around it apart.
        val next = (stop + 1..minOf(stop + MAX_CHANGED, end - 1)).firstOrNull { new[it].isNotBlank() && new[it] == old[it + by] && new[it] != old[it] }
        if (next == null || (stop until next).any { new[it] == old[it] }) break
        stop = next
      }
      val top = if (by > 0) start else start + by
      val bottom = if (by > 0) stop + by else stop
      if (row in top until bottom && (moved > most || moved == most && best != null && abs(by) < abs(best.by))) {
        most = moved
        best = Shift(top, bottom, left, right, by)
      }
      start = stop
    }
  }
  return best?.takeIf { most >= MIN_MOVED }?.let { withFirstRow(it, before, after) }
}

/** The row above [block], when it moved along and only has something lying over its right end. */
private fun withFirstRow(block: Shift, before: List<List<String>>, after: List<List<String>>): Shift {
  val row = block.top - 1
  val by = block.by
  if (row < 0) return block
  val was = (if (by > 0) before.getOrNull(row + by) else before[row]) ?: return block
  val now = (if (by > 0) after[row] else after.getOrNull(row - by)) ?: return block
  fun List<String>.at(c: Int) = getOrNull(c)?.takeIf { it.isNotBlank() }
  val columns = block.left until block.right
  if (columns.all { before[row].at(it) == after[row].at(it) }) return block
  val over = columns.firstOrNull { was.at(it) != now.at(it) } ?: block.right
  return if ((over - block.left) * 3 >= block.right - block.left) block.copy(top = row, pinned = over) else block
}

/** Whether most of the text of [block] is not what it was. */
internal fun isOther(before: List<List<String>>, after: List<List<String>>, block: Shift): Boolean {
  var lines = 0
  var changed = 0
  for (r in block.top until minOf(block.bottom, before.size, after.size)) {
    fun part(of: List<List<String>>) = of[r].let { it.subList(block.left.coerceAtMost(it.size), block.right.coerceAtMost(it.size)) }.joinToString("").trimEnd()
    val old = part(before)
    val new = part(after)
    if (old.isEmpty() && new.isEmpty()) continue
    lines++
    if (old != new) changed++
  }
  return changed * 2 > lines
}

/** The columns between the borders tmux draws at the sides of a pane. */
private fun paneAround(cells: List<List<String>>, row: Int, col: Int): Pair<Int, Int> {
  fun isBorder(c: Int): Boolean {
    fun line(r: Int) = cells.getOrNull(r)?.getOrNull(c) in BORDERS
    if (!line(row)) return false
    var length = 1
    var r = row - 1
    while (line(r)) { length++; r-- }
    r = row + 1
    while (line(r)) { length++; r++ }
    return length >= minOf(MIN_BORDER, cells.size)
  }
  val width = cells[row].size
  val left = (minOf(col, width) - 1 downTo 0).firstOrNull(::isBorder)?.plus(1) ?: 0
  val right = (col + 1 until width).firstOrNull(::isBorder) ?: width
  return left to maxOf(right, left)
}

private val BORDERS = setOf("│", "┃", "║", "├", "┤", "┼")
private const val MIN_BORDER = 8
private const val MIN_MOVED = 3
private const val MAX_CHANGED = 2
