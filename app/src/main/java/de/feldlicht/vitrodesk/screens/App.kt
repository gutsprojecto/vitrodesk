package de.feldlicht.vitrodesk.screens

import de.feldlicht.vitrodesk.ui.Notice
import de.feldlicht.vitrodesk.files.Done
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import android.view.inputmethod.InputMethodManager
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.ViewCompat
import androidx.compose.ui.res.pluralStringResource
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import de.feldlicht.vitrodesk.ui.Line
import de.feldlicht.vitrodesk.ui.Space
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.VitroDeskApp
import de.feldlicht.vitrodesk.Tab
import de.feldlicht.vitrodesk.data.HostDraft
import de.feldlicht.vitrodesk.ui.Backdrop
import de.feldlicht.vitrodesk.ui.FloatingWindow
import de.feldlicht.vitrodesk.ui.Icons
import de.feldlicht.vitrodesk.ui.Layer
import de.feldlicht.vitrodesk.ui.LocalLayer
import de.feldlicht.vitrodesk.ui.LocalSpot
import de.feldlicht.vitrodesk.ui.MenuRow
import de.feldlicht.vitrodesk.ui.Motion
import de.feldlicht.vitrodesk.ui.appears
import de.feldlicht.vitrodesk.ui.seenThrough
import de.feldlicht.vitrodesk.ui.Spot
import de.feldlicht.vitrodesk.ui.look
import de.feldlicht.vitrodesk.ui.watchPresses

