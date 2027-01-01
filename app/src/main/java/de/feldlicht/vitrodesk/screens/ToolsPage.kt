package de.feldlicht.vitrodesk.screens

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.VitroDeskApp
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.data.Snippet
import de.feldlicht.vitrodesk.data.Tunnel
import de.feldlicht.vitrodesk.tools.Container
import de.feldlicht.vitrodesk.tools.Docker
import de.feldlicht.vitrodesk.tools.MetricHistory
import de.feldlicht.vitrodesk.tools.Metrics
import de.feldlicht.vitrodesk.tools.NoSudo
import de.feldlicht.vitrodesk.tools.Process
import de.feldlicht.vitrodesk.tools.Remote
import de.feldlicht.vitrodesk.tools.Sample
import de.feldlicht.vitrodesk.tools.Services
import de.feldlicht.vitrodesk.tools.ServiceUnit
import de.feldlicht.vitrodesk.tools.SudoNeeded
import de.feldlicht.vitrodesk.tools.Tunnels
import de.feldlicht.vitrodesk.ui.Button
import de.feldlicht.vitrodesk.ui.Card
import de.feldlicht.vitrodesk.ui.Field
import de.feldlicht.vitrodesk.ui.FloatingWindow
import de.feldlicht.vitrodesk.ui.Glyph
import de.feldlicht.vitrodesk.ui.IconButton
import de.feldlicht.vitrodesk.ui.Icons
import de.feldlicht.vitrodesk.ui.Kind
import de.feldlicht.vitrodesk.ui.Line
import de.feldlicht.vitrodesk.ui.MenuRow
import de.feldlicht.vitrodesk.ui.Place
import de.feldlicht.vitrodesk.ui.Segments
import de.feldlicht.vitrodesk.ui.Size
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.Type
import de.feldlicht.vitrodesk.ui.WindowButtons
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.look
import de.feldlicht.vitrodesk.ui.onRightClick
import de.feldlicht.vitrodesk.ui.press
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class Tool(val icon: ImageVector, val label: Int, /** Looks at one server. */ val onHost: Boolean) {
  SNIPPETS(Icons.Code, R.string.snippets, false),
  DOCKER(Icons.Container, R.string.tool_docker, true),
  SERVICES(Icons.Gear, R.string.tool_services, true),
  METRICS(Icons.Pulse, R.string.tool_metrics, true),
  TUNNELS(Icons.Link, R.string.tool_tunnels, false),
  WAKE(Icons.Zap, R.string.tool_wake, false),
}

@Composable
fun ToolsPage(app: VitroDeskApp) {
  var tool by rememberSaveable { mutableStateOf(Tool.SNIPPETS) }
  val all = rememberHosts(app)?.getOrNull()
  val hosts = all.orEmpty().filter { it.kind == "ssh" }
  val chosen = app.settings.now.toolHost
  // The one of the last time, or that of the terminal that was in front.
  val host = hosts.find { it.id == chosen } ?: hosts.find { it.id == app.sessions.active?.host?.id } ?: hosts.firstOrNull()
  var picking by remember { mutableStateOf(false) }
  var actions by remember { mutableStateOf<(@Composable RowScope.() -> Unit)?>(null) }

  PageFrame(
    stringResource(R.string.page_tools),
    bar = {
      actions?.invoke(this)
      if (tool.onHost && host != null) Button(host.title, Modifier.widthIn(max = 240.dp), icon = HostLook.icon(host.icon)) { picking = true }
    },
  ) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
      val wide = maxWidth > 720.dp
      val content: @Composable () -> Unit = {
        key(tool, if (tool.onHost) host?.id else null) {
          DisposableEffect(Unit) { onDispose { actions = null } }
          Column(Modifier.fillMaxSize().pageScroll(), Arrangement.spacedBy(Grid.gap)) {
            when {
              tool == Tool.SNIPPETS -> SnippetsTool(app, hosts) { actions = it }
              tool == Tool.TUNNELS -> TunnelsTool(app, hosts)
              tool == Tool.WAKE -> WakeTool(app, all.orEmpty())
              host == null -> if (all != null) Card(Modifier.fillMaxWidth()) { Hint(stringResource(R.string.hosts_none)) }
              else -> OnHost(app, host) { remote ->
                when (tool) {
                  Tool.DOCKER -> DockerTool(app, remote)
                  Tool.SERVICES -> ServicesTool(app, remote)
                  else -> MetricsTool(app, remote)
                }
              }
            }
          }
        }
      }
      if (wide) Row(horizontalArrangement = Arrangement.spacedBy(Grid.gap)) {
        Card(Modifier.width(220.dp)) { Column(Modifier.padding(Space.s1)) { for (t in Tool.entries) PlaceRow(t.icon, stringResource(t.label), t == tool) { tool = t } } }
        content()
      } else Column(verticalArrangement = Arrangement.spacedBy(Grid.gap)) {
        Row(Modifier.fillMaxWidth()) { Segments(Tool.entries.map { it to stringResource(it.label) }, tool, scroll = true) { tool = it } }
        content()
      }
    }
  }
  if (picking) FloatingWindow(stringResource(R.string.tool_host), { picking = false }) {
    for (h in hosts) MenuRow(HostLook.icon(h.icon), h.title) { picking = false; app.settings.change { copy(toolHost = h.id) } }
  }
}

/** Runs what a tool does with a server, and says what went wrong. */
private class Doing(val remote: Remote, private val scope: kotlinx.coroutines.CoroutineScope) {
  var error by mutableStateOf<Throwable?>(null)
  var busy by mutableStateOf(false)
  /** What to do again once the password is there. */
  var again by mutableStateOf<Pair<SudoNeeded, suspend () -> Unit>?>(null)

