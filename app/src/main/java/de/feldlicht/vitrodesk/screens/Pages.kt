package de.feldlicht.vitrodesk.screens

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.VitroDeskApp
import de.feldlicht.vitrodesk.data.DataLocked
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.ui.Card
import de.feldlicht.vitrodesk.ui.IconButton
import de.feldlicht.vitrodesk.ui.Icons
import de.feldlicht.vitrodesk.ui.Line
import de.feldlicht.vitrodesk.ui.Size
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.Type
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.look

/**
 * The lines every page keeps to: one bar of the same height on top, cards from the same line
 * down. Only pages made with [PageFrame] exist, so nothing jumps between them.
 */
object Grid {
  val top = Space.s2
  val gap = Space.s2
  val bar = Size.touch
  /** Where the first card starts, and the dock beside it. */
  val first = top + bar + gap
}

@Composable
fun PageFrame(title: String, bar: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) =
  Column(Modifier.fillMaxSize().padding(top = Grid.top, end = Space.s2).imePadding(), Arrangement.spacedBy(Grid.gap)) {
    Row(Modifier.fillMaxWidth().height(Grid.bar), Arrangement.spacedBy(Space.s2), Alignment.CenterVertically) {
      Words(title, Modifier.weight(1f).padding(start = Space.s2), size = Type.title, strong = true)
      bar()
    }
    content()
  }

/** Scrolls on under the system's bar at the bottom instead of ending above it. */
@Composable
fun Modifier.pageScroll(): Modifier {
  val under = WindowInsets.systemBars.getBottom(LocalDensity.current)
  return layout { measurable, space ->
    val height = if (space.hasBoundedHeight) space.maxHeight else return@layout measurable.measure(space).run { layout(width, height) { place(0, 0) } }
    val placeable = measurable.measure(space.copy(minHeight = height + under, maxHeight = height + under))
    layout(placeable.width, height) { placeable.place(0, 0) }
  }.verticalScroll(rememberScrollState()).padding(bottom = with(LocalDensity.current) { under.toDp() } + Space.s2)
}

/** The saved servers, read again after every change. */
@Composable
internal fun rememberHosts(app: VitroDeskApp): Result<List<Host>>? {
  val version by app.database.changes.collectAsState()
  var hosts by remember { mutableStateOf<Result<List<Host>>?>(null) }
  LaunchedEffect(version) { hosts = runCatching { app.hosts.all() } }
  return hosts
}

/** Asks the servers whether they answer, as long as this page is seen. */
@Composable
internal fun WatchReach(app: VitroDeskApp, hosts: List<Host>) {
  val owner = LocalLifecycleOwner.current
  LaunchedEffect(hosts) { if (hosts.isNotEmpty()) owner.repeatOnLifecycle(Lifecycle.State.STARTED) { app.reach.watch(hosts) } }
}

@Composable
fun HomePage(app: VitroDeskApp, onHosts: () -> Unit) = PageFrame(stringResource(R.string.page_home)) {
  val hosts = rememberHosts(app)
  Column(Modifier.fillMaxSize().pageScroll(), Arrangement.spacedBy(Grid.gap)) {
    if (app.sessions.tabs.isNotEmpty()) Card(Modifier.fillMaxWidth(), stringResource(R.string.home_open)) {
      for (tab in app.sessions.tabs) {
        Line()
        val icon = if (tab.files != null) Icons.Folder else if (tab.desktop != null) Icons.Desktop else HostLook.icon(tab.host.icon)
        HostRow(tab.host, if (tab.files != null) stringResource(R.string.files_of, tab.host.title) else tab.title, onMenu = null, icon = icon) { app.sessions.select(tab.id) }
      }
    }
    Card(Modifier.fillMaxWidth(), stringResource(R.string.page_hosts), actions = { IconButton(Icons.ChevronRight, stringResource(R.string.page_hosts), onClick = onHosts) }) {
      val list = hosts?.getOrNull().orEmpty()
      hosts?.exceptionOrNull()?.let { Trouble(it) }
      if (hosts?.isSuccess == true && list.isEmpty()) Hint(stringResource(R.string.hosts_none))
      WatchReach(app, remember(list) { list.take(8) })
      for (host in list.take(8)) HostRow(host, onMenu = null, up = app.reach.of(host)) { app.sessions.open(host) }
    }
  }
}

@Composable
internal fun Hint(text: String) = Words(text, Modifier.padding(Space.s4), color = look.dim, lines = 4)

@Composable
internal fun Trouble(error: Throwable) =
  Words(
    if (error is DataLocked) stringResource(R.string.data_locked) else stringResource(R.string.data_trouble, error.message ?: error.javaClass.simpleName),
    Modifier.padding(Space.s4), color = look.error, lines = 6,
  )


