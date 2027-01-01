package de.feldlicht.vitrodesk.screens

import androidx.compose.foundation.verticalScroll
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import de.feldlicht.vitrodesk.ui.Icons
import de.feldlicht.vitrodesk.ui.LocalSpot
import de.feldlicht.vitrodesk.ui.MenuRow
import de.feldlicht.vitrodesk.ui.Motion
import androidx.compose.foundation.layout.heightIn
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import androidx.compose.ui.unit.Dp
import de.feldlicht.vitrodesk.Sessions
import de.feldlicht.vitrodesk.SideBySide
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.VitroDeskApp
import de.feldlicht.vitrodesk.Tab
import de.feldlicht.vitrodesk.ssh.CannotLogin
import de.feldlicht.vitrodesk.ssh.TerminalSession
import de.feldlicht.vitrodesk.data.Choices
import de.feldlicht.vitrodesk.terminal.TerminalColors
import de.feldlicht.vitrodesk.terminal.TerminalListener
import de.feldlicht.vitrodesk.terminal.TerminalView
import de.feldlicht.vitrodesk.ui.Button
import de.feldlicht.vitrodesk.ui.FloatingWindow
import de.feldlicht.vitrodesk.ui.Kind
import de.feldlicht.vitrodesk.ui.LocalLayer
import de.feldlicht.vitrodesk.ui.LocalLooks
import de.feldlicht.vitrodesk.ui.Night
import de.feldlicht.vitrodesk.ui.Size
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.WindowButtons
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.color
import de.feldlicht.vitrodesk.ui.look
import de.feldlicht.vitrodesk.ui.panel
import de.feldlicht.vitrodesk.ui.press
import de.feldlicht.vitrodesk.ssh.RdpLater
import uniffi.termix_ssh_core.SshException

/** The terminal views on screen and the questions they ask. */
class Stage {
  internal val views = HashMap<String, TerminalView>()
  private val homes = HashMap<String, MutableContextWrapper>()
  internal var activeId: String? = null
  internal val active get() = activeId?.let { views[it] }
  internal var link by mutableStateOf<String?>(null)
  internal var menu by mutableStateOf<TerminalMenu?>(null)
  /** Where the letters of the tabs are in the dock, for a terminal that goes back there. */
  internal val letters = HashMap<String, Offset>()
  internal var paste by mutableStateOf<Triple<TerminalView, Int, String>?>(null)
  internal var modifiers by mutableStateOf("inactive" to "inactive")
  /** The mouse is over a link in a terminal. */
  internal var overLink by mutableStateOf(false)
  internal var shift by mutableStateOf(false)
  internal var extra by mutableStateOf<Extra?>(null)
  internal var finding by mutableStateOf(false)
  /** How many were found, and which of them shows. */
  internal var hits by mutableStateOf(0 to -1)

  /**
   * The view of a tab. It belongs to the app and not to the window: when Android builds the window
   * again, what the terminal showed is still there.
   */
  internal fun view(id: String, context: Context, make: (Context) -> TerminalView): TerminalView {
    val home = homes.getOrPut(id) { MutableContextWrapper(context) }
    home.baseContext = context
    return views.getOrPut(id) { make(home) }.also { (it.parent as? ViewGroup)?.removeView(it) }
  }

  /** The window lets go of a view. */
  internal fun leave(id: String, view: TerminalView, stays: Boolean) {
    (view.parent as? ViewGroup)?.removeView(view)
    if (stays && views[id] === view) homes[id]?.let { it.baseContext = it.applicationContext } else drop(id, view)
  }

  /** Tabs can also be closed while there is no window. */
  internal fun keepOnly(ids: Set<String>) {
    for ((id, view) in views.toMap()) if (id !in ids && view.parent == null) drop(id, view)
  }

  private fun drop(id: String, view: TerminalView) {
    if (views[id] === view) { views.remove(id); homes.remove(id) }
    view.destroy()
  }

  /** The app is locked, or open again. */
  fun hold(locked: Boolean) { for (view in views.values) view.keysAllowed = !locked }

  fun find() { if (active != null) finding = true }
  fun endFind() { finding = false; active?.clearSearch() }

  /** Only web addresses: anything else could start other apps. */
  internal fun openLink(url: String) { if (WEB.matches(url.trim())) link = url.trim() }

  /** With [realKeys] the terminal goes on listening to them when the keyboard on screen is gone. */
  fun toggleKeyboard(up: Boolean, realKeys: Boolean) {
    val view = active ?: return
    if (!up) view.focusTerminal() else { view.blurTerminal(); if (realKeys) view.takeKeys() }
  }

