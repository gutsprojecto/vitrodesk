package de.feldlicht.vitrodesk.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.VitroDeskApp
import de.feldlicht.vitrodesk.ui.Field
import de.feldlicht.vitrodesk.ui.FloatingWindow
import de.feldlicht.vitrodesk.ui.Glyph
import de.feldlicht.vitrodesk.ui.Icons
import de.feldlicht.vitrodesk.ui.Place
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.Type
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.look
import de.feldlicht.vitrodesk.ui.press

private class Entry(val icon: ImageVector, val name: String, val kind: String, val run: () -> Unit)

/** Everything there is to open, by its name: tabs, servers, pages, snippets. */
@Composable
internal fun Palette(app: VitroDeskApp, onPage: (Page) -> Unit, onClose: () -> Unit) {
  var words by remember { mutableStateOf("") }
  var at by remember { mutableIntStateOf(0) }
  val hosts = rememberHosts(app)?.getOrNull().orEmpty()
  val snippets = rememberSnippets(app).orEmpty()
  val sessions = app.sessions
  val tab = sessions.active
  val all = buildList {
    val open = stringResource(R.string.palette_tab)
    for (t in sessions.tabs) add(Entry(if (t.files != null) Icons.Folder else if (t.desktop != null) Icons.Desktop else Icons.Terminal, t.title, open) { sessions.select(t.id) })
    val connect = stringResource(R.string.connect)
    for (h in hosts) add(Entry(HostLook.icon(h.icon), h.title, connect) { sessions.open(h) })
    val files = stringResource(R.string.files)
    for (h in hosts) if (h.kind == "ssh") add(Entry(Icons.Folder, h.title, files) { sessions.openFiles(h) })
    val page = stringResource(R.string.palette_page)
    for (p in Page.entries) if (p != Page.SESSIONS) add(Entry(p.icon, stringResource(p.label), page) { onPage(p) })
    if (tab?.session != null) {
      val here = stringResource(R.string.palette_here)
      add(Entry(Icons.Search, stringResource(R.string.find), here) { onPage(Page.SESSIONS); app.stage.finding = true })
      add(Entry(Icons.History, stringResource(R.string.history), here) { app.stage.extra = Extra.History(tab) })
      add(Entry(Icons.Stack, stringResource(R.string.tmux_windows), here) { app.stage.extra = Extra.Windows(tab) })
      val snippet = stringResource(R.string.palette_snippet)
      for (s in snippets) add(Entry(Icons.Code, s.name, snippet) { if (s.inputs.isEmpty()) { onPage(Page.SESSIONS); app.stage.views[tab.id]?.paste(s.textFor(tab.host)) } else app.stage.extra = Extra.Snippets(tab) })
    }
  }
  val parts = words.trim().split(' ').filter { it.isNotEmpty() }
  val shown = all.filter { e -> parts.all { e.name.contains(it, true) || e.kind.contains(it, true) } }.sortedByDescending { it.name.startsWith(words.trim(), true) && words.isNotBlank() }
  val list = rememberLazyListState()
  LaunchedEffect(words) { at = 0; list.scrollToItem(0) }
  LaunchedEffect(at) { if (shown.isNotEmpty()) list.scrollToItem((at - 4).coerceAtLeast(0)) }
  fun go(e: Entry?) { if (e != null) { onClose(); e.run() } }
  FloatingWindow(null, onClose, Place.CENTER, 520.dp) {
    Field(
      words, { words = it }, stringResource(R.string.palette_hint),
      Modifier.fillMaxWidth().padding(Space.s3).onPreviewKeyEvent { e ->
        val step = when (e.key) { Key.DirectionDown -> 1; Key.DirectionUp -> -1; Key.Enter, Key.NumPadEnter -> 0; Key.Escape -> { if (e.type == KeyEventType.KeyDown) onClose(); return@onPreviewKeyEvent true }; else -> return@onPreviewKeyEvent false }
        if (e.type == KeyEventType.KeyDown) { if (step == 0) go(shown.getOrNull(at)) else if (shown.isNotEmpty()) at = (at + step).mod(shown.size) }
        true
      },
      Icons.Search, onDone = { go(shown.getOrNull(at)) },
    )
    Box(Modifier.height(360.dp).fillMaxWidth()) {
      if (shown.isEmpty()) Hint(stringResource(R.string.hosts_no_match))
      LazyColumn(state = list) {
        itemsIndexed(shown) { i, e ->
          Row(
            Modifier.fillMaxWidth().height(40.dp).background(look.fg.copy(alpha = if (i == at) .10f else 0f)).press { go(e) }.padding(horizontal = Space.s4), Arrangement.spacedBy(Space.s3), Alignment.CenterVertically,
          ) {
            Glyph(e.icon, color = look.dim)
            Words(e.name, Modifier.weight(1f))
            Words(e.kind, size = Type.small, color = look.dim)
          }
        }
      }
    }
  }
}
