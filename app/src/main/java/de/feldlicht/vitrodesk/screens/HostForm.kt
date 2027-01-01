package de.feldlicht.vitrodesk.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.VitroDeskApp
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.data.HostDefaults
import de.feldlicht.vitrodesk.data.HostDraft
import de.feldlicht.vitrodesk.data.Target
import de.feldlicht.vitrodesk.ui.Button
import de.feldlicht.vitrodesk.ui.Field
import de.feldlicht.vitrodesk.ui.FloatingWindow
import de.feldlicht.vitrodesk.ui.Glyph
import de.feldlicht.vitrodesk.ui.IconButton
import de.feldlicht.vitrodesk.ui.Icons
import de.feldlicht.vitrodesk.ui.Kind
import de.feldlicht.vitrodesk.ui.MenuRow
import de.feldlicht.vitrodesk.ui.Place
import de.feldlicht.vitrodesk.ui.Segments
import de.feldlicht.vitrodesk.ui.Size
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.Type
import de.feldlicht.vitrodesk.ui.WindowButtons
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.look
import de.feldlicht.vitrodesk.ui.press
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.termix_ssh_core.CancelToken

private enum class Part(val label: Int) { GENERAL(R.string.host_general), MORE(R.string.host_more), WAY(R.string.host_way), TERMINAL(R.string.set_terminal), LOOK(R.string.host_look) }

/** What came out of a login that was only tried. */
private sealed interface Tried {
  data object Running : Tried
  data object Works : Tried
  data class Failed(val error: Throwable) : Tried
}

/** Adds a server, or changes [host]. [start] fills the form of a new one. */
@Composable
internal fun HostForm(app: VitroDeskApp, host: Host?, start: HostDraft? = null, onSaved: () -> Unit = {}, onClose: () -> Unit) {
  val scope = rememberCoroutineScope()
  var draft by remember { mutableStateOf(host?.let(HostDraft::of) ?: start ?: HostDraft()) }
  var port by remember { mutableStateOf(if (host == null && draft.port == 22) "" else draft.port.toString()) }
  var part by remember { mutableStateOf(Part.GENERAL) }
  var tried by remember { mutableStateOf<Tried?>(null) }
  var trying by remember { mutableStateOf<Job?>(null) }
  val hosts = rememberHosts(app)?.getOrNull().orEmpty()

  // A new server starts with what its folder says, as long as nothing else was typed.
  var defaults by remember { mutableStateOf(HostDefaults()) }
  LaunchedEffect(draft.folder) {
    if (host != null) return@LaunchedEffect
    val next = app.hosts.defaultsFor(draft.folder.trim())
    if (draft.username == defaults.username.orEmpty()) draft = draft.copy(username = next.username.orEmpty())
    val untouched = if (draft.auth == HostDraft.SAVED) draft.credentialId == defaults.credentialId else draft.auth == HostDraft.PASSWORD && draft.password.isEmpty()
    // What came from a typed address keeps its way to log in.
    if (untouched && start?.address.isNullOrEmpty()) draft = if (next.credentialId != null) draft.copy(auth = HostDraft.SAVED, credentialId = next.credentialId) else draft.copy(auth = HostDraft.PASSWORD, credentialId = null)
    defaults = next
  }
  val usualPort = defaults.port ?: 22
  val portNumber = if (port.isBlank()) usualPort else port.toIntOrNull() ?: 0
  val ready = draft.address.isNotBlank() && draft.address.trim().none { it.isWhitespace() } && portNumber in 1..65535 && draft.knockValid && draft.macValid &&
    (draft.ssh || draft.telnet.on || draft.vnc.on || host?.kind == "rdp") && (!draft.telnet.on || draft.telnet.port in 1..65535) && (!draft.vnc.on || draft.vnc.port in 1..65535) &&
    (!draft.ssh || ((draft.auth != HostDraft.SAVED || draft.credentialId != null) && (draft.auth != HostDraft.KEY || draft.key.isNotBlank())))
  val change = { next: HostDraft -> draft = next; if (tried != Tried.Running) tried = null }

  FloatingWindow(stringResource(if (host == null) R.string.hosts_add else R.string.host_edit), onClose, Place.CENTER, 560.dp) {
    Column(Modifier.fillMaxWidth().padding(start = Space.s4, end = Space.s4, top = Space.s3)) { Segments(Part.entries.map { it to stringResource(it.label) }, part, scroll = true) { part = it } }
    // Always as high, so the window stays where it is.
    Column(Modifier.height(360.dp).verticalScroll(rememberScrollState()).padding(Space.s4), Arrangement.spacedBy(Space.s2)) {
      when (part) {
        Part.GENERAL -> General(app, draft, port, usualPort, change) { port = it; if (tried != Tried.Running) tried = null }
        Part.MORE -> More(draft, change)
        Part.WAY -> Way(draft, hosts.filter { it.withSsh && it.type == "ssh" && it.id != host?.id }, change)
        Part.TERMINAL -> Shell(app, draft, change)
        Part.LOOK -> Look(draft, hosts.mapNotNull { it.folder }.distinct().sortedWith(String.CASE_INSENSITIVE_ORDER), change)
      }
    }
    // Its room is always there, too.
    Row(Modifier.fillMaxWidth().height(40.dp).padding(horizontal = Space.s4), Arrangement.spacedBy(Space.s2), Alignment.CenterVertically) {
      when (val t = tried) {
        null -> {}
        Tried.Running -> Words(stringResource(R.string.host_testing), color = look.dim)
        Tried.Works -> { Glyph(Icons.Check, color = look.accent); Words(stringResource(R.string.host_test_ok)) }
        is Tried.Failed -> Words(explain(t.error), size = Type.small, color = look.error, lines = 2)
      }
    }
    WindowButtons {
      Button(stringResource(R.string.host_test), enabled = ready && draft.ssh) {
        trying?.cancel()
        tried = Tried.Running
        trying = scope.launch {
          tried = try {
            tryLogin(app, draft.copy(port = portNumber).toHost(host))
            Tried.Works
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            Tried.Failed(e)
          }
        }
      }
      Box(Modifier.weight(1f))
      Button(stringResource(R.string.cancel), onClick = onClose)
      Button(stringResource(R.string.save), kind = Kind.PRIMARY, enabled = ready) {
        scope.launch {
          try {
            app.hosts.save(host?.id, draft.copy(port = portNumber))
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            tried = Tried.Failed(e)
            return@launch
          }
          onSaved()
          onClose()
        }
      }
    }
  }
}