  @Composable
  fun Windows(app: VitroDeskApp) {
    val context = LocalContext.current
    extra?.let { ExtraWindow(app, it) { extra = null } }
    app.sessions.active?.let { tab -> tab.session?.choice?.let { TmuxChoice(tab, it) } }
    menu?.let { m ->
      val close = { menu = null }
      FloatingWindow(null, close, width = 220.dp) {
        m.link?.let { MenuRow(Icons.Outside, stringResource(R.string.link_open)) { close(); openLink(it) } }
        if (m.selected) MenuRow(Icons.Copy, stringResource(R.string.copy)) { close(); m.view.copySelection() }
        MenuRow(Icons.Paste, stringResource(R.string.paste)) { close(); m.view.pasteClipboard() }
        MenuRow(Icons.CheckBox, stringResource(R.string.select_all)) { close(); m.view.selectAll() }
      }
    }
    link?.let { url ->
      FloatingWindow(stringResource(R.string.link_title), { link = null }, width = 380.dp) {
        Words(url, Modifier.padding(Space.s4), color = look.dim, lines = 6)
        WindowButtons {
          Button(stringResource(R.string.cancel)) { link = null }
          Button(stringResource(R.string.open), kind = Kind.PRIMARY) {
            link = null
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
          }
        }
      }
    }
    paste?.let { (view, id, text) ->
      val answer = { ok: Boolean -> paste = null; view.answerPaste(id, ok) }
      FloatingWindow(stringResource(R.string.paste_title), { answer(false) }, width = 420.dp) {
        // All of it: what does not show could be what matters.
        Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(Space.s4)) { Words(text.take(20_000), color = look.dim, lines = Int.MAX_VALUE) }
        WindowButtons {
          Button(stringResource(R.string.cancel)) { answer(false) }
          Button(stringResource(R.string.paste), kind = Kind.PRIMARY) { answer(true) }
        }
      }
    }
  }
}

/** What the right mouse button asks for in a terminal. */
internal class TerminalMenu(val view: TerminalView, val link: String?, val selected: Boolean)

/** Where a tab lies in the page. Two next to each other have half of it each. */
class Pane(val x: Dp, val width: Dp)

/** The room between two tabs, with the handle that moves it. */
val PANE_GAP = 12.dp

/** The place of a tab. One of a pair keeps its half while others are in front, so nothing draws again. */
fun paneOf(id: String, pair: SideBySide?, share: Float, room: Dp): Pane {
  val left = (room - PANE_GAP) * share
  return if (pair == null || id !in pair) Pane(0.dp, room) else if (id == pair.left) Pane(0.dp, left) else Pane(left + PANE_GAP, room - PANE_GAP - left)
}

/**
 * All terminals, one over the other. Hidden ones keep their size, so coming back to one never
 * makes tmux draw again.
 */
