package de.feldlicht.vitrodesk.screens

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.VitroDeskApp
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.data.HostDraft
import de.feldlicht.vitrodesk.data.Target
import de.feldlicht.vitrodesk.ui.Button
import androidx.compose.ui.graphics.vector.ImageVector
import de.feldlicht.vitrodesk.ui.Card
import de.feldlicht.vitrodesk.ui.Field
import de.feldlicht.vitrodesk.ui.FloatingWindow
import de.feldlicht.vitrodesk.ui.Glyph
import de.feldlicht.vitrodesk.ui.IconButton
import de.feldlicht.vitrodesk.ui.Icons
import de.feldlicht.vitrodesk.ui.Kind
import de.feldlicht.vitrodesk.ui.MenuRow
import de.feldlicht.vitrodesk.ui.Size
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.Type
import de.feldlicht.vitrodesk.ui.WindowButtons
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.look
import de.feldlicht.vitrodesk.ui.onRightClick
import kotlinx.coroutines.launch

/** What is open over the list of servers. */
private sealed interface Over {
  data class Menu(val host: Host) : Over
  data class Remove(val host: Host) : Over
  /** Null adds one. */
  data class Form(val host: Host?, val start: HostDraft? = null) : Over
  data class FolderMenu(val folder: String) : Over
  data class RenameFolder(val folder: String) : Over
  /** Null stands for all folders. */
  data class Defaults(val folder: String?) : Over
  data object Logins : Over
}