  fun run(what: suspend () -> Unit) {
    scope.launch {
      busy = true
      attempt(what)
      busy = false
    }
  }

  suspend fun attempt(what: suspend () -> Unit): Boolean = try {
    what()
    error = null
    true
  } catch (e: CancellationException) {
    throw e
  } catch (e: SudoNeeded) {
    again = e to what
    false
  } catch (e: Exception) {
    error = e
    false
  }
}

@Composable
private fun ColumnScope.OnHost(app: VitroDeskApp, host: Host, content: @Composable ColumnScope.(Doing) -> Unit) {
  val scope = rememberCoroutineScope()
  val doing = remember { Doing(Remote(host, app.connector), scope) }
  DisposableEffect(Unit) { onDispose { app.later { doing.remote.close() } } }
  doing.error?.let { e ->
    Card(Modifier.fillMaxWidth()) {
      Row(Modifier.padding(start = Space.s4, end = Space.s1), verticalAlignment = Alignment.CenterVertically) {
        Words(toolError(e), Modifier.weight(1f).padding(vertical = Space.s3), color = look.error, lines = 8)
        IconButton(Icons.X, stringResource(R.string.close)) { doing.error = null }
      }
    }
  }
  content(doing)
  doing.again?.let { (why, what) ->
    var typed by remember { mutableStateOf("") }
    val send = { doing.remote.sudoPassword = typed; doing.again = null; doing.run(what) }
    FloatingWindow(stringResource(R.string.sudo_title), { doing.again = null }, Place.CENTER, 400.dp) {
      Column(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s2)) {
        if (why.wrong) Words(stringResource(R.string.password_wrong), color = look.error)
        Words(stringResource(R.string.sudo_text), color = look.dim, lines = 4)
        Field(typed, { typed = it }, stringResource(R.string.host_password), Modifier.fillMaxWidth(), secret = true, onDone = send)
      }
      WindowButtons {
        Button(stringResource(R.string.cancel)) { doing.again = null }
        Button(stringResource(R.string.login_send), kind = Kind.PRIMARY, enabled = typed.isNotEmpty(), onClick = send)
      }
    }
  }
}

@Composable
private fun toolError(e: Throwable): String = when (e) {
  is NoSudo -> stringResource(R.string.sudo_none)
  is Docker.Missing -> stringResource(R.string.docker_missing)
  is Metrics.Unsupported -> stringResource(R.string.metrics_none)
  else -> explain(e)
}

@Composable
private fun Dot(color: Color) = Box(Modifier.size(9.dp).clip(CircleShape).background(color))

// Docker