@Composable
fun TerminalStage(app: VitroDeskApp, stage: Stage, visible: Boolean, pair: SideBySide?, pane: (String) -> Pane) {
  val sessions = app.sessions
  val choices = app.settings.now
  val colors = LocalLooks.current.terminal(look, choices)
  val terminals = sessions.tabs.filter { it.session != null }
  val front = visible && sessions.active?.session != null
  stage.activeId = sessions.activeId.takeIf { front }
  LaunchedEffect(stage.activeId) { if (stage.finding) stage.endFind() }

  // What comes and goes does so softly. The views keep their size all the while.
  val spot = LocalSpot.current
  val both = pair?.takeIf { sessions.activeId in it }
  val inFront = if (visible) terminals.filter { it.id == sessions.activeId || both?.contains(it.id) == true } else emptyList()
  val turns = remember { Turns() }
  val turn = turns.look(inFront, sessions, both, visible, spot.fresh, stage.letters)
  LaunchedEffect(turn) { if (!turn.done) { turn.progress.animateTo(1f, Motion.normal()); turn.done = true } }
  val leaving = if (turn.done) emptySet() else turn.leaving
  val drawn = terminals + turns.tabs.values.filter { it.id in leaving && it !in terminals }
  if (drawn.isEmpty()) return
  var origin by remember { mutableStateOf(Offset.Zero) }
  Column(Modifier.fillMaxSize().padding(top = Grid.top, end = Space.s2, bottom = Space.s2).imePadding()) {
    Box(Modifier.weight(1f).fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
      for (tab in drawn) key(tab.id) {
        val beside = both != null && tab.id in both
        val front = tab in inFront
        val goes = tab.id in leaving
        val shown = front || goes
        // One that goes stays where it was.
        val place = if (goes) turns.panes[tab.id] ?: pane(tab.id) else pane(tab.id)
        if (front) turns.panes[tab.id] = place
        val move = if (turn.done) null else turn.moves[tab.id]
        val left = with(LocalDensity.current) { place.x.toPx() }
        val shape = RoundedCornerShape(Size.card)
        Box(
          // Hidden ones lie below, or the last of them would catch every finger and the wheel.
          Modifier.zIndex(if (!shown) 0f else if (move == null || move.way == Way.STAY) 1f else if (move.way == Way.SHRINK) 3f else 2f).offset(place.x).width(place.width).fillMaxHeight()
            .then(if (move != null) Modifier.graphicsLayer { frameOf(move, !goes, turn.progress.value, origin + Offset(left, 0f), if (goes) turn.spots[tab.id] else turn.from) } else Modifier)
            // Hidden by the views themselves; the ground must go with them.
            .then(if (shown) Modifier.clip(shape).background(color(colors.background!!)) else Modifier)
            .then(if (front && beside) Modifier.paneOf(tab, sessions) else Modifier),
        ) {
          val slides = move != null && turn.slides
          TerminalTab(app, stage, tab, shown, front && tab.id == sessions.activeId, colors, if (slides) Modifier.graphicsLayer { textOf(move!!, !goes, turn.progress.value) } else Modifier)
          if (front) Night {
            Status(stage, tab)
            if (tab.id == sessions.activeId) Corner(app, stage, tab)
          }
        }
      }
    }
    // Always in the layout while terminals are open: only the switch in the settings changes the size.
    if (choices.keyRow) {
      // Beside files or a desktop it stays below its terminal.
      val half = pair?.takeIf { p -> sessions.activeId in p && terminals.count { it.id in p } == 1 }?.let { p -> pane(terminals.first { it.id in p }.id) }
      Night { Box(if (half != null) Modifier.offset(half.x).width(half.width) else Modifier) { KeyRowBar(stage, app, visible && terminals.any { it.id == sessions.activeId || (half != null && it.id in pair) }) } }
    }
  }
}

/** One of two tabs: a line around the one the keys go to, and any press on the other makes it that one. */
@Composable
fun Modifier.paneOf(tab: Tab, sessions: Sessions): Modifier {
  val active = tab.id == sessions.activeId
  return border(Size.line, if (active) look.accent else Color.Transparent, RoundedCornerShape(Size.card)).pressSelects(tab, sessions)
}

@Composable
fun Modifier.pressSelects(tab: Tab, sessions: Sessions): Modifier {
  val active = tab.id == sessions.activeId
  return pointerInput(tab.id, active) {
    if (!active) awaitPointerEventScope {
      while (true) if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) sessions.select(tab.id)
    }
  }
}

@Composable
private fun TerminalTab(app: VitroDeskApp, stage: Stage, tab: Tab, shown: Boolean, active: Boolean, colors: TerminalColors, modifier: Modifier) {
  val session = tab.session ?: return
  // The text comes in once the connection is there.
  val state by session.state.collectAsState()
  var ready by remember { mutableStateOf(false) }
  if (!ready && state != TerminalSession.State.Connecting && state != TerminalSession.State.Asleep) ready = true
  val text = animateFloatAsState(if (ready) 1f else 0f, Motion.normal(), label = "text")
  val settings = app.settings
  AndroidView(
    factory = { window -> stage.view(tab.id, window) { context ->
      TerminalView(context).also { view ->
        view.listener = object : TerminalListener {
          override fun onResize(cols: Int, rows: Int) = session.resize(cols, rows)
          override fun onLink(url: String, x: Float, y: Float) {
            stage.openLink(url)
          }
          override fun onMenu(link: String?, selected: Boolean) { stage.menu = TerminalMenu(view, link?.takeIf { WEB.matches(it.trim()) }, selected) }
          override fun onPasteRequest(id: Int, text: String) { stage.paste = Triple(view, id, text) }
          override fun onModifiers(ctrl: String, alt: String) { stage.modifiers = ctrl to alt }
          override fun onInput(data: ByteArray) = session.onTyped(data)
          override fun onPromptLine(line: String) = session.onPromptLine(line)
          override fun onSearch(total: Int, index: Int) { stage.hits = total to index }
          override fun onBell() { if (settings.now.bell in BELL_DOT) tab.rang = true }
          override fun onHoverLink(over: Boolean) { stage.overLink = over }
          // Two fingers on the terminal change it too.
          override fun onFontSize(dp: Float) = settings.change { copy(fontSize = dp.coerceIn(Choices.FONT_SIZES)) }
        }
        view.setScrollback(SCROLLBACK)
        view.setPromptWatch(true)
        view.adopt(settings.now)
        view.setPipe(tab.id)
      }
    } },
    onRelease = { view -> stage.leave(tab.id, view, stays = app.sessions.tabs.any { it.id == tab.id }) },
    update = { it.visibility = if (shown) View.VISIBLE else View.INVISIBLE },
    // Set here and not by the view, so a window over the terminal has the plain pointer.
    modifier = modifier.graphicsLayer { alpha = text.value }.fillMaxSize().padding(Space.s2)
      .then(if (shown) Modifier.pointerHoverIcon(if (stage.overLink) PointerIcon.Hand else PointerIcon.Text) else Modifier),
  )
  // Whoever looks at it has seen the dot after a moment.
  if (shown && tab.rang) LaunchedEffect(Unit) { delay(1500); tab.rang = false }
  LaunchedEffect(colors) { stage.views[tab.id]?.setColors(colors) }
  val now = settings.now
  LaunchedEffect(now) { stage.views[tab.id]?.adopt(now) }
  val layer = LocalLayer.current
  val free = shown && active && !layer.open && !stage.finding
  LaunchedEffect(free) { if (free) stage.views[tab.id]?.takeKeys() }
}