@Composable
fun HostsPage(app: VitroDeskApp) {
  val hosts = rememberHosts(app)
  val scope = rememberCoroutineScope()
  var filter by remember { mutableStateOf("") }
  var over by remember { mutableStateOf<Over?>(null) }
  val close = { over = null }

  val all = hosts?.getOrNull().orEmpty()
  val shown = remember(all, filter) {
    val words = filter.trim().split(' ').filter { it.isNotEmpty() }
    all.filter { h -> words.all { w -> listOf(h.title, h.address, h.username, h.folder.orEmpty(), h.tags.joinToString(" "), h.notes.orEmpty()).any { it.contains(w, ignoreCase = true) } } }
  }
  // An address that is not saved can be connected to right from here.
  val target = remember(filter, shown) { Target.parse(filter)?.takeIf { t -> t.user != null || t.port != null || shown.isEmpty() } }
  fun connect(to: Target) {
    scope.launch {
      val plain = app.hosts.defaults(null)
      val draft = HostDraft(
        name = if (to.user == null) "" else "${to.user}@${to.address}", address = to.address, port = to.port ?: plain.port ?: 22, username = to.user ?: plain.username.orEmpty(),
        auth = if (plain.credentialId != null && to.user == null) HostDraft.SAVED else HostDraft.PASSWORD, credentialId = plain.credentialId,
      )
      // Without a name there is nobody to log in as.
      if (draft.username.isEmpty() && draft.auth == HostDraft.PASSWORD) over = Over.Form(null, draft)
      else { filter = ""; app.sessions.open(draft.toHost(null)) }
    }
  }

  WatchReach(app, all)

  val narrow = LocalConfiguration.current.screenWidthDp < 700
  val search: @Composable (Modifier) -> Unit = { modifier ->
    Field(
      filter, { filter = it }, stringResource(R.string.hosts_filter), modifier, Icons.Search,
      onDone = { if (target != null) connect(target) else shown.singleOrNull()?.let { filter = ""; app.sessions.open(it) } },
    )
  }

  PageFrame(
    stringResource(R.string.page_hosts),
    bar = {
      IconButton(Icons.Key, stringResource(R.string.logins)) { over = Over.Logins }
      IconButton(Icons.Gear, stringResource(R.string.hosts_defaults)) { over = Over.Defaults(null) }
      if (narrow) IconButton(Icons.Plus, stringResource(R.string.hosts_add), color = look.accent) { over = Over.Form(null) }
      else {
        search(Modifier.width(280.dp))
        Button(stringResource(R.string.hosts_add), icon = Icons.Plus, kind = Kind.PRIMARY) { over = Over.Form(null) }
      }
    },
  ) {
    if (narrow) search(Modifier.fillMaxWidth())
    Card(Modifier.fillMaxWidth().weight(1f, fill = false)) {
      val groups = remember(shown) { shown.groupBy { it.folder }.toSortedMap(compareBy(nullsFirst(String.CASE_INSENSITIVE_ORDER)) { it }) }
      val closed = if (filter.isBlank()) app.settings.now.closedFolders else emptySet()
      hosts?.exceptionOrNull()?.let { Trouble(it) }
      if (target != null) Row(
        Modifier.fillMaxWidth().height(Size.row).combinedClickable { connect(target) }.padding(horizontal = Space.s4),
        Arrangement.spacedBy(Space.s3), Alignment.CenterVertically,
      ) {
        Glyph(Icons.Zap, color = look.accent)
        Words(stringResource(R.string.hosts_connect_to, filter.trim()))
      }
      if (hosts?.isSuccess == true && shown.isEmpty() && target == null) Hint(stringResource(if (all.isEmpty()) R.string.hosts_none else R.string.hosts_no_match))
      LazyColumn {
        for ((folder, members) in groups) {
          if (folder != null) item("folder $folder") {
            FolderRow(folder, members.size, folder in closed, onMenu = { over = Over.FolderMenu(folder) }) {
              app.settings.change { copy(closedFolders = if (folder in closedFolders) closedFolders - folder else closedFolders + folder) }
            }
          }
          if (folder == null || folder !in closed) items(members, { it.id }) { host -> HostRow(host, onMenu = { over = Over.Menu(host) }, up = app.reach.of(host)) { app.sessions.open(host) } }
        }
      }
    }
  }

  // Drawn over the page, but placed by the press that asked for them.
  when (val o = over) {
    null -> {}
    is Over.Menu -> FloatingWindow(o.host.title, close, width = 260.dp) {
      val host = o.host
      if (!host.notes.isNullOrBlank()) Words(host.notes, Modifier.padding(horizontal = Space.s4, vertical = Space.s3), color = look.dim, lines = 6)
      MenuRow(Icons.Terminal, stringResource(R.string.connect)) { close(); app.sessions.open(host) }
      for (way in host.more) if (way != host.kind && way != "rdp") MenuRow(if (way == "vnc") Icons.Desktop else Icons.Terminal, stringResource(R.string.connect_with, if (way == "vnc") "VNC" else "Telnet")) { close(); app.sessions.open(host, way) }
      if (host.kind == "ssh") MenuRow(Icons.Folder, stringResource(R.string.files)) { close(); app.sessions.openFiles(host) }
      if (host.mac != null) MenuRow(Icons.Zap, stringResource(R.string.wake)) { close(); app.wake(host) }
      MenuRow(Icons.Pin, stringResource(if (host.pinned) R.string.unpin else R.string.pin)) { close(); scope.launch { app.hosts.setPinned(host.id, !host.pinned) } }
      MenuRow(Icons.Pencil, stringResource(R.string.edit)) { over = Over.Form(host) }
      MenuRow(Icons.Trash, stringResource(R.string.delete), danger = true) { over = Over.Remove(host) }
    }
    is Over.Remove -> FloatingWindow(stringResource(R.string.host_delete_title, o.host.title), close) {
      Words(stringResource(R.string.host_delete_text), Modifier.padding(Space.s4), color = look.dim, lines = 4)
      WindowButtons {
        Button(stringResource(R.string.cancel), onClick = close)
        Button(stringResource(R.string.delete), kind = Kind.DANGER) { close(); scope.launch { app.hosts.remove(o.host.id) } }
      }
    }
    is Over.Form -> HostForm(app, o.host, o.start, onClose = close)
    is Over.FolderMenu -> FloatingWindow(o.folder, close, width = 300.dp) {
      MenuRow(Icons.Plus, stringResource(R.string.hosts_add)) { over = Over.Form(null, HostDraft(folder = o.folder)) }
      MenuRow(Icons.Pencil, stringResource(R.string.files_rename)) { over = Over.RenameFolder(o.folder) }
      MenuRow(Icons.Gear, stringResource(R.string.hosts_defaults)) { over = Over.Defaults(o.folder) }
      MenuRow(Icons.X, stringResource(R.string.folder_dissolve)) { close(); scope.launch { app.hosts.renameFolder(o.folder, "") } }
    }
    is Over.RenameFolder -> NameWindow(stringResource(R.string.files_rename), o.folder, stringResource(R.string.save), close, valid = { it.isNotBlank() }) { name ->
      close()
      scope.launch { app.hosts.renameFolder(o.folder, name) }
    }
    is Over.Defaults -> DefaultsWindow(app, o.folder, close)
    Over.Logins -> LoginsWindow(app, all, close)
  }
}

