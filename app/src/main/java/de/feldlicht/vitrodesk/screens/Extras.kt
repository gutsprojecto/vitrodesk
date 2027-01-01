package de.feldlicht.vitrodesk.screens

import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.delay
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.VitroDeskApp
import de.feldlicht.vitrodesk.Tab
import de.feldlicht.vitrodesk.data.Snippet
import de.feldlicht.vitrodesk.ssh.TerminalSession
import de.feldlicht.vitrodesk.ssh.Tmux
import de.feldlicht.vitrodesk.ui.Button
import de.feldlicht.vitrodesk.ui.Field
import de.feldlicht.vitrodesk.ui.FloatingWindow
import de.feldlicht.vitrodesk.ui.Glyph
import de.feldlicht.vitrodesk.ui.IconButton
import de.feldlicht.vitrodesk.ui.Icons
import de.feldlicht.vitrodesk.ui.Kind
import de.feldlicht.vitrodesk.ui.MenuRow
import de.feldlicht.vitrodesk.ui.Place
import de.feldlicht.vitrodesk.ui.Size
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.Type
import de.feldlicht.vitrodesk.ui.WindowButtons
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.look
import de.feldlicht.vitrodesk.ui.onRightClick
import de.feldlicht.vitrodesk.ui.panel
import de.feldlicht.vitrodesk.ui.press
import kotlinx.coroutines.launch
import java.util.Date

/** What can be opened for a terminal. */
sealed interface Extra {
  val tab: Tab
  data class History(override val tab: Tab) : Extra
  data class Snippets(override val tab: Tab) : Extra
  data class Windows(override val tab: Tab) : Extra
  data class Log(override val tab: Tab) : Extra
}

internal fun Context.copyText(text: String) { getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("VitroDesk", text)) }
internal fun Context.clipText(): String? = getSystemService(ClipboardManager::class.java)?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.ifEmpty { null }

/** The corner of a terminal where the app says something: search, a saved password, commands. It never takes room from it. */
@Composable
internal fun BoxScope.Corner(app: VitroDeskApp, stage: Stage, tab: Tab) {
  val session = tab.session ?: return
  val scope = rememberCoroutineScope()
  Column(Modifier.align(Alignment.TopEnd).padding(Space.s2), Arrangement.spacedBy(Space.s2), Alignment.End) {
    if (stage.finding) FindBar(stage)
    session.fillFor?.let { sudo ->
      Row(Modifier.panel(Size.card).padding(Space.s2), Arrangement.spacedBy(Space.s2), Alignment.CenterVertically) {
        Glyph(Icons.Key, Modifier.padding(start = Space.s2), look.dim)
        Words(stringResource(if (sudo) R.string.fill_sudo else R.string.fill_login), Modifier.widthIn(max = 220.dp), lines = 2)
        if (sudo && tab.host.id > 0) Button(stringResource(R.string.fill_always)) { session.fill(); scope.launch { app.hosts.setPref(tab.host, "passwordFill", "always") } }
        Button(stringResource(R.string.fill_now), kind = Kind.PRIMARY) { session.fill() }
        IconButton(Icons.X, stringResource(R.string.close)) { session.dontFill() }
      }
    }
    if (session.suggested.isNotEmpty() && session.fillFor == null) Column(Modifier.widthIn(max = 420.dp).panel(Size.card)) {
      for (command in session.suggested) Row(
        Modifier.height(36.dp).press { session.take(command) }.padding(horizontal = Space.s3), Arrangement.spacedBy(Space.s2), Alignment.CenterVertically,
      ) {
        Glyph(Icons.History, color = look.dim, size = 12.dp)
        Words(command, size = Type.small)
      }
    }
  }
}

@Composable
private fun FindBar(stage: Stage) {
  var words by remember { mutableStateOf("") }
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { focus.requestFocus() }
  LaunchedEffect(words) {
    // It goes through the whole history, so it waits for a pause in the typing.
    if (words.isNotEmpty()) delay(150)
    stage.active?.run { if (words.isEmpty()) clearSearch() else search(words) }
  }
  Row(Modifier.panel(Size.card).padding(Space.s1), verticalAlignment = Alignment.CenterVertically) {
    Field(
      words, { words = it }, stringResource(R.string.find), Modifier.width(220.dp).focusRequester(focus).onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent e.key == Key.Escape || e.key == Key.Enter
        when (e.key) {
          Key.Escape -> stage.endFind()
          Key.Enter, Key.NumPadEnter -> stage.active?.searchStep(e.isShiftPressed)
          else -> return@onPreviewKeyEvent false
        }
        true
      },
      Icons.Search, onDone = { stage.active?.searchStep(false) },
    )
    val (total, at) = stage.hits
    Box(Modifier.width(72.dp), Alignment.Center) { if (words.isNotEmpty()) Words(if (total == 0) "0" else "${total - at}/$total", color = look.dim, size = Type.small) }
    IconButton(Icons.ChevronUp, stringResource(R.string.find_older)) { stage.active?.searchStep(false) }
    IconButton(Icons.ChevronDown, stringResource(R.string.find_newer)) { stage.active?.searchStep(true) }
    IconButton(Icons.X, stringResource(R.string.close)) { stage.endFind() }
  }
}