/** Every setter ignores what is the same, so this can come as often as it likes. */
private fun TerminalView.adopt(choices: Choices) {
  setFontFamily(choices.font)
  setFontSize(choices.fontSize)
  setLineHeight(choices.lineHeight)
  setCursor(choices.cursor, choices.cursorBlinks)
  setBell(choices.bell, choices.vibrate)
  setMouseClickLinks(choices.clickLinks)
  setProgramClipboard(choices.programsCopy)
  setDoubleTapTab(choices.doubleTapTab)
}

/** What stands over a terminal that is not connected. */
@Composable
private fun Status(stage: Stage, tab: Tab) {
  val session = tab.session ?: return
  val state by session.state.collectAsState()
  val now = when (val s = state) {
    TerminalSession.State.Connected, TerminalSession.State.Asleep -> null
    TerminalSession.State.Connecting -> stringResource(R.string.state_connecting, tab.host.title)
    is TerminalSession.State.Waiting -> stringResource(R.string.state_waiting, s.attempt)
    TerminalSession.State.Ended -> stringResource(R.string.state_ended)
    is TerminalSession.State.Failed -> explain(s.error)
  }
  // Fades out with its last words. A connection that is there at once never shows it.
  var text by remember { mutableStateOf("") }
  if (now != null) text = now
  val there = remember { MutableTransitionState(false) }
  there.targetState = now != null
  AnimatedVisibility(there, enter = fadeIn(tween(Motion.SHORT, delayMillis = 200)), exit = fadeOut(tween(Motion.SHORT))) { Box(Modifier.fillMaxSize(), Alignment.Center) {
    Column(Modifier.widthIn(max = 420.dp).panel(Size.card).padding(Space.s4), Arrangement.spacedBy(Space.s3), Alignment.CenterHorizontally) {
      Words(text, lines = 6)
      if (state is TerminalSession.State.Failed || state == TerminalSession.State.Ended) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s2)) {
          Button(stringResource(R.string.log)) { stage.extra = Extra.Log(tab) }
          Button(stringResource(R.string.reconnect), kind = Kind.PRIMARY) { session.reconnect() }
        }
      }
    }
  } }
}

@Composable
internal fun explain(error: Throwable): String = when (error) {
  is RdpLater -> stringResource(R.string.error_rdp_later)
  is SshException.Connect -> stringResource(R.string.error_connect, error.msg)
  is SshException.HostKeyRejected -> stringResource(R.string.error_key_rejected)
  is SshException.Auth, is SshException.AuthMethodNotAvailable -> stringResource(R.string.error_auth)
  is SshException.AuthCancelled, is SshException.Cancelled -> stringResource(R.string.error_cancelled)
  is SshException.Timeout -> stringResource(R.string.error_timeout)
  is SshException.InvalidKey -> stringResource(R.string.error_bad_key)
  is SshException.Disconnected -> stringResource(R.string.error_lost)
  is CannotLogin -> stringResource(
    when (error.reason) {
      CannotLogin.Reason.SAVED_LOGIN_MISSING -> R.string.error_login_missing
      CannotLogin.Reason.JUMP_HOST_MISSING -> R.string.error_jump_missing
      CannotLogin.Reason.UNSUPPORTED_AUTH -> R.string.error_auth_kind
    },
  )
  else -> error.message ?: error.javaClass.simpleName
}

private val BELL_DOT = setOf("visual", "both")
private const val SCROLLBACK = 10_000
private val WEB = Regex("https?://\\S+", RegexOption.IGNORE_CASE)