private suspend fun tryLogin(app: VitroDeskApp, host: Host) {
  val cancel = CancelToken()
  try {
    val chain = app.connector.open(host, cancel)
    withContext(NonCancellable) { chain.close() }
  } finally {
    cancel.cancel()
    cancel.destroy()
  }
}

@Composable
private fun ColumnScope.General(app: VitroDeskApp, draft: HostDraft, port: String, usualPort: Int, change: (HostDraft) -> Unit, onPort: (String) -> Unit) {
  Field(draft.name, { change(draft.copy(name = it)) }, stringResource(R.string.host_name), Modifier.fillMaxWidth())
  Row(horizontalArrangement = Arrangement.spacedBy(Space.s2)) {
    Field(
      draft.address,
      { typed ->
        // user@host:port fills all three fields.
        val target = Target.parse(typed)?.takeIf { it.user != null && it.port != null }
        if (target == null) change(draft.copy(address = typed)) else { change(draft.copy(address = target.address, username = target.user!!)); onPort(target.port.toString()) }
      },
      stringResource(R.string.host_address), Modifier.weight(1f),
    )
    Field(port, onPort, usualPort.toString(), Modifier.width(96.dp), numbers = true)
  }
  if (!draft.ssh) return Words(stringResource(R.string.host_no_ssh), Modifier.padding(top = Space.s2), color = look.dim, lines = 3)
  Field(draft.username, { change(draft.copy(username = it)) }, stringResource(R.string.host_user), Modifier.fillMaxWidth())
  Segments(
    listOf(HostDraft.PASSWORD to stringResource(R.string.host_with_password), HostDraft.KEY to stringResource(R.string.host_with_key), HostDraft.SAVED to stringResource(R.string.host_with_login)),
    draft.auth,
  ) { change(draft.copy(auth = it)) }
  when (draft.auth) {
    HostDraft.PASSWORD -> Field(draft.password, { change(draft.copy(password = it)) }, stringResource(R.string.host_password_ask), Modifier.fillMaxWidth(), secret = true)
    HostDraft.KEY -> KeyFields(draft.key, draft.keyPassword) { key, phrase -> change(draft.copy(key = key, keyPassword = phrase)) }
    HostDraft.SAVED -> LoginPicker(app, draft.credentialId) { change(draft.copy(credentialId = it)) }
  }
}