@Composable
private fun ColumnScope.DockerTool(app: VitroDeskApp, doing: Doing) {
  val remote = doing.remote
  var found by remember { mutableStateOf<Docker.Found?>(null) }
  var all by remember { mutableStateOf<List<Container>?>(null) }
  val stats = remember { mutableStateMapOf<String, Pair<String, String>>() }
  var menu by remember { mutableStateOf<Container?>(null) }
  var project by remember { mutableStateOf<Container?>(null) }
  var removing by remember { mutableStateOf<Container?>(null) }
  var filter by remember { mutableStateOf("") }
  val owner = LocalLifecycleOwner.current
  suspend fun load() { val f = found ?: Docker.find(remote).also { found = it }; all = Docker.list(remote, f) }
  LaunchedEffect(Unit) {
    doing.attempt { load() }
    owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
      while (true) {
        val f = found
        if (f != null && doing.again == null) {
          // Slow by nature, so it comes after the list.
          runCatching { if (all.orEmpty().any { it.running }) Docker.stats(remote, f).let { stats.clear(); stats.putAll(it) } }.onFailure { if (it is CancellationException) throw it }
          delay(8_000)
          if (!doing.busy) runCatching { load() }.onFailure { if (it is CancellationException) throw it }
        } else delay(1_000)
      }
    }
  }
  val act = { c: Container, action: String -> menu = null; doing.run { Docker.act(remote, found!!, action, c); load() } }
  val open = { c: Container, command: String, name: String -> menu = null; project = null; app.sessions.open(remote.host, command = command, name = name); Unit }

  val list = all
  if (list == null && doing.error == null) { Card(Modifier.fillMaxWidth()) { Hint(stringResource(R.string.loading)) }; return }
  if (list == null) return
  Card(Modifier.fillMaxWidth()) {
    Row(Modifier.padding(Space.s2), Arrangement.spacedBy(Space.s2), Alignment.CenterVertically) {
      Field(filter, { filter = it }, stringResource(R.string.filter), Modifier.weight(1f), Icons.Search)
      Words(stringResource(R.string.docker_count, list.count { it.running }, list.size), Modifier.padding(horizontal = Space.s2), color = look.dim)
      IconButton(Icons.Sync, stringResource(R.string.refresh)) { doing.run { load() } }
    }
  }
  val shown = list.filter { filter.isBlank() || it.name.contains(filter.trim(), true) || it.image.contains(filter.trim(), true) || it.project.orEmpty().contains(filter.trim(), true) }
  if (shown.isEmpty()) Card(Modifier.fillMaxWidth()) { Hint(stringResource(if (list.isEmpty()) R.string.docker_none else R.string.hosts_no_match)) }
  for ((name, members) in shown.groupBy { it.project }.toSortedMap(nullsLast(String.CASE_INSENSITIVE_ORDER))) Card(
    Modifier.fillMaxWidth(), name ?: stringResource(R.string.docker_single),
    actions = { if (name != null) IconButton(Icons.More, stringResource(R.string.more)) { project = members.first() } },
  ) {
    for (c in members) Row(
      Modifier.fillMaxWidth().height(Size.row).onRightClick { menu = c }.press { menu = c }.padding(start = Space.s4, end = Space.s1), Arrangement.spacedBy(Space.s3), Alignment.CenterVertically,
    ) {
      Dot(if (c.unhealthy || c.state == "restarting") look.warn else if (c.running) look.ok else if (c.state == "dead") look.error else look.dim)
      Column(Modifier.weight(1f)) {
        Words(c.name)
        Words(listOf(c.image, c.ports).filter { it.isNotEmpty() }.joinToString("  "), size = Type.small, color = look.dim)
      }
      Column(horizontalAlignment = Alignment.End) {
        Words(c.status, Modifier.widthIn(max = 220.dp), size = Type.small, color = look.dim)
        if (c.running) stats[c.name]?.let { (cpu, mem) -> Words("$cpu · $mem", size = Type.small, color = look.dim) }
      }
      IconButton(Icons.More, stringResource(R.string.more)) { menu = c }
    }
  }
  menu?.let { c ->
    val f = found ?: return@let
    FloatingWindow(c.name, { menu = null }, width = 280.dp) {
      MenuRow(Icons.Log, stringResource(R.string.tool_log)) { open(c, Docker.logs(f, c), "${c.name} Log") }
      if (c.running) MenuRow(Icons.Terminal, stringResource(R.string.docker_console)) { open(c, Docker.console(f, c), c.name) }
      Line()
      if (c.state == "paused") MenuRow(Icons.Play, stringResource(R.string.docker_unpause)) { act(c, "unpause") }
      else if (!c.running) MenuRow(Icons.Play, stringResource(R.string.tool_start)) { act(c, "start") }
      if (c.running) {
        MenuRow(Icons.Sync, stringResource(R.string.tool_restart)) { act(c, "restart") }
        MenuRow(Icons.Off, stringResource(R.string.docker_pause)) { act(c, "pause") }
        MenuRow(Icons.Stop, stringResource(R.string.tool_stop)) { act(c, "stop") }
      }
      Line()
      MenuRow(Icons.Trash, stringResource(R.string.delete), danger = true) { menu = null; removing = c }
    }
  }
  removing?.let { c ->
    FloatingWindow(stringResource(R.string.host_delete_title, c.name), { removing = null }, width = 380.dp) {
      Words(stringResource(R.string.docker_delete_text), Modifier.padding(Space.s4), color = look.dim, lines = 4)
      WindowButtons {
        Button(stringResource(R.string.cancel)) { removing = null }
        Button(stringResource(R.string.delete), kind = Kind.DANGER) { removing = null; act(c, "rm -f") }
      }
    }
  }
  // What a whole project does takes a while and says a lot, so it runs where that can be read.
  project?.let { c ->
    val f = found ?: return@let
    val name = c.project.orEmpty()
    FloatingWindow(name, { project = null }, width = 300.dp) {
      MenuRow(Icons.Log, stringResource(R.string.tool_log)) { open(c, Docker.compose(f, c, "logs -f --tail 300"), "$name Log") }
      MenuRow(Icons.Download, stringResource(R.string.compose_update)) { open(c, Docker.compose(f, c, "pull") + " && " + Docker.compose(f, c, "up -d"), name) }
      MenuRow(Icons.Play, stringResource(R.string.compose_up)) { open(c, Docker.compose(f, c, "up -d"), name) }
      MenuRow(Icons.Sync, stringResource(R.string.tool_restart)) { open(c, Docker.compose(f, c, "restart"), name) }
      MenuRow(Icons.Stop, stringResource(R.string.tool_stop)) { open(c, Docker.compose(f, c, "stop"), name) }
      if (c.folder != null) MenuRow(Icons.Folder, stringResource(R.string.compose_folder)) { project = null; app.sessions.openFiles(remote.host, c.folder) }
    }
  }
}

// Services

private enum class Which(val label: Int) { ALL(R.string.services_all), RUNNING(R.string.services_running), FAILED(R.string.services_failed), TIMERS(R.string.services_timers) }

