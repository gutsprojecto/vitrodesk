package de.feldlicht.vitrodesk.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import de.feldlicht.vitrodesk.ssh.TerminalSession
import de.feldlicht.vitrodesk.ui.Motion
import de.feldlicht.vitrodesk.ui.appears
import de.feldlicht.vitrodesk.ui.glides
import de.feldlicht.vitrodesk.ui.rememberTurning
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.Tab
import de.feldlicht.vitrodesk.lettersForTabs
import de.feldlicht.vitrodesk.ui.Glyph
import de.feldlicht.vitrodesk.ui.Icons
import de.feldlicht.vitrodesk.ui.Line
import de.feldlicht.vitrodesk.ui.Size
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.Type
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.glass
import de.feldlicht.vitrodesk.ui.look
import de.feldlicht.vitrodesk.ui.onRightClick
import de.feldlicht.vitrodesk.ui.press

object DockSize {
  val gap = 8.dp
  val closed = 44.dp
  val open = 168.dp
  val pad = 4.dp
  val row = 36.dp
  /** The files of a server, below its letters. */
  val small = 28.dp
  /** What every page leaves free at the left. It never changes. */
  val room = gap + closed + gap
  /** How far the page moves when the dock opens. */
  val slide = open - closed
}

/** A switch at the lower end of the dock. */
class DockTool(val icon: ImageVector, val label: String, val on: Boolean, val enabled: Boolean, val run: () -> Unit)

/**
 * The one bar of the app: pages, open sessions and tools. Everything keeps its place on every
 * page: tools that have nothing to do there are dimmed, not gone. [progress] is 0 closed, 1 open.
 */
@Composable
fun Dock(
  progress: () -> Float,
  page: Page,
  tabs: List<Tab>,
  activeId: String?,
  tools: List<DockTool>,
  onToggle: () -> Unit,
  onPage: (Page) -> Unit,
  onTab: (Tab) -> Unit,
  onTabMenu: (Tab) -> Unit,
  onTabClose: (Tab) -> Unit,
  onFiles: (Tab) -> Unit,
  /** Where the letters of a tab are in the window. */
  onLetters: (String, Offset) -> Unit,
  onAdd: () -> Unit,
) {
  val scope = rememberCoroutineScope()
  val pill = remember { Pill(scope) }
  val lit = look.fg
  // The glass uncovers the names; what is inside is always as wide as when open.
  Box(
    Modifier.layout { measurable, constraints ->
      val width = lerp(DockSize.closed, DockSize.open, progress()).roundToPx()
      val placed = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
      layout(width, placed.height) { placed.place(0, 0) }
    }.glass(DockSize.closed / 2, floating = true).animateContentSize(Motion.normal()),
  ) {
    Column(
      Modifier.wrapContentWidth(Alignment.Start, unbounded = true).requiredWidth(DockSize.open).onPlaced { pill.home = it }.drawBehind { with(pill) { draw(lit, progress()) } }.padding(DockSize.pad),
      Arrangement.spacedBy(2.dp),
    ) {
      val open by remember(progress) { derivedStateOf { progress() > .5f } }
      Entry(if (open) Icons.ChevronLeft else Icons.ChevronRight, null, stringResource(if (open) R.string.dock_close else R.string.dock_open), "", progress, dim = true, onClick = onToggle)
      for (p in Page.entries) if (p != Page.SESSIONS) {
        Entry(p.icon, null, stringResource(p.label), stringResource(p.label), progress, selected = page == p, pill = pill) { onPage(p) }
      }
      Separator(progress)
      Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(2.dp)) {
        val letters = lettersForTabs(tabs)
        val density = LocalDensity.current
        val chosen = if (page == Page.SESSIONS) activeId else null
        val drawn = HashSet<String>()
        for (first in tabs) if (first.id !in drawn) key(first.host.id, first.host.address) {
          val group = tabs.filter { it.isOf(first.host) }
          drawn += group.map { it.id }
          val files = group.find { it.files != null }
          val terminals = group.filter { it.files == null }
          val framed = terminals.isNotEmpty() && first.host.kind == "ssh"
          // One frame around everything of a server: its terminals, and below them its files.
          val line = look.fg.copy(alpha = .28f)
          Column(Modifier.glides().then(if (framed) Modifier.dockWidth(progress).animateContentSize(Motion.normal()).drawBehind { frame(line) } else Modifier)) {
            for (tab in terminals.ifEmpty { group }) key(tab.id) {
              val spoken = if (tab.files != null) stringResource(R.string.files_of, tab.title) else if (tab.rang) stringResource(R.string.tab_rang, tab.title) else tab.title
              Entry(
                if (tab.files != null) Icons.Folder else if (tab.desktop != null) Icons.Desktop else null, letters[tabs.indexOf(tab)], spoken, tab.title, progress,
                Modifier.glides().appears(small = true).onGloballyPositioned { at -> onLetters(tab.id, at.positionInRoot() + with(density) { Offset(DockSize.row.toPx() / 2, DockSize.row.toPx() / 2) }) },
                selected = tab.id == chosen, pill = pill, inFrame = framed, ring = ringOf(tab), rang = tab.rang, onMenu = { onTabMenu(tab) }, onRemove = { onTabClose(tab) },
              ) { onTab(tab) }
            }
            if (framed) Entry(
              Icons.Folder, null, stringResource(R.string.files_of, first.host.title), stringResource(R.string.files), progress, Modifier.glides(),
              pill = pill, selected = files != null && files.id == chosen, dim = files == null, small = true, inFrame = true,
              onMenu = files?.let { { onTabMenu(it) } }, onRemove = files?.let { { onTabClose(it) } },
            ) { onFiles(first) }
          }
        }
      }
      Entry(Icons.Plus, null, stringResource(R.string.dock_add), stringResource(R.string.dock_add), progress, Modifier.glides(), onClick = onAdd)
      if (tools.isNotEmpty()) Separator(progress)
      for (tool in tools) Entry(tool.icon, null, tool.label, tool.label, progress, on = tool.on && tool.enabled, enabled = tool.enabled, onClick = tool.run)
    }
  }
}

