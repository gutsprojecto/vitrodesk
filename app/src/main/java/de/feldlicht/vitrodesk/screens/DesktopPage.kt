package de.feldlicht.vitrodesk.screens

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.Tab
import de.feldlicht.vitrodesk.display.DisplayView
import de.feldlicht.vitrodesk.ssh.DesktopSession
import de.feldlicht.vitrodesk.ssh.KeySyms
import de.feldlicht.vitrodesk.ui.Button
import de.feldlicht.vitrodesk.ui.FloatingWindow
import de.feldlicht.vitrodesk.ui.IconButton
import de.feldlicht.vitrodesk.ui.Icons
import de.feldlicht.vitrodesk.ui.Kind
import de.feldlicht.vitrodesk.ui.LocalLayer
import de.feldlicht.vitrodesk.ui.MenuRow
import de.feldlicht.vitrodesk.ui.Size
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.panel

/** Which part of a desktop shows, and how big. [x] and [y] are its upper left corner, in pixels of the desktop. */
data class Viewport(val view: IntSize, val remote: IntSize, val zoom: Float = 1f, val x: Float = 0f, val y: Float = 0f) {
  /** Pixels here for one there. At a zoom of 1 all of it fits. */
  val scale: Float get() = if (remote.width == 0 || remote.height == 0 || view.width == 0) 1f else minOf(view.width / remote.width.toFloat(), view.height / remote.height.toFloat()) * zoom
  val whole: Boolean get() = zoom <= 1.001f

  /** Never more empty room than there has to be: a side that fits is in the middle. */
  fun kept(): Viewport {
    val z = copy(zoom = zoom.coerceIn(1f, 8f))
    fun along(at: Float, room: Float, size: Int) = if (room >= size) -(room - size) / 2 else at.coerceIn(0f, size - room)
    return z.copy(x = along(z.x, view.width / z.scale, remote.width), y = along(z.y, view.height / z.scale, remote.height))
  }

  fun there(at: Offset) = Offset((x + at.x / scale).coerceIn(0f, maxOf(0f, remote.width - 1f)), (y + at.y / scale).coerceIn(0f, maxOf(0f, remote.height - 1f)))

  /** Zooms so that what is under [from] comes to lie under [to]. */
  fun zoomed(by: Float, from: Offset, to: Offset): Viewport {
    val next = copy(zoom = (zoom * by).coerceIn(1f, 8f))
    return next.copy(x = x + from.x / scale - to.x / next.scale, y = y + from.y / scale - to.y / next.scale).kept()
  }

  fun moved(by: Offset) = copy(x = x - by.x / scale, y = y - by.y / scale).kept()
}

private const val LEFT = 1
private const val MIDDLE = 2
private const val RIGHT = 4
private const val WHEEL_UP = 8
private const val WHEEL_DOWN = 16