enum class Page(val icon: ImageVector, val label: Int) {
  HOME(Icons.Home, R.string.page_home),
  HOSTS(Icons.Server, R.string.page_hosts),
  TOOLS(Icons.Tools, R.string.page_tools),
  SETTINGS(Icons.Gear, R.string.page_settings),
  SESSIONS(Icons.Terminal, R.string.page_sessions),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun App(app: VitroDeskApp) {
  val spot = remember { Spot() }
  val layer = remember { Layer { app.lock.locked } }
  val sessions = app.sessions
  var page by rememberSaveable { mutableStateOf(Page.HOME) }
  var open by rememberSaveable { mutableStateOf(false) }
  val choices = app.settings.now
  var menuFor by remember { mutableStateOf<Tab?>(null) }
  var renaming by remember { mutableStateOf<Tab?>(null) }
  var saving by remember { mutableStateOf<Tab?>(null) }
  val progress = animateFloatAsState(if (open) 1f else 0f, Motion.normal(), label = "dock")
  var splitting by remember { mutableStateOf<Tab?>(null) }
  val stage = app.stage
  val scope = rememberCoroutineScope()

  // The signs of the system bars follow the design, not only the device.
  val view = LocalView.current
  val dark = look.dark
  SideEffect {
    val window = view.context.findActivity()?.window ?: return@SideEffect
    WindowCompat.getInsetsController(window, view).apply { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
    view.keepScreenOn = choices.screenOn && sessions.tabs.isNotEmpty()
  }

  // Without it the notification that keeps sessions alive can't be seen.
  val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
  LaunchedEffect(sessions.tabs.isEmpty()) {
    if (sessions.tabs.isNotEmpty() && Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
  }

  // Opening a tab from anywhere, or a shortcut, brings the terminals to the front.
  LaunchedEffect(sessions.activeId, sessions.asked) { page = if (sessions.activeId != null) Page.SESSIONS else if (page == Page.SESSIONS) Page.HOSTS else page }
  // The shortcut for a new tab leads to the servers.
  LaunchedEffect(app.newTabAsked) { if (app.newTabAsked > 0) { page = Page.HOSTS; open = false } }
  BackHandler(open) { open = false }
  BackHandler(!open && page != Page.HOME && page != Page.SESSIONS) { page = Page.HOME }

  CompositionLocalProvider(LocalSpot provides spot, LocalLayer provides layer) {
    Box(Modifier.fillMaxSize().watchPresses(spot)) {
      Backdrop(Modifier.seenThrough(layer)) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
          // Only moved, never made narrower, so tmux does not draw again.
          Box(Modifier.fillMaxSize().graphicsLayer { translationX = progress.value * DockSize.slide.toPx() }.padding(start = DockSize.room)) {
            Panes(app, stage, visible = page == Page.SESSIONS)
            Crossfade(page, animationSpec = Motion.short(), label = "page") { at -> when (at) {
              Page.HOME -> HomePage(app, onHosts = { page = Page.HOSTS })
              Page.HOSTS -> HostsPage(app)
              Page.TOOLS -> ToolsPage(app)
              Page.SETTINGS -> SettingsPage(app)
              Page.SESSIONS -> {}
            } }
            if (open) CloseCatcher { open = false }
          }
          val keyboard = WindowInsets.isImeVisible
          val onTerminal = page == Page.SESSIONS && sessions.active?.session != null
          val realKeys = LocalConfiguration.current.run { this.keyboard == Configuration.KEYBOARD_QWERTY && hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES }
          Box(Modifier.align(Alignment.TopStart).padding(start = DockSize.gap, top = Grid.first, bottom = Grid.top)) {
            Dock(
              progress = { progress.value },
              page = page,
              tabs = sessions.tabs,
              activeId = sessions.activeId,
              tools = listOf(
                DockTool(Icons.Keyboard, stringResource(R.string.tool_keyboard), keyboard, onTerminal) {
                  stage.toggleKeyboard(keyboard, realKeys)
                  if (!keyboard && realKeys) scope.launch {
                    // Android can keep it away while real keys are there. Its own window has the switch for that.
                    delay(500)
                    if (ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == false) view.context.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
                  }
                },
              ),
              onToggle = { open = !open },
              onPage = { page = it; open = false },
              onTab = { sessions.select(it.id); page = Page.SESSIONS; open = false },
              onTabMenu = { menuFor = it },
              onTabClose = { sessions.close(it.id) },
              onFiles = { sessions.openFiles(it.host); page = Page.SESSIONS; open = false },
              onLetters = { id, at -> stage.letters[id] = at },
              onAdd = { page = Page.HOSTS; open = false },
            )
          }
        }
      }
      menuFor?.let { tab ->
        FloatingWindow(tab.title, { menuFor = null }, width = 280.dp) {
          fun extra(what: (Tab) -> Extra) { menuFor = null; sessions.select(tab.id); stage.extra = what(tab) }
          tab.session?.let { s ->
            MenuRow(Icons.Search, stringResource(R.string.find)) { menuFor = null; sessions.select(tab.id); stage.finding = true }
            MenuRow(Icons.History, stringResource(R.string.history)) { extra(Extra::History) }
            MenuRow(Icons.Code, stringResource(R.string.snippets)) { extra(Extra::Snippets) }
            if (!s.telnet) MenuRow(Icons.Stack, stringResource(R.string.tmux_windows)) { extra(Extra::Windows) }
            MenuRow(Icons.Log, stringResource(R.string.log)) { extra(Extra::Log) }
            Line()
          }
          val pair = sessions.pair
          if (pair != null && tab.id in pair) {
            MenuRow(Icons.Swap, stringResource(R.string.split_swap)) { menuFor = null; sessions.swap() }
            MenuRow(Icons.Columns, stringResource(R.string.split_end)) { menuFor = null; sessions.alone() }
          } else MenuRow(Icons.Columns, stringResource(R.string.split)) { menuFor = null; splitting = tab }
          if (sessions.canMove(tab, -1)) MenuRow(Icons.ArrowUp, stringResource(R.string.host_up)) { sessions.move(tab, -1) }
          if (sessions.canMove(tab, 1)) MenuRow(Icons.ArrowDown, stringResource(R.string.move_down)) { sessions.move(tab, 1) }
          Line()
          if (tab.files == null) MenuRow(Icons.Duplicate, stringResource(R.string.tab_again)) { menuFor = null; sessions.again(tab) }
          tab.session?.let { s -> MenuRow(Icons.Sync, stringResource(R.string.reconnect)) { menuFor = null; s.reconnect() } }
          tab.desktop?.let { s -> MenuRow(Icons.Sync, stringResource(R.string.reconnect)) { menuFor = null; s.reconnect() } }
          MenuRow(Icons.Pencil, stringResource(R.string.files_rename)) { menuFor = null; renaming = tab }
          if (tab.unsaved) MenuRow(Icons.Server, stringResource(R.string.host_save)) { menuFor = null; saving = tab }
          MenuRow(Icons.X, stringResource(R.string.close), danger = true) { menuFor = null; sessions.close(tab.id) }
        }
      }
      splitting?.let { tab ->
        FloatingWindow(stringResource(R.string.split_with), { splitting = null }) {
          for (other in sessions.tabs) if (other.id != tab.id) MenuRow(
            if (other.files != null) Icons.Folder else if (other.desktop != null) Icons.Desktop else Icons.Terminal, if (other.files != null) stringResource(R.string.files_of, other.title) else other.title,
          ) { splitting = null; sessions.select(tab.id); sessions.beside(other.id) }
          if (tab.session?.telnet == false && sessions.tabs.none { it.files != null && it.isOf(tab.host) }) MenuRow(Icons.Folder, stringResource(R.string.files_of, tab.host.title)) {
            splitting = null
            val files = sessions.openFiles(tab.host)
            sessions.select(tab.id)
            sessions.beside(files.id)
          }
          if (tab.session != null) MenuRow(Icons.Plus, stringResource(R.string.tab_again)) {
            splitting = null
            val next = sessions.again(tab)
            sessions.select(tab.id)
            sessions.beside(next.id)
          }
        }
      }
      renaming?.let { tab ->
        NameWindow(
          stringResource(R.string.files_rename), tab.title, stringResource(R.string.save), { renaming = null }, valid = { it.isNotBlank() },
        ) { name ->
          renaming = null
          tab.title = name.trim()
        }
      }
      saving?.let { tab ->
        HostForm(app, null, HostDraft.of(tab.host), onSaved = { for (t in sessions.tabs) if (t.isOf(tab.host)) t.unsaved = false }) { saving = null }
      }
      if (app.palette) Palette(app, onPage = { page = it; open = false }) { app.palette = false }
      stage.Windows(app)
      if (!app.lock.locked) AskedWindows(app)
      val waiting by app.prompts.waiting.collectAsState()
      waiting.firstOrNull()?.let { PromptWindow(it) }
      layer.Windows()
      app.done?.let { done -> key(done) { Notice(doneText(done), layer) { if (app.done === done) app.done = null } } }
    }
  }
}

@Composable
private fun doneText(done: Done): String = done.name?.let { stringResource(if (done.up) R.string.files_up_done else R.string.files_down_done, it) }
  ?: pluralStringResource(if (done.up) R.plurals.files_up_done_all else R.plurals.files_down_done_all, done.count, done.count)

internal tailrec fun Context.findActivity(): Activity? = this as? Activity ?: (this as? ContextWrapper)?.baseContext?.findActivity()

/** The open tabs: one, or two next to each other with a handle between them. */
@Composable
private fun Panes(app: VitroDeskApp, stage: Stage, visible: Boolean) = BoxWithConstraints(Modifier.fillMaxSize()) {
  val sessions = app.sessions
  // The free edge at the right is not theirs.
  val room = maxWidth - Space.s2
  val pair = sessions.pair?.takeIf { room >= SPLIT_ROOM }
  val share = app.settings.now.splitShare.coerceIn(.2f, .8f)
  TerminalStage(app, stage, visible, pair) { paneOf(it, pair, share, room) }
  if (!visible) return@BoxWithConstraints
  val both = pair?.takeIf { sessions.activeId in it }
  for (tab in sessions.tabs) if (tab.session == null && (tab.id == sessions.activeId || both?.contains(tab.id) == true)) key(tab.id) {
    val pane = paneOf(tab.id, pair, share, room)
    val active = tab.id == sessions.activeId
    Box(Modifier.offset(pane.x).width(pane.width + Space.s2).fillMaxHeight().then(if (both != null) Modifier.pressSelects(tab, sessions) else Modifier).appears(if (both != null) 64.dp else null)) {
      tab.files?.let { FilesPage(it, app.settings, active) }
      if (tab.desktop != null) DesktopPage(tab, active, app.settings.now.programsCopy)
    }
  }
  if (both != null) {
    // Only a line moves with the finger. The terminals change once, when it is let go.
    var by by remember { mutableStateOf<Float?>(null) }
    val left = paneOf(both.left, both, share, room).width
    val px = LocalDensity.current
    fun shareAt(by: Float) = ((left + with(px) { by.toDp() }) / (room - PANE_GAP)).coerceIn(.2f, .8f)
    val handle = by?.let { paneOf(both.left, both, shareAt(it), room).width } ?: left
    Box(
      Modifier.offset(handle).width(PANE_GAP).fillMaxHeight().pointerInput(both, share, room) {
        detectHorizontalDragGestures(
          onDragStart = { by = 0f }, onDragCancel = { by = null },
          onDragEnd = { by?.let { b -> app.settings.change { copy(splitShare = shareAt(b)) } }; by = null },
        ) { _, d -> by = (by ?: 0f) + d }
      },
      Alignment.Center,
    ) { Box(Modifier.width(4.dp).height(if (by == null) 48.dp else 160.dp).clip(CircleShape).background(look.fg.copy(alpha = if (by == null) .35f else .8f))) }
  }
}

private val SPLIT_ROOM = 600.dp

/** Lies over the page while the dock is open: the first press anywhere closes it. */
@Composable
private fun BoxScope.CloseCatcher(onClose: () -> Unit) = Box(
  Modifier.matchParentSize().pointerInput(Unit) {
    awaitEachGesture { awaitFirstDown().consume(); onClose() }
  },
)