/** The lit part of a row is as wide as the glass over it. */
private fun Modifier.dockWidth(progress: () -> Float) = layout { measurable, constraints ->
  val width = lerp(DockSize.row, DockSize.open - DockSize.pad * 2, progress()).roundToPx()
  val placed = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
  layout(width, placed.height) { placed.place(0, 0) }
}

@Composable
private fun Separator(progress: () -> Float) =
  Box(Modifier.dockWidth(progress).padding(horizontal = Space.s2, vertical = Space.s1)) { Line() }

@Composable
private fun Entry(
  icon: ImageVector?,
  letters: String?,
  spoken: String,
  label: String,
  progress: () -> Float,
  modifier: Modifier = Modifier,
  selected: Boolean = false,
  pill: Pill? = null,
  ring: (DrawScope.() -> Unit)? = null,
  on: Boolean = false,
  dim: Boolean = false,
  enabled: Boolean = true,
  small: Boolean = false,
  inFrame: Boolean = false,
  rang: Boolean = false,
  onMenu: (() -> Unit)? = null,
  onRemove: (() -> Unit)? = null,
  onClick: () -> Unit,
) {
  val look = look
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  val open by remember(progress) { derivedStateOf { progress() > .5f } }
  val ink by animateColorAsState((if (selected) look.content else if (dim) look.dim else look.fg).copy(alpha = if (enabled) 1f else .3f), Motion.short(), label = "ink")
  val back = when {
    // The light under it is the pill, which moves from row to row.
    selected -> Color.Transparent
    hovered && enabled -> look.fg.copy(alpha = .10f)
    on -> look.fg.copy(alpha = .14f)
    else -> Color.Transparent
  }
  Box(
    modifier.dockWidth(progress).height(if (small) DockSize.small else DockSize.row)
      .then(if (selected && pill != null) Modifier.onGloballyPositioned { pill.under(label + spoken, it, inFrame) } else Modifier)
      // The bell: a dot on the edge, over the round corner, with a rim so it shows on the lit row, too.
      .drawWithContent {
        drawContent()
        ring?.invoke(this)
        if (rang) {
          val at = Offset((DockSize.row - 6.dp).toPx(), 6.dp.toPx())
          drawCircle(look.content, 6.dp.toPx(), at)
          drawCircle(look.accent, 4.5.dp.toPx(), at)
        }
      }
      .clip(RoundedCornerShape(DockSize.row / 2)).background(back)
      // Nothing here takes focus, or the keyboard would leave the terminal.
      .focusProperties { canFocus = false }
      .hoverable(source)
      .then(if (onMenu != null) Modifier.onRightClick(onMenu) else Modifier)
      .combinedClickable(source, indication = null, enabled = enabled, onLongClick = onMenu, onClick = onClick)
      .semantics { contentDescription = spoken; this.selected = selected },
  ) {
    Row(Modifier.wrapContentWidth(Alignment.Start, unbounded = true).requiredWidth(DockSize.open - DockSize.pad * 2).fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
      Box(Modifier.width(DockSize.row).fillMaxHeight(), Alignment.Center) {
        if (letters != null) Words(letters, if (icon != null) Modifier.padding(bottom = 7.dp) else Modifier, color = ink, strong = true)
        // Files of a server: its letters with a small folder at the corner.
        if (icon != null) Glyph(icon, if (letters != null) Modifier.align(Alignment.BottomEnd).padding(end = 7.dp, bottom = 4.dp) else Modifier, ink, if (letters != null) 9.dp else if (small) 14.dp else Size.icon)
      }
      Row(Modifier.weight(1f).graphicsLayer { alpha = progress() }.padding(start = Space.s1), verticalAlignment = Alignment.CenterVertically) {
        Words(label, Modifier.weight(1f), size = Type.normal, color = ink)
        if (onRemove != null) {
          // Only where it can be seen, or a press on the letters would close the tab.
          Box(
            Modifier.padding(end = Space.s1).width(28.dp).height(28.dp).clip(RoundedCornerShape(Size.control))
              .press(stringResource(R.string.close), enabled = open, onClick = onRemove),
            Alignment.Center,
          ) { Glyph(Icons.X, color = ink, size = 14.dp) }
        }
      }
    }
  }
}