@Composable
fun DesktopPage(tab: Tab, active: Boolean, mayCopy: Boolean) {
  val desktop = tab.desktop ?: return
  val context = LocalContext.current
  val density = LocalDensity.current.density
  val keyboard = LocalSoftwareKeyboardController.current
  val focus = remember { FocusRequester() }
  val typing = remember { FocusRequester() }
  var port by remember { mutableStateOf(Viewport(IntSize.Zero, desktop.size)) }
  var keysMenu by remember { mutableStateOf(false) }
  LaunchedEffect(desktop.size) { port = Viewport(port.view, desktop.size).kept() }
  val copied = desktop.clipboard
  // Copied there is copied here, once.
  LaunchedEffect(copied) { if (copied != null) { if (mayCopy) context.copyText(copied); desktop.clipboard = null } }
  val layer = LocalLayer.current
  val free = active && !layer.open
  LaunchedEffect(free) { if (free) focus.requestFocus() }

  PageFrame(
    tab.title,
    bar = {
      IconButton(Icons.Keyboard, stringResource(R.string.tool_keyboard)) { typing.requestFocus(); keyboard?.show() }
      IconButton(Icons.Paste, stringResource(R.string.desktop_paste)) { context.clipText()?.let { desktop.copyThere(it); desktop.type(it) } }
      IconButton(Icons.More, stringResource(R.string.desktop_keys)) { keysMenu = true }
    },
  ) {
    val pressed = remember { HashMap<Int, Int>() }
    Box(
      Modifier.fillMaxSize().padding(bottom = Space.s2).clip(RoundedCornerShape(Size.card)).background(Color.Black)
        .onPreviewKeyEvent { e -> desktop.hardKey(e.nativeKeyEvent, pressed) }
        .focusRequester(focus).focusable()
        .onSizeChanged { port = port.copy(view = it).kept() }
        .pointerInput(desktop) { desktopTouch({ port }, { port = it }, { at, buttons -> desktop.pointer(at.x.toInt(), at.y.toInt(), buttons) }) { focus.requestFocus() } },
    ) {
      AndroidView(
        factory = { DisplayView(it).apply { isFocusable = false; isFocusableInTouchMode = false; setFrameId(desktop.frameId) } },
        update = { it.setPlacement(port.scale / density, port.x, port.y) },
        onRelease = { it.destroy() },
        modifier = Modifier.fillMaxSize(),
      )
      SoftKeys(desktop, Modifier.focusRequester(typing))
      when (val s = desktop.state) {
        DesktopSession.State.Connected -> {}
        else -> Column(Modifier.align(Alignment.Center).widthIn(max = 420.dp).panel(Size.card).padding(Space.s4), Arrangement.spacedBy(Space.s3), Alignment.CenterHorizontally) {
          Words(if (s is DesktopSession.State.Failed) explain(s.error) else stringResource(R.string.state_connecting, tab.host.title), lines = 6)
          if (s is DesktopSession.State.Failed) Button(stringResource(R.string.reconnect), kind = Kind.PRIMARY) { desktop.reconnect() }
        }
      }
    }
  }
  if (keysMenu) FloatingWindow(stringResource(R.string.desktop_keys), { keysMenu = false }, width = 260.dp) {
    val keys = listOf(
      "Ctrl + Alt + Del" to intArrayOf(KeySyms.CTRL, KeySyms.ALT, KeySyms.DELETE), "Super" to intArrayOf(KeySyms.META), "Alt + Tab" to intArrayOf(KeySyms.ALT, KeySyms.TAB),
      "Alt + F4" to intArrayOf(KeySyms.ALT, 0xffc1), "Esc" to intArrayOf(KeySyms.ESCAPE), "Tab" to intArrayOf(KeySyms.TAB), "Ctrl + C" to intArrayOf(KeySyms.CTRL, 'c'.code),
    )
    for ((name, syms) in keys) MenuRow(Icons.Keyboard, name) { keysMenu = false; desktop.keys(*syms) }
    MenuRow(Icons.Sync, stringResource(R.string.reconnect)) { keysMenu = false; desktop.reconnect() }
  }
}

/** Sends a key of a real keyboard. Those that belong to the device stay here. */
private fun DesktopSession.hardKey(e: KeyEvent, pressed: HashMap<Int, Int>): Boolean {
  if (e.keyCode == KeyEvent.KEYCODE_BACK || e.keyCode == KeyEvent.KEYCODE_UNKNOWN || KeyEvent.isMediaSessionKey(e.keyCode) || e.keyCode in KeyEvent.KEYCODE_VOLUME_UP..KeyEvent.KEYCODE_VOLUME_DOWN) return false
  if (e.action == KeyEvent.ACTION_UP) {
    // What went down goes up, whatever Shift does by now.
    key(pressed.remove(e.keyCode) ?: return false, false)
    return true
  }
  if (e.action != KeyEvent.ACTION_DOWN) return false
  val sym = KeySyms.of(KeyEvent.keyCodeToString(e.keyCode).removePrefix("KEYCODE_"), e.getUnicodeChar(e.metaState and KeyEvent.META_CTRL_MASK.inv())) ?: return false
  pressed[e.keyCode] = sym
  key(sym, true)
  return true
}

/** Takes what the keyboard on screen types. It always holds one letter, so deleting can be told, too. */
@Composable
private fun SoftKeys(desktop: DesktopSession, modifier: Modifier) {
  val rest = TextFieldValue("x", TextRange(1))
  var held by remember { mutableStateOf(rest) }
  BasicTextField(
    held,
    { next ->
      if (next.text.isEmpty()) desktop.keys(KeySyms.BACKSPACE)
      else if (next.text.startsWith("x") && next.text.length > 1) desktop.type(next.text.drop(1))
      held = if (next.text == "x") next else rest
    },
    modifier.size(1.dp).alpha(0f),
    // A password field gets letters one by one, without guesses that change them later.
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
  )
}