@Composable
internal fun ExtraWindow(app: VitroDeskApp, extra: Extra, onClose: () -> Unit) = when (extra) {
  is Extra.History -> HistoryWindow(app, extra.tab, onClose)
  is Extra.Snippets -> SnippetsWindow(app, extra.tab, onClose)
  is Extra.Windows -> TmuxWindow(app, extra.tab, onClose)
  is Extra.Log -> LogWindow(extra.tab, onClose)
}

/** Lists in windows are all as high, so typing into the filter moves nothing. */
private val LIST = 380.dp

@Composable
private fun HistoryWindow(app: VitroDeskApp, tab: Tab, onClose: () -> Unit) {
  var words by remember { mutableStateOf("") }
  var all by remember { mutableStateOf<List<String>?>(null) }
  val scope = rememberCoroutineScope()
  LaunchedEffect(tab) { all = runCatching { app.history.of(tab.host) }.getOrDefault(emptyList()) }
  val shown = remember(all, words) { words.trim().split(' ').filter { it.isNotEmpty() }.let { w -> all.orEmpty().filter { c -> w.all { c.contains(it, ignoreCase = true) } } } }
  FloatingWindow(stringResource(R.string.history), onClose, width = 480.dp) {
    Field(words, { words = it }, stringResource(R.string.filter), Modifier.fillMaxWidth().padding(Space.s3), Icons.Search, onDone = { shown.firstOrNull()?.let { onClose(); tab.session?.send(it) } })
    Box(Modifier.height(LIST).fillMaxWidth()) {
      if (all != null && shown.isEmpty()) Hint(stringResource(if (tab.unsaved) R.string.history_unsaved else if (!app.settings.now.history) R.string.history_off else R.string.history_none))
      LazyColumn {
        items(shown, { it }) { command ->
          Row(Modifier.fillMaxWidth().press { onClose(); tab.session?.send(command) }.padding(start = Space.s4), verticalAlignment = Alignment.CenterVertically) {
            Words(command, Modifier.weight(1f), lines = 2)
            IconButton(Icons.Play, stringResource(R.string.snippet_run)) { onClose(); tab.session?.send(command + "\r") }
            IconButton(Icons.X, stringResource(R.string.delete)) { all = all!! - command; scope.launch { app.history.remove(tab.host, command) } }
          }
        }
      }
    }
  }
}

@Composable
private fun TmuxWindow(app: VitroDeskApp, tab: Tab, onClose: () -> Unit) {
  val session = tab.session ?: return
  var found by remember { mutableStateOf<List<Tmux.Window>?>(null) }
  LaunchedEffect(tab) { found = session.windows() }
  FloatingWindow(stringResource(R.string.tmux_windows), onClose, width = 340.dp) {
    val list = found
    if (list == null) Hint(stringResource(R.string.loading)) else if (list.isEmpty()) Hint(stringResource(R.string.tmux_none))
    val several = list.orEmpty().distinctBy { it.session }.size > 1
    for (w in list.orEmpty()) Row(
      Modifier.fillMaxWidth().height(Size.touch).press { onClose(); app.later { session.exec(Tmux.select(w)) } }.padding(horizontal = Space.s4), Arrangement.spacedBy(Space.s3), Alignment.CenterVertically,
    ) {
      Words("${w.index}", color = look.dim)
      Words(w.name, Modifier.weight(1f), strong = w.active)
      if (several) Words(w.session, color = look.dim, size = Type.small)
      if (w.active) Glyph(Icons.Check, color = look.accent)
    }
    (session.attached?.takeIf { !it.screen }?.name ?: list?.firstOrNull()?.session)?.let { name ->
      MenuRow(Icons.Plus, stringResource(R.string.tmux_new_window)) { onClose(); app.later { session.exec(Tmux.newWindow(name)) } }
    }
  }
}

/** Which of several tmux sessions a tab goes to. */
@Composable
internal fun TmuxChoice(tab: Tab, sessions: List<Tmux.Session>) = FloatingWindow(stringResource(R.string.tmux_open), { tab.session?.choose(null) }, Place.CENTER, 380.dp) {
  for (s in sessions) Row(
    Modifier.fillMaxWidth().height(Size.row).press { tab.session?.choose(s.name) }.padding(horizontal = Space.s4), Arrangement.spacedBy(Space.s3), Alignment.CenterVertically,
  ) {
    Glyph(Icons.Stack, color = look.dim)
    Column(Modifier.weight(1f)) {
      Words(s.name)
      val parts = buildList {
        add(pluralStringResource(R.plurals.tmux_count, s.windows, s.windows))
        if (s.attached > 0) add(stringResource(R.string.tmux_in_use))
        if (System.currentTimeMillis() / 1000 - s.activity in 60..Int.MAX_VALUE.toLong()) add(DateUtils.getRelativeTimeSpanString(s.activity * 1000).toString())
      }
      Words(parts.joinToString(" · "), size = Type.small, color = look.dim)
    }
  }
  ChoiceRow(Icons.Plus, stringResource(R.string.tmux_new_session), stringResource(R.string.tmux_new_session_hint)) { tab.session?.choose("") }
  ChoiceRow(Icons.Terminal, stringResource(R.string.tmux_without), stringResource(R.string.tmux_without_hint)) { tab.session?.choose(null) }
}