@Composable
private fun ColumnScope.ServicesTool(app: VitroDeskApp, doing: Doing) {
  val services = remember { Services(doing.remote) }
  var all by remember { mutableStateOf<List<ServiceUnit>?>(null) }
  var which by rememberSaveable { mutableStateOf(Which.RUNNING) }
  var filter by remember { mutableStateOf("") }
  var menu by remember { mutableStateOf<ServiceUnit?>(null) }
  var status by remember { mutableStateOf<Pair<ServiceUnit, String>?>(null) }
  suspend fun load() { all = services.list() }
  LaunchedEffect(Unit) { doing.attempt { load() } }
  val list = all
  if (list == null) { if (doing.error == null) Card(Modifier.fillMaxWidth()) { Hint(stringResource(R.string.loading)) }; return }
  if (services.kind == Services.Kind.NONE) { Card(Modifier.fillMaxWidth()) { Hint(stringResource(R.string.services_none)) }; return }
  val log = { u: ServiceUnit? -> menu = null; services.log(u)?.let { app.sessions.open(doing.remote.host, command = it, name = u?.name?.removeSuffix(".service") ?: "Log") }; Unit }
  Card(Modifier.fillMaxWidth()) {
    Row(Modifier.padding(Space.s2), Arrangement.spacedBy(Space.s2), Alignment.CenterVertically) {
      Field(filter, { filter = it }, stringResource(R.string.filter), Modifier.weight(1f), Icons.Search)
      if (services.log(null) != null) Button(stringResource(R.string.services_log), icon = Icons.Log) { log(null) }
      IconButton(Icons.Sync, stringResource(R.string.refresh)) { doing.run { load() } }
    }
    Row(Modifier.padding(start = Space.s2, end = Space.s2, bottom = Space.s2)) {
      val failed = list.count { it.failed }
      Segments(Which.entries.map { it to stringResource(it.label) + if (it == Which.FAILED && failed > 0) " ($failed)" else "" }, which, scroll = true) { which = it }
    }
  }
  val shown = list.filter { u ->
    (when (which) { Which.ALL -> !u.name.endsWith(".timer"); Which.RUNNING -> u.running && !u.name.endsWith(".timer"); Which.FAILED -> u.failed; Which.TIMERS -> u.name.endsWith(".timer") }) &&
      (filter.isBlank() || u.name.contains(filter.trim(), true) || u.description.contains(filter.trim(), true))
  }
  Card(Modifier.fillMaxWidth()) {
    if (shown.isEmpty()) Hint(stringResource(if (which == Which.FAILED && filter.isBlank()) R.string.services_fine else R.string.hosts_no_match))
    for (u in shown) key(u.name) {
      Row(Modifier.fillMaxWidth().height(Size.row).onRightClick { menu = u }.press { menu = u }.padding(start = Space.s4, end = Space.s1), Arrangement.spacedBy(Space.s3), Alignment.CenterVertically) {
        Dot(if (u.failed) look.error else if (u.running) look.ok else look.dim)
        Column(Modifier.weight(1f)) {
          Words(u.name.removeSuffix(".service"))
          if (u.description.isNotEmpty()) Words(u.description, size = Type.small, color = look.dim)
        }
        Words(listOf(u.sub, u.enabled).filter { it.isNotEmpty() }.joinToString(" · "), size = Type.small, color = look.dim)
        IconButton(Icons.More, stringResource(R.string.more)) { menu = u }
      }
    }
  }
  menu?.let { u ->
    fun act(action: String) { menu = null; doing.run { services.act(u, action); load() } }
    FloatingWindow(u.name, { menu = null }, width = 300.dp) {
      MenuRow(Icons.Info, stringResource(R.string.services_status)) { menu = null; doing.run { status = u to services.status(u) } }
      if (services.log(u) != null) MenuRow(Icons.Log, stringResource(R.string.tool_log)) { log(u) }
      Line()
      if (!u.running) MenuRow(Icons.Play, stringResource(R.string.tool_start)) { act("start") }
      if (u.running) {
        MenuRow(Icons.Sync, stringResource(R.string.tool_restart)) { act("restart") }
        MenuRow(Icons.Stop, stringResource(R.string.tool_stop)) { act("stop") }
      }
      if (u.enabled == "enabled") MenuRow(Icons.Off, stringResource(R.string.services_disable)) { act("disable") }
      if (u.enabled == "disabled") MenuRow(Icons.Check, stringResource(R.string.services_enable)) { act("enable") }
    }
  }
  status?.let { (u, text) -> TextWindow(u.name, text) { status = null } }
}

/** Something a server said, to read and to copy. */
@Composable
internal fun TextWindow(title: String, text: String, onClose: () -> Unit) {
  val context = LocalContext.current
  FloatingWindow(title, onClose, Place.CENTER, 680.dp) {
    Words(text, Modifier.padding(Space.s4), size = Type.small, lines = 400)
    WindowButtons {
      Button(stringResource(R.string.copy), icon = Icons.Copy) { context.copyText(text) }
      Button(stringResource(R.string.close), kind = Kind.PRIMARY, onClick = onClose)
    }
  }
}