/** The ways in beside SSH, and SSH itself for a device that has none. */
@Composable
private fun ColumnScope.More(draft: HostDraft, change: (HostDraft) -> Unit) {
  Toggle("SSH", draft.ssh, stringResource(R.string.host_ssh_hint), inset = false) { change(draft.copy(ssh = it)) }
  WayIn("VNC", stringResource(R.string.host_vnc_hint), draft.vnc) { change(draft.copy(vnc = it)) }
  WayIn("Telnet", stringResource(R.string.host_telnet_hint), draft.telnet) { change(draft.copy(telnet = it)) }
}

@Composable
private fun ColumnScope.WayIn(name: String, hint: String, way: HostDraft.Way, change: (HostDraft.Way) -> Unit) {
  Toggle(name, way.on, hint, inset = false) { change(way.copy(on = it)) }
  if (way.on) Row(horizontalArrangement = Arrangement.spacedBy(Space.s2)) {
    Field(way.user, { change(way.copy(user = it)) }, stringResource(R.string.host_user), Modifier.weight(1f))
    Field(way.password, { change(way.copy(password = it)) }, stringResource(R.string.host_password), Modifier.weight(1f), secret = true)
    Field(way.port.takeIf { it > 0 }?.toString().orEmpty(), { typed -> change(way.copy(port = typed.filter(Char::isDigit).take(5).toIntOrNull() ?: 0)) }, stringResource(R.string.host_port), Modifier.width(96.dp), numbers = true)
  }
}

/** What happens in a new terminal of the server. */
@Composable
private fun ColumnScope.Shell(app: VitroDeskApp, draft: HostDraft, change: (HostDraft) -> Unit) {
  Words(stringResource(R.string.host_sudo), strong = true)
  Field(draft.sudoPassword, { change(draft.copy(sudoPassword = it)) }, stringResource(R.string.host_sudo_hint), Modifier.fillMaxWidth(), secret = true)
  Toggle(stringResource(R.string.host_tmux), draft.autoTmux, stringResource(R.string.host_tmux_hint), inset = false) { change(draft.copy(autoTmux = it)) }
  if (draft.autoTmux) Toggle(stringResource(R.string.host_tmux_ask), draft.askTmux, inset = false) { change(draft.copy(askTmux = it)) }
  val snippets = rememberSnippets(app).orEmpty().filter { !it.isNote && it.inputs.isEmpty() }
  val chosen = snippets.find { it.syncId == draft.startSnippet || it.id.toString() == draft.startSnippet }
  var picking by remember { mutableStateOf(false) }
  Row(Modifier.padding(top = Space.s2), Arrangement.spacedBy(Space.s2), Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Words(stringResource(R.string.host_start), strong = true)
      Words(stringResource(R.string.host_start_hint), size = Type.small, color = look.dim, lines = 2)
    }
    if (draft.startSnippet != null) IconButton(Icons.X, stringResource(R.string.host_remove)) { change(draft.copy(startSnippet = null)) }
    Button(chosen?.name ?: stringResource(R.string.host_none), enabled = snippets.isNotEmpty()) { picking = true }
  }
  if (picking) FloatingWindow(stringResource(R.string.host_start), { picking = false }) {
    for (s in snippets) MenuRow(Icons.Play, s.name) { picking = false; change(draft.copy(startSnippet = s.syncId.ifEmpty { s.id.toString() })) }
  }
}