/** The light under the chosen row. It moves there from the last one. */
internal class Pill(private val scope: CoroutineScope) {
  var home: LayoutCoordinates? = null
  private var at by mutableStateOf<Rect?>(null)
  private var row: String? = null
  private val way = Animatable(1f)
  private var top = 0f
  private var height = 0f
  /** How far it stays away from the edge of its row: inside the frame of a server it must not touch the line. */
  private var inset = 0f
  private var insetBefore = 0f

  fun under(row: String, place: LayoutCoordinates, inFrame: Boolean) {
    val inset = if (inFrame) 1f else 0f
    val home = home?.takeIf { it.isAttached } ?: return
    val next = home.localBoundingBoxOf(place)
    val last = at
    if (this.row != null && row != this.row && last != null) {
      val left = 1 - way.value
      top = last.top + top * left - next.top
      height = last.height + height * left - next.height
      insetBefore = this.inset + (insetBefore - this.inset) * left
      scope.launch(start = CoroutineStart.UNDISPATCHED) { way.snapTo(0f); way.animateTo(1f, Motion.normal()) }
    }
    this.row = row
    this.inset = inset
    at = next
  }

  fun DrawScope.draw(color: Color, open: Float) {
    val rect = at ?: return
    val left = 1 - way.value
    // The line of the frame, and as much air again.
    val edge = FRAME.toPx() * 2 * (inset + (insetBefore - inset) * left)
    val high = rect.height + height * left - 2 * edge
    if (high <= 0) return
    val wide = lerp(DockSize.row, DockSize.open - DockSize.pad * 2, open).toPx() - 2 * edge
    val round = CornerRadius(minOf((DockSize.row / 2).toPx() - edge, high / 2))
    drawRoundRect(color, Offset(DockSize.pad.toPx() + edge, rect.top + top * left + edge), androidx.compose.ui.geometry.Size(wide, high), round)
  }
}

/** A line that goes around the letters while the tab connects, and lights up once it is there. */
@Composable
private fun ringOf(tab: Tab): (DrawScope.() -> Unit)? {
  val session = tab.session ?: return null
  val state by session.state.collectAsState()
  val busy = state == TerminalSession.State.Connecting || state is TerminalSession.State.Waiting
  val there = state == TerminalSession.State.Connected
  val light = remember { Animatable(0f) }
  var waited by remember { mutableStateOf(false) }
  LaunchedEffect(busy, there) {
    if (busy) waited = true
    else if (there && waited) { waited = false; light.snapTo(1f); light.animateTo(0f, tween(700)) }
  }
  val angle = if (busy) rememberTurning() else null
  val color = look.accent
  return {
    val line = 2.dp.toPx()
    val side = DockSize.row.toPx() - line
    val size = androidx.compose.ui.geometry.Size(side, side)
    val from = Offset(line / 2, line / 2)
    if (angle != null) drawArc(color, angle() - 90, 100f, false, from, size, style = Stroke(line, cap = StrokeCap.Round))
    if (light.value > 0) drawArc(color.copy(alpha = light.value), 0f, 360f, false, from, size, style = Stroke(line))
  }
}

private val FRAME = 1.dp

/** The line around a server's rows, drawn under them so that the bell's dot lies on top. */
private fun DrawScope.frame(color: Color) {
  val line = FRAME.toPx()
  val round = CornerRadius((DockSize.row / 2).toPx() - line / 2)
  drawRoundRect(color, Offset(line / 2, line / 2), androidx.compose.ui.geometry.Size(size.width - line, size.height - line), round, Stroke(line))
}