// Metrics

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.MetricsTool(app: VitroDeskApp, doing: Doing) {
  val context = LocalContext.current
  val metrics = remember { Metrics(doing.remote) }
  val history = remember { MetricHistory(app.database) }
  val samples = remember { mutableStateListOf<Sample>() }
  var range by rememberSaveable { mutableIntStateOf(0) }
  var old by remember { mutableStateOf<List<MetricHistory.Point>>(emptyList()) }
  var ending by remember { mutableStateOf<Process?>(null) }
  val owner = LocalLifecycleOwner.current
  LaunchedEffect(Unit) {
    var saved = 0L
    owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
      while (true) {
        doing.attempt {
          val s = metrics.next()
          samples += s
          if (samples.size > 90) samples.removeAt(0)
          if (s.cpu != null && s.at - saved >= 60_000) { saved = s.at; history.add(doing.remote.host, s) }
        }
        delay(if (samples.size < 2) 1_000 else if (doing.error != null) 15_000 else 2_000)
      }
    }
  }
  LaunchedEffect(range) { if (range > 0) old = runCatching { history.since(doing.remote.host, System.currentTimeMillis() - range * 86_400_000L) }.getOrDefault(emptyList()) }
  val s = samples.lastOrNull()
  if (s == null) { if (doing.error == null) Card(Modifier.fillMaxWidth()) { Hint(stringResource(R.string.loading)) }; return }
  fun size(kb: Long) = Formatter.formatShortFileSize(context, kb * 1024)
  FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(Grid.gap), Arrangement.spacedBy(Grid.gap), maxItemsInEachRow = 2) {
    Gauge(Modifier.weight(1f), stringResource(R.string.metrics_cpu), s.cpu?.let { "%.0f %%".format(it) } ?: "–", stringResource(R.string.metrics_load, s.load.joinToString("  "), s.cores), samples.map { it.cpu })
    Gauge(Modifier.weight(1f), stringResource(R.string.metrics_memory), "%.0f %%".format(s.mem), "${size(s.memUsedKb)} / ${size(s.memTotalKb)}" + if (s.swapTotalKb > 0) "   Swap ${size(s.swapUsedKb)}" else "", samples.map { it.mem })
  }
  Card(Modifier.fillMaxWidth(), stringResource(R.string.metrics_history), actions = { Segments(listOf(0 to stringResource(R.string.set_off), 1 to "24 h", 7 to stringResource(R.string.metrics_week)), range) { range = it } }) {
    if (range > 0) {
      if (old.size < 2) Hint(stringResource(R.string.metrics_history_none))
      else Column(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s1)) {
        val from = System.currentTimeMillis() - range * 86_400_000L
        Curve(old.map { (it.at - from).toFloat() / (range * 86_400_000L) to it.cpu }, look.accent, Modifier.fillMaxWidth().height(90.dp), old.map { (it.at - from).toFloat() / (range * 86_400_000L) to it.mem }, look.ok)
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s2), verticalAlignment = Alignment.CenterVertically) {
          Dot(look.accent); Words(stringResource(R.string.metrics_cpu), size = Type.small, color = look.dim)
          Dot(look.ok); Words(stringResource(R.string.metrics_memory), size = Type.small, color = look.dim)
        }
      }
    }
  }
  Card(Modifier.fillMaxWidth(), stringResource(R.string.metrics_disks)) {
    for (d in s.disks) Column(Modifier.padding(horizontal = Space.s4, vertical = Space.s2), Arrangement.spacedBy(Space.s1)) {
      Row { Words(d.mount, Modifier.weight(1f)); Words("${size(d.usedKb)} / ${size(d.totalKb)}  ·  %.0f %%".format(d.part * 100), color = look.dim, size = Type.small) }
      Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(look.fg.copy(alpha = .10f))) {
        Box(Modifier.fillMaxWidth(d.part.coerceIn(0f, 1f)).fillMaxHeight().clip(CircleShape).background(if (d.part > .92f) look.error else if (d.part > .8f) look.warn else look.accent))
      }
    }
    Line()
    Row(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s4)) {
      fun speed(v: Float?) = if (v == null) "–" else Formatter.formatShortFileSize(context, v.toLong()) + "/s"
      Words("↓ ${speed(s.down)}   ↑ ${speed(s.up)}", Modifier.weight(1f))
      Words(stringResource(R.string.metrics_up, DateUtils.formatElapsedTime(s.uptime % 86_400).let { t -> if (s.uptime >= 86_400) "${s.uptime / 86_400} d $t" else t }), color = look.dim)
    }
  }
  Card(Modifier.fillMaxWidth(), stringResource(R.string.metrics_processes)) {
    for (p in s.processes.take(20)) Row(Modifier.fillMaxWidth().height(32.dp).press { ending = p }.padding(horizontal = Space.s4), Arrangement.spacedBy(Space.s3), Alignment.CenterVertically) {
      Words("${p.pid}", Modifier.width(64.dp), size = Type.small, color = look.dim)
      Words(p.name, Modifier.weight(1f))
      Words("%.1f %%".format(p.cpu), Modifier.width(64.dp), size = Type.small)
      Words(size(p.memKb), Modifier.width(72.dp), size = Type.small, color = look.dim)
    }
  }
  ending?.let { p ->
    FloatingWindow("${p.name} (${p.pid})", { ending = null }, width = 320.dp) {
      MenuRow(Icons.X, stringResource(R.string.process_end)) { ending = null; doing.run { metrics.end(p, false) } }
      MenuRow(Icons.Alert, stringResource(R.string.process_kill), danger = true) { ending = null; doing.run { metrics.end(p, true) } }
    }
  }
}

@Composable
private fun Gauge(modifier: Modifier, name: String, value: String, more: String, values: List<Float?>) = Card(modifier) {
  Column(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s1)) {
    Row(verticalAlignment = Alignment.CenterVertically) { Words(name, Modifier.weight(1f), color = look.dim); Words(value, size = Type.title, strong = true) }
    Curve(values.mapIndexed { i, v -> (i + 90 - values.size) / 89f to v }, look.accent, Modifier.fillMaxWidth().height(56.dp))
    Words(more, size = Type.small, color = look.dim)
  }
}

/** Values from 0 to 100 over a time from 0 to 1, with a gap where a stretch is missing. */
@Composable
private fun Curve(points: List<Pair<Float, Float?>>, color: Color, modifier: Modifier, second: List<Pair<Float, Float?>> = emptyList(), secondColor: Color = color) {
  val grid = look.fg.copy(alpha = .08f)
  Canvas(modifier) {
    for (i in 0..2) drawLine(grid, Offset(0f, size.height * i / 2), Offset(size.width, size.height * i / 2), 1f)
    for ((list, ink) in listOf(second to secondColor, points to color)) {
      val path = Path()
      var before = -1f
      for ((x, v) in list) {
        if (v == null) { before = -1f; continue }
        val y = size.height * (1 - v.coerceIn(0f, 100f) / 100)
        if (before < 0 || x - before > .03f) path.moveTo(x * size.width, y) else path.lineTo(x * size.width, y)
        before = x
      }
      drawPath(path, ink, style = Stroke(2.dp.toPx()))
    }
  }
}

// Tunnels