@Composable
private fun ChoiceRow(icon: ImageVector, text: String, hint: String, onClick: () -> Unit) = Row(
  Modifier.fillMaxWidth().height(Size.row).press(onClick = onClick).padding(horizontal = Space.s4), Arrangement.spacedBy(Space.s3), Alignment.CenterVertically,
) {
  Glyph(icon, color = look.dim)
  Column(Modifier.weight(1f)) {
    Words(text)
    Words(hint, size = Type.small, color = look.dim)
  }
}

@Composable
internal fun stepText(step: TerminalSession.Step): String = when (val v = step.value) {
  null -> stringResource(step.text, "").trim()
  is Throwable -> stringResource(step.text, explain(v))
  else -> stringResource(step.text, v)
}

@Composable
private fun LogWindow(tab: Tab, onClose: () -> Unit) {
  val session = tab.session ?: return
  val context = LocalContext.current
  val lines = session.log.map { "${DateFormat.format("HH:mm:ss", Date(it.at))}  ${stepText(it)}" to it.bad }
  FloatingWindow(stringResource(R.string.log), onClose, width = 520.dp) {
    Column(Modifier.heightIn(min = 120.dp).padding(Space.s4), Arrangement.spacedBy(Space.s1)) {
      for ((line, bad) in lines) Words(line, size = Type.small, color = if (bad) look.error else look.fg, lines = 4)
    }
    WindowButtons {
      // Meant to be shown to others, so where and who is left out.
      Button(stringResource(R.string.log_copy), icon = Icons.Copy, enabled = lines.isNotEmpty()) {
        context.copyText(lines.joinToString("\n") { it.first }.replace(tab.host.address, "<host>").let { if (tab.host.username.length > 1) it.replace(tab.host.username, "<user>") else it })
      }
      Button(stringResource(R.string.close), kind = Kind.PRIMARY, onClick = onClose)
    }
  }
}

/** The saved snippets, for the terminal that is in front. */
@Composable
private fun SnippetsWindow(app: VitroDeskApp, tab: Tab, onClose: () -> Unit) {
  val all = rememberSnippets(app)
  var words by remember { mutableStateOf("") }
  var ask by remember { mutableStateOf<Pair<Snippet, Boolean>?>(null) }
  fun use(s: Snippet, run: Boolean, values: Map<String, String> = emptyMap()) {
    onClose()
    val text = s.textFor(tab.host, values)
    if (run) tab.session?.send(text + "\r") else app.stage.views[tab.id]?.paste(text)
  }
  fun choose(s: Snippet, run: Boolean) { if (s.inputs.isEmpty()) use(s, run) else ask = s to run }
  val shown = all.orEmpty().filter { it.matches(words) }
  FloatingWindow(stringResource(R.string.snippets), onClose, width = 480.dp) {
    Field(words, { words = it }, stringResource(R.string.filter), Modifier.fillMaxWidth().padding(Space.s3), Icons.Search, onDone = { shown.singleOrNull()?.let { choose(it, !it.isNote) } })
    Box(Modifier.height(LIST).fillMaxWidth()) {
      if (all != null && shown.isEmpty()) Hint(stringResource(if (all.isEmpty()) R.string.snippets_none else R.string.hosts_no_match))
      LazyColumn {
        items(shown, { it.id }) { s ->
          SnippetRow(s, Modifier.press { choose(s, !s.isNote) }.onRightClick { choose(s, false) }) {
            if (!s.isNote) IconButton(Icons.Paste, stringResource(R.string.snippet_insert)) { choose(s, false) }
          }
        }
      }
    }
  }
  ask?.let { (s, run) -> InputsWindow(s, { ask = null }) { ask = null; use(s, run, it) } }
}

/** What a snippet asks for before it can go. */
@Composable
internal fun InputsWindow(snippet: Snippet, onClose: () -> Unit, onDone: (Map<String, String>) -> Unit) {
  val values = remember { mutableStateMapOf<String, String>() }
  FloatingWindow(snippet.name, onClose, width = 380.dp) {
    Column(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s2)) {
      for ((key, label) in snippet.inputs) Field(values[key].orEmpty(), { values[key] = it }, label ?: stringResource(R.string.snippet_input, key.substringAfter('_')), Modifier.fillMaxWidth())
    }
    WindowButtons {
      Button(stringResource(R.string.cancel), onClick = onClose)
      Button(stringResource(R.string.snippet_go), kind = Kind.PRIMARY) { onDone(snippet.inputs.keys.associateWith { values[it].orEmpty() }) }
    }
  }
}
