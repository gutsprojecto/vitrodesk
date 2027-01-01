package de.feldlicht.vitrodesk.ui

import kotlinx.coroutines.delay
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxScope
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import android.os.SystemClock
import kotlin.math.roundToInt

/** Where the last press was, so what it opens can open right there. */
class Spot {
  var last: Offset? = null
    set(value) { field = value; at = SystemClock.uptimeMillis() }
  private var at = 0L

  /** The last press, if what happens now can come from it. */
  val fresh get() = last.takeIf { SystemClock.uptimeMillis() - at < 1500 }
}

val LocalSpot = staticCompositionLocalOf { Spot() }

/** The windows that are open, for the root to draw over everything, wherever they were asked for. */
class Layer(private val locked: () -> Boolean = { false }) {
  internal class Entry(val body: @Composable (Entry) -> Unit) {
    /** Asked to go; it is only still seen. */
    var leaving by mutableStateOf(false)
  }

  private val windows = mutableStateListOf<Entry>()

  internal fun add(window: Entry) { windows += window }
  internal fun leave(window: Entry) { window.leaving = true }
  internal fun remove(window: Entry) { windows -= window }
  internal fun isTop(window: Entry) = windows.lastOrNull { !it.leaving } === window

  /** While one is open, or the app is locked, the keyboard belongs to it, never to the terminal behind. */
  val open get() = windows.any { !it.leaving } || locked()

  /** Something is seen over the pages. */
  val seen get() = windows.isNotEmpty() || noticed
  internal var noticed by mutableStateOf(false)

  /** What lies behind the windows, for their glass. */
  val behind = Behind()

  @Composable
  fun Windows() { for (window in windows) key(window) { window.body(window) } }
}

val LocalLayer = staticCompositionLocalOf { Layer() }

/** The first field of a window reports here and gets the keyboard as the window opens. */
internal class FirstField {
  var field: FocusRequester? = null
}

internal val LocalFirstField = staticCompositionLocalOf<FirstField?> { null }

/** Put on the root: hears of every press before anyone else and takes none. */
fun Modifier.watchPresses(spot: Spot): Modifier = pointerInput(spot) {
  awaitPointerEventScope {
    while (true) {
      val event = awaitPointerEvent(PointerEventPass.Initial)
      if (event.type == PointerEventType.Press) event.changes.firstOrNull()?.let { spot.last = it.position }
    }
  }
}

/**
 * The corner of a window opened at [at]: right below the press, on the other side of it near an
 * edge, and always whole inside [area].
 */
internal fun placeAt(at: IntOffset, window: IntSize, area: IntSize, margin: Int): IntOffset {
  fun along(at: Int, size: Int, room: Int): Int {
    val start = if (at + margin + size + margin <= room) at + margin else at - margin - size
    return start.coerceIn(margin, maxOf(margin, room - margin - size))
  }
  return IntOffset(along(at.x, window.width, area.width), along(at.y, window.height, area.height))
}

/** Whether a window belongs to the press that opened it, or stands alone. */
enum class Place { AT_PRESS, CENTER }

/**
 * A window over everything, drawn in the app's own window so the keyboard on screen stays as it is.
 * What is typed goes to it, until it closes.
 * Narrow screens show it at the lower edge, near the thumbs.
 */
@Composable
fun FloatingWindow(
  title: String?,
  onClose: () -> Unit,
  place: Place = Place.AT_PRESS,
  width: Dp = 320.dp,
  closable: Boolean = true,
  content: @Composable ColumnScope.() -> Unit,
) {
  val layer = LocalLayer.current
  val look = LocalLook.current
  val at = LocalSpot.current.let { spot -> remember { spot.fresh } }
  val body by rememberUpdatedState<@Composable (Layer.Entry) -> Unit> { self ->
    CompositionLocalProvider(LocalLook provides look) { Window(title, onClose, place, at, width, closable, layer, self, content) }
  }
  DisposableEffect(layer) {
    val window = Layer.Entry { body(it) }
    layer.add(window)
    onDispose { layer.leave(window) }
  }
}