@Composable
private fun ColumnScope.Way(draft: HostDraft, others: List<Host>, change: (HostDraft) -> Unit) {
  var adding by remember { mutableStateOf(false) }
  Row(verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Words(stringResource(R.string.host_jumps), strong = true)
      Words(stringResource(R.string.host_jumps_hint), size = Type.small, color = look.dim)
    }
    Button(stringResource(R.string.host_jump_add), icon = Icons.Plus, enabled = others.any { it.id !in draft.jumps }) { adding = true }
  }
  draft.jumps.forEachIndexed { i, id ->
    Row(Modifier.fillMaxWidth().height(40.dp), Arrangement.spacedBy(Space.s2), Alignment.CenterVertically) {
      Words("${i + 1}.", color = look.dim)
      Words(others.find { it.id == id }?.title ?: stringResource(R.string.host_jump_gone), Modifier.weight(1f))
      if (i > 0) IconButton(Icons.ArrowUp, stringResource(R.string.host_up)) { change(draft.copy(jumps = draft.jumps.toMutableList().apply { add(i - 1, removeAt(i)) })) }
      IconButton(Icons.X, stringResource(R.string.host_remove)) { change(draft.copy(jumps = draft.jumps - id)) }
    }
  }
  if (adding) FloatingWindow(stringResource(R.string.host_jumps), { adding = false }) {
    for (h in others) if (h.id !in draft.jumps) MenuRow(HostLook.icon(h.icon), h.title) { adding = false; change(draft.copy(jumps = draft.jumps + h.id)) }
  }

  Words(stringResource(R.string.host_proxy), Modifier.padding(top = Space.s2), strong = true)
  if (draft.proxyChain) Words(stringResource(R.string.host_proxy_chain), color = look.dim, size = Type.small, lines = 3)
  else {
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s2)) {
      Field(draft.proxyAddress, { change(draft.copy(proxyAddress = it)) }, stringResource(R.string.host_address), Modifier.weight(1f))
      Field(draft.proxyPort.takeIf { it > 0 }?.toString().orEmpty(), { typed -> change(draft.copy(proxyPort = typed.filter(Char::isDigit).take(5).toIntOrNull()?.coerceAtMost(65535) ?: 0)) }, "1080", Modifier.width(96.dp), numbers = true)
    }
    if (draft.proxyAddress.isNotBlank()) Row(horizontalArrangement = Arrangement.spacedBy(Space.s2)) {
      Field(draft.proxyUser, { change(draft.copy(proxyUser = it)) }, stringResource(R.string.host_user), Modifier.weight(1f))
      Field(draft.proxyPassword, { change(draft.copy(proxyPassword = it)) }, stringResource(R.string.host_password), Modifier.weight(1f), secret = true)
    }
  }

  Words(stringResource(R.string.host_knock), Modifier.padding(top = Space.s2), strong = true)
  Field(draft.knock, { change(draft.copy(knock = it)) }, stringResource(R.string.host_knock_hint), Modifier.fillMaxWidth())
  Words(stringResource(R.string.host_mac), Modifier.padding(top = Space.s2), strong = true)
  Field(draft.mac, { change(draft.copy(mac = it)) }, stringResource(R.string.host_mac_hint), Modifier.fillMaxWidth())
  Words(stringResource(R.string.host_env), Modifier.padding(top = Space.s2), strong = true)
  Field(draft.environment, { change(draft.copy(environment = it)) }, stringResource(R.string.host_env_hint), Modifier.fillMaxWidth(), lines = 5)
  Row(Modifier.padding(top = Space.s2), Arrangement.spacedBy(Space.s2), Alignment.CenterVertically) {
    Column(Modifier.weight(1f)) {
      Words(stringResource(R.string.host_keepalive), strong = true)
      Words(stringResource(R.string.host_keepalive_hint), size = Type.small, color = look.dim)
    }
    Field(draft.keepalive.toString(), { typed -> change(draft.copy(keepalive = typed.filter(Char::isDigit).take(5).toIntOrNull()?.coerceAtMost(86_400) ?: 0)) }, "0", Modifier.width(96.dp), numbers = true)
  }
  Toggle(stringResource(R.string.host_old), draft.oldAlgorithms, stringResource(R.string.host_old_hint), inset = false) { change(draft.copy(oldAlgorithms = it)) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Look(draft: HostDraft, folders: List<String>, change: (HostDraft) -> Unit) {
  Field(draft.folder, { change(draft.copy(folder = it)) }, stringResource(R.string.host_folder), Modifier.fillMaxWidth())
  if (folders.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s1), verticalArrangement = Arrangement.spacedBy(Space.s1)) {
    for (folder in folders) Pick(folder, folder == draft.folder) { change(draft.copy(folder = if (folder == draft.folder) "" else folder)) }
  }
  var tags by remember { mutableStateOf(draft.tags.joinToString(", ")) }
  Field(tags, { typed -> tags = typed; change(draft.copy(tags = typed.split(',').map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.distinct())) }, stringResource(R.string.host_tags), Modifier.fillMaxWidth())
  Field(draft.notes, { change(draft.copy(notes = it)) }, stringResource(R.string.host_notes), Modifier.fillMaxWidth(), lines = 5)
  Words(stringResource(R.string.host_color), Modifier.padding(top = Space.s2), strong = true)
  FlowRow {
    Swatch(look.dim, stringResource(R.string.host_none), draft.color == null, dot = true) { change(draft.copy(color = null)) }
    for (hex in HostLook.colors) Swatch(HostLook.color(hex)!!, hex, draft.color.equals(hex, ignoreCase = true)) { change(draft.copy(color = hex)) }
  }
  Words(stringResource(R.string.host_icon), Modifier.padding(top = Space.s2), strong = true)
  FlowRow {
    for ((name, icon) in HostLook.icons) {
      val on = HostLook.icon(draft.icon) === icon
      Box(
        Modifier.size(Size.touch).clip(CircleShape).border(2.dp, if (on) look.fg else Color.Transparent, CircleShape).press(name) { change(draft.copy(icon = name)) },
        Alignment.Center,
      ) { Glyph(icon, color = if (on) HostLook.color(draft.color) ?: look.fg else look.dim) }
    }
  }
}