@Composable
private fun ColumnScope.TunnelsTool(app: VitroDeskApp, hosts: List<Host>) {
  val scope = rememberCoroutineScope()
  var editing by remember { mutableStateOf<Pair<Host?, Tunnel?>?>(null) }
  val change = { host: Host, next: List<Tunnel> -> scope.launch { app.hosts.setTunnels(host, next) }; Unit }
  Card(Modifier.fillMaxWidth(), stringResource(R.string.tool_tunnels), actions = { if (hosts.isNotEmpty()) IconButton(Icons.Plus, stringResource(R.string.tunnel_add)) { editing = null to null } }) {
    Hint(stringResource(R.string.tunnel_hint))
    for (host in hosts) for (t in host.tunnels) {
      Line()
      val state = app.tunnels.entries[t.key(host)]?.state
      val flip = { if (state == null || state is Tunnels.State.Failed) app.tunnels.start(host, t) else app.tunnels.stop(host, t) }
      Row(Modifier.fillMaxWidth().height(60.dp).onRightClick { editing = host to t }.press(onClick = flip).padding(start = Space.s4, end = Space.s1), Arrangement.spacedBy(Space.s3), Alignment.CenterVertically) {
        Dot(when (state) { Tunnels.State.Running -> look.ok; Tunnels.State.Connecting -> look.warn; is Tunnels.State.Failed -> look.error; null -> look.dim })
        Column(Modifier.weight(1f)) {
          Words(
            when (t.mode) {
              Tunnel.Mode.LOCAL -> stringResource(R.string.tunnel_local_line, t.port, "${t.target}:${t.targetPort}")
              Tunnel.Mode.REMOTE -> stringResource(R.string.tunnel_remote_line, "${t.target}:${t.targetPort}", t.port)
              Tunnel.Mode.SOCKS -> stringResource(R.string.tunnel_socks_line, t.port)
            },
          )
          Words(host.title + if (state is Tunnels.State.Failed) "  ·  " + explain(state.error) else "", size = Type.small, color = if (state is Tunnels.State.Failed) look.error else look.dim)
        }
        de.feldlicht.vitrodesk.ui.Switch(state != null && state !is Tunnels.State.Failed)
        IconButton(Icons.Pencil, stringResource(R.string.edit)) { editing = host to t }
      }
    }
  }
  editing?.let { (host, tunnel) ->
    TunnelForm(hosts, host, tunnel, { editing = null }, onRemove = { editing = null; if (host != null && tunnel != null) { app.tunnels.stop(host, tunnel); change(host, host.tunnels - tunnel) } }) { on, next ->
      editing = null
      if (host != null && tunnel != null) { app.tunnels.stop(host, tunnel); change(on, on.tunnels.map { if (it == tunnel) next else it }) } else change(on, on.tunnels + next)
      app.tunnels.start(on, next)
    }
  }
}

@Composable
private fun TunnelForm(hosts: List<Host>, host: Host?, tunnel: Tunnel?, onClose: () -> Unit, onRemove: () -> Unit, onSave: (Host, Tunnel) -> Unit) {
  var on by remember { mutableStateOf(host ?: hosts.first()) }
  var t by remember { mutableStateOf(tunnel ?: Tunnel()) }
  var picking by remember { mutableStateOf(false) }
  @Composable fun Port(value: Int, label: String, change: (Int) -> Unit) =
    Field(value.takeIf { it > 0 }?.toString().orEmpty(), { typed -> change(typed.filter(Char::isDigit).take(5).toIntOrNull() ?: 0) }, label, Modifier.width(110.dp), numbers = true)
  FloatingWindow(stringResource(if (tunnel == null) R.string.tunnel_add else R.string.tunnel_edit), onClose, Place.CENTER, 480.dp) {
    Column(Modifier.height(300.dp).padding(Space.s4), Arrangement.spacedBy(Space.s3)) {
      Button(on.title, Modifier.fillMaxWidth(), icon = HostLook.icon(on.icon), enabled = host == null) { picking = true }
      Segments(listOf(Tunnel.Mode.LOCAL to stringResource(R.string.tunnel_local), Tunnel.Mode.REMOTE to stringResource(R.string.tunnel_remote), Tunnel.Mode.SOCKS to "SOCKS"), t.mode) { t = t.copy(mode = it) }
      Words(stringResource(when (t.mode) { Tunnel.Mode.LOCAL -> R.string.tunnel_local_hint; Tunnel.Mode.REMOTE -> R.string.tunnel_remote_hint; Tunnel.Mode.SOCKS -> R.string.tunnel_socks_hint }), size = Type.small, color = look.dim, lines = 3)
      Row(horizontalArrangement = Arrangement.spacedBy(Space.s2), verticalAlignment = Alignment.CenterVertically) {
        Words(stringResource(R.string.tunnel_here), Modifier.weight(1f)); Port(t.port, "8080") { t = t.copy(port = it) }
      }
      if (t.mode != Tunnel.Mode.SOCKS) Row(horizontalArrangement = Arrangement.spacedBy(Space.s2)) {
        Field(t.target, { t = t.copy(target = it) }, "127.0.0.1", Modifier.weight(1f)); Port(t.targetPort, "80") { t = t.copy(targetPort = it) }
      }
    }
    Toggle(stringResource(R.string.tunnel_auto), t.autoStart) { t = t.copy(autoStart = it) }
    WindowButtons {
      if (tunnel != null) Button(stringResource(R.string.delete), kind = Kind.DANGER, onClick = onRemove)
      Box(Modifier.weight(1f))
      Button(stringResource(R.string.cancel), onClick = onClose)
      Button(stringResource(R.string.save), kind = Kind.PRIMARY, enabled = t.valid) { onSave(on, t) }
    }
  }
  if (picking) FloatingWindow(stringResource(R.string.tool_host), { picking = false }) { for (h in hosts) MenuRow(HostLook.icon(h.icon), h.title) { picking = false; on = h } }
}

