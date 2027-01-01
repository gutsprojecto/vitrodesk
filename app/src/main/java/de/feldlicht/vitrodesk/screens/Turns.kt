package de.feldlicht.vitrodesk.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import de.feldlicht.vitrodesk.Sessions
import de.feldlicht.vitrodesk.SideBySide
import de.feldlicht.vitrodesk.Tab

/** How a terminal comes in or goes out. */
enum class Way {
  /** Out of the press that opened it. */
  GROW,
  /** Up or down, as the tabs lie in the dock. */
  SLIDE,
  /** From the side, as half of a split view. */
  SIDE,
  FADE,
  /** Back to its letters in the dock, when it is closed. */
  SHRINK,
  /** Nothing: another one comes or goes over it. */
  STAY,
}

/** [to] is 1 for from below or the right, -1 for from above or the left. */
data class Move(val way: Way, val to: Int = 1)

/** What the turns need to know of a tab. */
data class Seen(val id: String, val fresh: Boolean)

/** Which terminals come and go, and how, when others are looked at. [tabs] are all that are open, in order. */
internal fun movesFor(
  before: Set<String>, now: Set<String>, activeBefore: String?, active: String?, pairBefore: SideBySide?, pair: SideBySide?, tabs: List<Seen>, visible: Boolean,
): Map<String, Move> {
  val order = tabs.map { it.id }
  val closed = before.filter { it !in order }
  val down = order.indexOf(active) >= order.indexOf(activeBefore)
  val moves = HashMap<String, Move>()
  for (id in now - before) moves[id] = when {
    pair != null && id in pair && pairBefore == null && before.any { it in pair } -> Move(Way.SIDE, if (id == pair.left) -1 else 1)
    tabs.any { it.id == id && it.fresh } -> Move(Way.GROW)
    closed.isNotEmpty() -> Move(Way.STAY)
    before.isEmpty() -> Move(Way.FADE)
    else -> Move(Way.SLIDE, if (down) 1 else -1)
  }
  for (id in before - now) moves[id] = when {
    id in closed -> Move(Way.SHRINK)
    !visible || now.isEmpty() -> Move(Way.FADE)
    pairBefore != null && pair == null && now.any { it in pairBefore } -> Move(Way.SIDE, if (id == pairBefore.left) -1 else 1)
    else -> Move(Way.STAY, if (down) 1 else -1)
  }
  return moves
}

/** One change of what is looked at, while it runs. */
internal class Turn(val moves: Map<String, Move>, val leaving: Set<String>, val from: Offset?, val spots: Map<String, Offset>) {
  val progress = Animatable(if (moves.isEmpty()) 1f else 0f)
  var done by mutableStateOf(moves.isEmpty())
  /** The text goes along when it slides, inside a frame that stands still. */
  val slides = moves.values.any { it.way == Way.SLIDE }
}

/** Remembers what was looked at, to see what comes and goes. */
internal class Turns {
  private var shown: Set<String>? = null
  private var active: String? = null
  private var pair: SideBySide? = null
  private var turn = Turn(emptyMap(), emptySet(), null, emptyMap())
  /** The tabs that were shown last. A closed one is drawn from here until it is gone. */
  var tabs = emptyMap<String, Tab>()
    private set
  val panes = HashMap<String, Pane>()

  fun look(front: List<Tab>, sessions: Sessions, both: SideBySide?, visible: Boolean, press: Offset?, letters: Map<String, Offset>): Turn {
    val now = front.mapTo(LinkedHashSet()) { it.id }
    val before = shown
    if (before == now) { active = sessions.activeId; pair = both; return turn }
    // The first look, as after a turn of the screen, is no change.
    if (before == null && now.isEmpty()) { shown = now; return turn }
    val moves = movesFor(before ?: now, now, active, sessions.activeId, pair, both, sessions.tabs.map { Seen(it.id, it.fresh) }, visible)
    turn = Turn(moves, (before.orEmpty() - now), press, letters.toMap())
    tabs = tabs.filterKeys { it in turn.leaving } + front.associateBy { it.id }
    for (tab in front) tab.fresh = false
    shown = now
    active = sessions.activeId
    pair = both
    return turn
  }
}

private val SLIDE_BY = 56.dp

/** The frame of a terminal on its way. [at] is where the frame lies in the window. */
internal fun GraphicsLayerScope.frameOf(move: Move, entering: Boolean, p: Float, at: Offset, spot: Offset?) {
  val here = if (entering) p else 1 - p
  fun towards(point: Offset?) {
    transformOrigin = if (point == null || size.width <= 0 || size.height <= 0) TransformOrigin(0f, .3f)
    else TransformOrigin(((point.x - at.x) / size.width).coerceIn(-.1f, 1.1f), ((point.y - at.y) / size.height).coerceIn(-.1f, 1.1f))
  }
  when (move.way) {
    Way.GROW -> { towards(spot); scaleX = .25f + .75f * here; scaleY = scaleX; alpha = (here * 1.8f).coerceAtMost(1f) }
    Way.SHRINK -> { towards(spot); scaleX = .08f + .92f * here; scaleY = scaleX; alpha = (here * 1.5f).coerceAtMost(1f) }
    Way.SIDE -> { translationX = move.to * size.width * (1 - here); alpha = .3f + .7f * here }
    Way.SLIDE, Way.FADE -> alpha = here
    Way.STAY -> {}
  }
}

/** The text inside that frame. */
internal fun GraphicsLayerScope.textOf(move: Move, entering: Boolean, p: Float) {
  val by: Dp = SLIDE_BY
  translationY = move.to * by.toPx() * if (entering) 1 - p else -p
}