/** What new servers start with, in one [folder] or in all of them. */
@Composable
internal fun DefaultsWindow(app: VitroDeskApp, folder: String?, onClose: () -> Unit) {
  val scope = rememberCoroutineScope()
  var loaded by remember { mutableStateOf(false) }
  var user by remember { mutableStateOf("") }
  var port by remember { mutableStateOf("") }
  var login by remember { mutableStateOf<Long?>(null) }
  LaunchedEffect(folder) {
    val saved = app.hosts.defaults(folder)
    user = saved.username.orEmpty(); port = saved.port?.toString().orEmpty(); login = saved.credentialId
    loaded = true
  }
  val valid = loaded && (port.isBlank() || port.toIntOrNull() in 1..65535)
  FloatingWindow(if (folder == null) stringResource(R.string.hosts_defaults) else stringResource(R.string.hosts_defaults_of, folder), onClose, width = 400.dp) {
    Column(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s2)) {
      Words(stringResource(R.string.hosts_defaults_hint), color = look.dim, size = Type.small, lines = 3)
      Row(horizontalArrangement = Arrangement.spacedBy(Space.s2)) {
        Field(user, { user = it }, stringResource(R.string.host_user), Modifier.weight(1f))
        Field(port, { port = it }, stringResource(R.string.host_port), Modifier.width(96.dp), numbers = true)
      }
      LoginPicker(app, login, clearable = true) { login = it }
    }
    WindowButtons {
      Button(stringResource(R.string.cancel), onClick = onClose)
      Button(stringResource(R.string.save), kind = Kind.PRIMARY, enabled = valid) {
        scope.launch { app.hosts.setDefaults(folder, HostDefaults(user, port.toIntOrNull(), login)); onClose() }
      }
    }
  }
}