// Wake-on-LAN

@Composable
private fun ColumnScope.WakeTool(app: VitroDeskApp, hosts: List<Host>) = Card(Modifier.fillMaxWidth(), stringResource(R.string.tool_wake)) {
  Hint(stringResource(R.string.wake_hint))
  for (host in hosts.filter { it.mac != null }) {
    Line()
    Row(Modifier.fillMaxWidth().height(Size.row).padding(start = Space.s4, end = Space.s2), Arrangement.spacedBy(Space.s3), Alignment.CenterVertically) {
      Glyph(HostLook.icon(host.icon), color = HostLook.color(host.color) ?: look.dim)
      Column(Modifier.weight(1f)) { Words(host.title); Words(host.mac.orEmpty(), size = Type.small, color = look.dim) }
      Button(stringResource(R.string.wake), icon = Icons.Zap) { app.wake(host) }
    }
  }
}

// Snippets

@Composable
internal fun rememberSnippets(app: VitroDeskApp): List<Snippet>? {
  val version by app.database.changes.collectAsState()
  var all by remember { mutableStateOf<List<Snippet>?>(null) }
  LaunchedEffect(version) { all = runCatching { app.snippets.all() }.getOrDefault(emptyList()) }
  return all
}

internal fun Snippet.matches(words: String) = words.trim().split(' ').all { w -> listOf(name, content, description.orEmpty(), folder.orEmpty()).any { it.contains(w, ignoreCase = true) } }

@Composable
internal fun SnippetRow(s: Snippet, modifier: Modifier, actions: @Composable RowScope.() -> Unit) =
  Row(Modifier.fillMaxWidth().height(Size.row).then(modifier).padding(start = Space.s4, end = Space.s1), Arrangement.spacedBy(Space.s3), Alignment.CenterVertically) {
    Glyph(if (s.isNote) Icons.Note else Icons.Code, color = look.dim)
    Column(Modifier.weight(1f)) {
      Words(s.name)
      Words(s.description?.ifBlank { null } ?: s.content.lineSequence().first(), size = Type.small, color = look.dim)
    }
    actions()
  }

@Composable
private fun ColumnScope.SnippetsTool(app: VitroDeskApp, hosts: List<Host>, onActions: (@Composable RowScope.() -> Unit) -> Unit) {
  val all = rememberSnippets(app)
  val scope = rememberCoroutineScope()
  val context = LocalContext.current
  var editing by remember { mutableStateOf<Snippet?>(null) }
  var running by remember { mutableStateOf<Snippet?>(null) }
  var menu by remember { mutableStateOf<Snippet?>(null) }
  var filter by remember { mutableStateOf("") }
  var more by remember { mutableStateOf(false) }
  var note by remember { mutableStateOf<String?>(null) }
  val done = stringResource(R.string.saved)
  val bad = stringResource(R.string.snippets_bad)
  val resources = androidx.compose.ui.platform.LocalResources.current
  val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
    if (uri != null) scope.launch { runCatching { val text = app.snippets.export(); withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } } }.onSuccess { note = done }.onFailure { note = it.message } }
  }
  val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) scope.launch {
      runCatching { app.snippets.import(withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() } }) }
        .onSuccess { note = if (it == null) bad else resources.getQuantityString(R.plurals.snippets_added, it, it) }.onFailure { note = it.message }
    }
  }
  LaunchedEffect(Unit) { onActions { IconButton(Icons.More, stringResource(R.string.more)) { more = true }; Button(stringResource(R.string.snippet_add), icon = Icons.Plus, kind = Kind.PRIMARY) { editing = Snippet() } } }
  Card(Modifier.fillMaxWidth()) {
    Field(filter, { filter = it }, stringResource(R.string.filter), Modifier.fillMaxWidth().padding(Space.s2), Icons.Search)
    note?.let { Row(Modifier.padding(start = Space.s4), verticalAlignment = Alignment.CenterVertically) { Words(it, Modifier.weight(1f), lines = 3); IconButton(Icons.X, stringResource(R.string.close)) { note = null } } }
    val shown = all.orEmpty().filter { filter.isBlank() || it.matches(filter) }
    if (all != null && shown.isEmpty()) Hint(stringResource(if (all.isEmpty()) R.string.snippets_none_here else R.string.hosts_no_match))
    for ((folder, members) in shown.groupBy { it.folder }.toSortedMap(nullsFirst(String.CASE_INSENSITIVE_ORDER))) {
      if (folder != null) Words(folder, Modifier.padding(start = Space.s4, top = Space.s3, bottom = Space.s1), size = Type.small, color = look.dim, strong = true)
      for (s in members) SnippetRow(s, Modifier.onRightClick { menu = s }.press { editing = s }) {
        if (!s.isNote) IconButton(Icons.Play, stringResource(R.string.snippet_run_on)) { running = s }
        IconButton(Icons.More, stringResource(R.string.more)) { menu = s }
      }
    }
  }
  if (more) FloatingWindow(stringResource(R.string.snippets), { more = false }, width = 280.dp) {
    MenuRow(Icons.Upload, stringResource(R.string.import_file)) { more = false; load.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }
    MenuRow(Icons.Download, stringResource(R.string.export_file)) { more = false; save.launch("vitrodesk-snippets.json") }
  }
  menu?.let { s ->
    FloatingWindow(s.name, { menu = null }, width = 280.dp) {
      if (!s.isNote) MenuRow(Icons.Play, stringResource(R.string.snippet_run_on)) { menu = null; running = s }
      MenuRow(Icons.Pencil, stringResource(R.string.edit)) { menu = null; editing = s }
      MenuRow(Icons.Copy, stringResource(R.string.copy)) { menu = null; context.copyText(s.content) }
      MenuRow(Icons.Duplicate, stringResource(R.string.snippet_again)) { menu = null; editing = s.copy(id = 0) }
      MenuRow(Icons.Trash, stringResource(R.string.delete), danger = true) { menu = null; scope.launch { app.snippets.remove(s.id) } }
    }
  }
  editing?.let { SnippetForm(it, all.orEmpty().mapNotNull { s -> s.folder }.distinct(), { editing = null }) { s -> editing = null; scope.launch { app.snippets.save(s) } } }
  running?.let { RunWindow(app, it, hosts) { running = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SnippetForm(start: Snippet, folders: List<String>, onClose: () -> Unit, onSave: (Snippet) -> Unit) {
  var s by remember { mutableStateOf(start) }
  FloatingWindow(stringResource(if (start.id == 0L) R.string.snippet_add else R.string.snippet_edit), onClose, Place.CENTER, 560.dp) {
    Column(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s2)) {
      Field(s.name, { s = s.copy(name = it) }, stringResource(R.string.login_name), Modifier.fillMaxWidth())
      Field(s.content, { s = s.copy(content = it) }, stringResource(R.string.snippet_content), Modifier.fillMaxWidth(), lines = 10)
      Words(stringResource(R.string.snippet_places), size = Type.small, color = look.dim, lines = 3)
      Field(s.description.orEmpty(), { s = s.copy(description = it) }, stringResource(R.string.snippet_description), Modifier.fillMaxWidth())
      Field(s.folder.orEmpty(), { s = s.copy(folder = it) }, stringResource(R.string.host_folder), Modifier.fillMaxWidth())
      if (folders.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s1), verticalArrangement = Arrangement.spacedBy(Space.s1)) { for (f in folders) Pick(f, f == s.folder) { s = s.copy(folder = if (f == s.folder) "" else f) } }
    }
    Toggle(stringResource(R.string.snippet_note), s.isNote, stringResource(R.string.snippet_note_hint)) { s = s.copy(isNote = it) }
    WindowButtons {
      Button(stringResource(R.string.cancel), onClick = onClose)
      Button(stringResource(R.string.save), kind = Kind.PRIMARY, enabled = s.name.isNotBlank() && s.content.isNotBlank()) { onSave(s) }
    }
  }
}