/**
 * Tap clicks, a long press is the other button, a drag holds the first one. Two fingers zoom,
 * then move what shows, or turn the wheel while all of it shows; a tap of two is the other
 * button, of three the middle one. A mouse is a mouse.
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.desktopTouch(port: () -> Viewport, show: (Viewport) -> Unit, send: (Offset, Int) -> Unit, onPress: () -> Unit) {
  val slop = viewConfiguration.touchSlop
  val notch = 40 * density
  awaitPointerEventScope {
    while (true) {
      val event = awaitPointerEvent()
      val first = event.changes.first()
      if (first.type == PointerType.Mouse) { mouse(event, port(), send, onPress); continue }
      if (event.type != PointerEventType.Press) continue
      onPress()
      touch(first.position, slop, notch, port, show, send)
    }
  }
}

private fun mouse(event: PointerEvent, port: Viewport, send: (Offset, Int) -> Unit, onPress: () -> Unit) {
  val change = event.changes.first()
  val at = port.there(change.position)
  val held = (if (event.buttons.isPrimaryPressed) LEFT else 0) or (if (event.buttons.isTertiaryPressed) MIDDLE else 0) or (if (event.buttons.isSecondaryPressed) RIGHT else 0)
  if (event.type == PointerEventType.Press) onPress()
  if (event.type == PointerEventType.Scroll) {
    val wheel = if (change.scrollDelta.y > 0) WHEEL_DOWN else WHEEL_UP
    if (change.scrollDelta.y != 0f) { send(at, held or wheel); send(at, held) }
  } else send(at, held)
  event.changes.forEach { it.consume() }
}

private suspend fun AwaitPointerEventScope.touch(start: Offset, slop: Float, notch: Float, port: () -> Viewport, show: (Viewport) -> Unit, send: (Offset, Int) -> Unit) {
  fun click(at: Offset, button: Int) { val r = port().there(at); send(r, 0); send(r, button); send(r, 0) }
  var fingers = 1
  var dragging = false
  var moved = false
  var last = start
  var middle = Offset.Zero
  var apart = 0f
  var zooming = false
  var wheel = 0f
  try {
    while (true) {
      val event = if (fingers == 1 && !moved) withTimeoutOrNull(500) { awaitPointerEvent() } else awaitPointerEvent()
      if (event == null) {
        // Held still: the other button. The rest of this touch does nothing.
        click(start, RIGHT)
        do { val e = awaitPointerEvent(); e.changes.forEach { it.consume() } } while (e.changes.any { it.pressed })
        return
      }
      val down = event.changes.filter { it.pressed }
      event.changes.forEach { it.consume() }
      if (down.isEmpty()) {
        if (!moved && !zooming) click(if (fingers == 1) start else middle, when (fingers) { 1 -> LEFT; 2 -> RIGHT; else -> MIDDLE })
        return
      }
      if (down.size > fingers) {
        if (dragging) { send(port().there(last), 0); dragging = false }
        fingers = down.size
        if (fingers == 2) { middle = (down[0].position + down[1].position) / 2f; apart = (down[0].position - down[1].position).getDistance() }
        continue
      }
      if (fingers == 1) {
        val at = down[0].position
        if (!moved && (at - start).getDistance() <= slop) continue
        if (!moved) { moved = true; dragging = true; send(port().there(start), 0); send(port().there(start), LEFT) }
        last = at
        send(port().there(at), LEFT)
      } else if (fingers == 2 && down.size == 2) {
        val to = (down[0].position + down[1].position) / 2f
        val now = (down[0].position - down[1].position).getDistance()
        if (!zooming && kotlin.math.abs(now - apart) > slop * 1.5f) zooming = true
        if (zooming) { show(port().zoomed(now / apart, middle, to)); apart = now; middle = to; continue }
        if (!moved && (to - middle).getDistance() <= slop) continue
        moved = true
        if (port().whole) {
          wheel += to.y - middle.y
          while (kotlin.math.abs(wheel) >= notch) {
            val r = port().there(to)
            send(r, if (wheel > 0) WHEEL_UP else WHEEL_DOWN); send(r, 0)
            wheel -= if (wheel > 0) notch else -notch
          }
        } else show(port().moved(to - middle))
        middle = to
      }
    }
  } finally {
    if (dragging) send(port().there(last), 0)
  }
}