@Composable
private fun Window(
  title: String?,
  onClose: () -> Unit,
  place: Place,
  at: Offset?,
  width: Dp,
  closable: Boolean,
  layer: Layer,
  entry: Layer.Entry,
  content: @Composable ColumnScope.() -> Unit,
) {
  val leaving = entry.leaving
  BackHandler(!leaving) { if (closable) onClose() }
  // It grows out of the press that opened it, and goes back there.
  val shown = remember { Animatable(0f) }
  LaunchedEffect(leaving) {
    shown.animateTo(if (leaving) 0f else 1f, Motion.short())
    if (leaving) layer.remove(entry)
  }
  val self = remember { FocusRequester() }
  val first = remember { FirstField() }
  LaunchedEffect(Unit) { (first.field ?: self).requestFocus() }
  val dim = if (place == Place.CENTER) Color.Black.copy(alpha = if (look.dark) .45f else .22f) else Color.Transparent
  Box(
    Modifier.fillMaxSize().drawBehind { drawRect(dim, alpha = shown.value) }
      // One that is going takes no more presses, and whatever is under it not yet either.
      .then(if (leaving) Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } } } else Modifier)
      .focusProperties { onExit = { if (layer.isTop(entry)) cancelFocusChange() } }.focusGroup()
      .pointerInput(closable) { detectTapGestures { if (closable) onClose() } }
      .safeDrawingPadding(),
  ) {
    Layout(
      content = {
        Column(
          Modifier.focusRequester(self).focusable().frosted(Size.card, layer.behind).pointerInput(Unit) { detectTapGestures { } }
            .semantics { if (title != null) paneTitle = title },
        ) {
          if (title != null) {
            Row(Modifier.fillMaxWidth().height(Size.touch).padding(horizontal = Space.s4), verticalAlignment = Alignment.CenterVertically) {
              Words(title, Modifier.weight(1f), size = Type.medium, strong = true)
            }
            Line()
          }
          CompositionLocalProvider(LocalFirstField provides first) {
            Column(Modifier.verticalScroll(rememberScrollState()), content = content)
          }
        }
      },
      modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
      val margin = Space.s2.roundToPx()
      val narrow = constraints.maxWidth < 600.dp.roundToPx()
      val room = constraints.maxWidth - 2 * margin
      val wide = if (narrow) room else minOf(width.roundToPx(), room)
      val window = measurables.single().measure(
        constraints.copy(minWidth = wide, maxWidth = wide, minHeight = 0, maxHeight = (constraints.maxHeight - 2 * margin).coerceAtLeast(0)),
      )
      layout(constraints.maxWidth, constraints.maxHeight) {
        val origin = coordinates?.positionInRoot() ?: Offset.Zero
        val area = IntSize(constraints.maxWidth, constraints.maxHeight)
        val corner = when {
          narrow -> IntOffset(margin, area.height - margin - window.height)
          place == Place.CENTER || at == null -> IntOffset((area.width - window.width) / 2, (area.height - window.height) / 2)
          else -> placeAt(
            IntOffset((at.x - origin.x).roundToInt(), (at.y - origin.y).roundToInt()),
            IntSize(window.width, window.height),
            area,
            margin,
          )
        }
        val from = if (at == null || narrow || place == Place.CENTER) TransformOrigin.Center
        else TransformOrigin(
          ((at.x - origin.x - corner.x) / window.width).coerceIn(0f, 1f), ((at.y - origin.y - corner.y) / window.height.coerceAtLeast(1)).coerceIn(0f, 1f),
        )
        window.placeWithLayer(corner) {
          transformOrigin = from
          alpha = shown.value
          scaleX = .86f + .14f * shown.value
          scaleY = scaleX
        }
      }
    }
  }
}

/** Tells at the lower edge that something is done, and goes by itself. It takes no press and moves nothing. */
@Composable
fun BoxScope.Notice(text: String, layer: Layer, onGone: () -> Unit) {
  val shown = remember { Animatable(0f) }
  LaunchedEffect(Unit) {
    shown.animateTo(1f, Motion.short())
    delay(3500)
    shown.animateTo(0f, Motion.short())
    onGone()
  }
  DisposableEffect(layer) { layer.noticed = true; onDispose { layer.noticed = false } }
  Row(
    Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(horizontal = Space.s4).padding(bottom = 72.dp).widthIn(max = 480.dp)
      .graphicsLayer { alpha = shown.value; translationY = 12.dp.toPx() * (1 - shown.value) }
      .frosted(Size.card, layer.behind).height(Size.touch).padding(horizontal = Space.s4).semantics { liveRegion = LiveRegionMode.Polite },
    Arrangement.spacedBy(Space.s3),
    Alignment.CenterVertically,
  ) {
    Glyph(Icons.Check, color = look.accent)
    Words(text)
  }
}

/** The buttons at the lower end of a window. */
@Composable
fun WindowButtons(content: @Composable RowScope.() -> Unit) =
  Row(Modifier.fillMaxWidth().padding(Space.s3), Arrangement.spacedBy(Space.s2, Alignment.End), content = content)

@Composable
fun MenuRow(icon: ImageVector, text: String, danger: Boolean = false, onClick: () -> Unit) {
  val ink = if (danger) look.error else look.fg
  Row(
    Modifier.fillMaxWidth().height(Size.touch).press(onClick = onClick).padding(horizontal = Space.s4),
    Arrangement.spacedBy(Space.s3),
    Alignment.CenterVertically,
  ) {
    Glyph(icon, color = if (danger) ink else look.dim)
    Words(text, color = ink)
  }
}