@Composable
private fun FolderRow(name: String, count: Int, closed: Boolean, onMenu: () -> Unit, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  Row(
    Modifier.fillMaxWidth().height(40.dp).background(look.fg.copy(alpha = if (hovered) .06f else 0f)).hoverable(source).onRightClick(onMenu)
      .combinedClickable(source, indication = null, onClickLabel = stringResource(R.string.hosts_all_closed, name), onLongClick = onMenu, onClick = onClick)
      .padding(start = Space.s4, end = Space.s1),
    Arrangement.spacedBy(Space.s2), Alignment.CenterVertically,
  ) {
    Glyph(if (closed) Icons.ChevronRight else Icons.ChevronDown, color = look.dim, size = 14.dp)
    Words(name, size = Type.small, color = look.dim, strong = true)
    Words("$count", Modifier.weight(1f), size = Type.small, color = look.dim)
    IconButton(Icons.More, stringResource(R.string.more), onClick = onMenu)
  }
}

@Composable
internal fun HostRow(host: Host, title: String = host.title, onMenu: (() -> Unit)?, icon: ImageVector = HostLook.icon(host.icon), up: Boolean? = null, onClick: () -> Unit) {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  Row(
    Modifier.fillMaxWidth().height(Size.row)
      .background(look.fg.copy(alpha = if (hovered) .06f else 0f))
      .hoverable(source)
      .then(if (onMenu != null) Modifier.onRightClick(onMenu) else Modifier)
      .combinedClickable(source, indication = null, onLongClick = onMenu, onClick = onClick)
      .padding(start = Space.s4, end = if (onMenu != null) Space.s1 else Space.s4),
    Arrangement.spacedBy(Space.s3),
    Alignment.CenterVertically,
  ) {
    Glyph(icon, color = HostLook.color(host.color) ?: look.dim)
    Column(Modifier.weight(1f)) {
      Words(title)
      Words((listOf(host.subtitle) + host.tags.map { "#$it" }).joinToString("  "), size = Type.small, color = look.dim)
    }
    if (up != null) {
      val says = stringResource(if (up) R.string.host_up_now else R.string.host_down_now)
      Box(Modifier.size(8.dp).clip(CircleShape).background(if (up) look.ok else look.error).semantics { contentDescription = says })
    }
    if (host.pinned) Glyph(Icons.Pin, color = look.dim, size = 14.dp)
    if (onMenu != null) IconButton(Icons.More, stringResource(R.string.more), onClick = onMenu)
  }
}

/** Colors and pictures of servers. The names are those saved by the versions before. */
internal object HostLook {
  val colors = listOf("#f59145", "#ef4444", "#eab308", "#22c55e", "#14b8a6", "#3b82f6", "#6366f1", "#a855f7", "#ec4899", "#6b7280")
  val icons = listOf(
    "server" to Icons.Server, "database" to Icons.Database, "container" to Icons.Container, "cloud" to Icons.Cloud, "globe" to Icons.Globe, "router" to Icons.Broadcast,
    "cpu" to Icons.Cpu, "monitor" to Icons.Desktop, "smartphone" to Icons.Phone, "home" to Icons.Home, "building" to Icons.Building, "shield" to Icons.Shield,
    "lock" to Icons.Lock, "code" to Icons.Code, "rocket" to Icons.Rocket, "flask" to Icons.Beaker, "zap" to Icons.Zap,
  )
  private val same = mapOf(
    "server-cog" to "server", "cloud-cog" to "cloud", "hard-drive" to "database", "box" to "container", "boxes" to "container", "network" to "globe", "globe-2" to "globe",
    "wifi" to "router", "shield-check" to "shield", "building-2" to "building", "key" to "lock", "git-branch" to "code",
  )
  private val byName = icons.toMap()

  fun icon(name: String?) = byName[same[name] ?: name] ?: Icons.Server
  fun color(hex: String?): Color? = hex?.let { runCatching { Color(it.toColorInt()) }.getOrNull() }
}