/** Runs one snippet on several servers at once and shows what each of them said. */
@Composable
private fun RunWindow(app: VitroDeskApp, snippet: Snippet, hosts: List<Host>, onClose: () -> Unit) {
  val scope = rememberCoroutineScope()
  var chosen by remember { mutableStateOf(snippet.hosts.toSet() intersect hosts.map { it.id }.toSet()) }
  var asking by remember { mutableStateOf(false) }
  var started by remember { mutableStateOf(false) }
  val results = remember { mutableStateMapOf<Long, Result<Remote.Output>>() }
  var reading by remember { mutableStateOf<Pair<String, String>?>(null) }
  fun run(values: Map<String, String>) {
    started = true
    results.clear()
    scope.launch {
      app.snippets.save(snippet.copy(hosts = chosen.toList()))
      for (host in hosts.filter { it.id in chosen }) launch {
        val remote = Remote(host, app.connector)
        try { results[host.id] = runCatching { remote.raw(snippet.textFor(host, values), seconds = 300) } } finally { app.later { remote.close() } }
      }
    }
  }
  FloatingWindow(snippet.name, onClose, Place.CENTER, 460.dp) {
    for (h in hosts) if (!started || h.id in chosen) {
      val result = results[h.id]
      val text = result?.fold({ it.all }, { null })
      val error = result?.exceptionOrNull()?.let { explain(it) }
      Row(
        Modifier.fillMaxWidth().height(Size.row).press(enabled = !started || result != null) { if (!started) chosen = if (h.id in chosen) chosen - h.id else chosen + h.id else reading = h.title to (text ?: error.orEmpty()) }.padding(horizontal = Space.s4),
        Arrangement.spacedBy(Space.s3), Alignment.CenterVertically,
      ) {
        if (!started) Glyph(if (h.id in chosen) Icons.Check else HostLook.icon(h.icon), color = if (h.id in chosen) look.accent else look.dim)
        else Dot(if (result == null) look.dim else if (result.getOrNull()?.code == 0) look.ok else look.error)
        Column(Modifier.weight(1f)) {
          Words(h.title)
          if (started) Words(if (result == null) stringResource(R.string.snippet_running) else (text ?: error).orEmpty().trim().lineSequence().first().ifEmpty { stringResource(R.string.snippet_no_output) }, size = Type.small, color = look.dim)
        }
      }
    }
    WindowButtons {
      Button(stringResource(R.string.close), onClick = onClose)
      if (!started) Button(stringResource(R.string.snippet_run), kind = Kind.PRIMARY, enabled = chosen.isNotEmpty()) { if (snippet.inputs.isEmpty()) run(emptyMap()) else asking = true }
    }
  }
  if (asking) InputsWindow(snippet, { asking = false }) { asking = false; run(it) }
  reading?.let { (title, text) -> TextWindow(title, text) { reading = null } }
}
