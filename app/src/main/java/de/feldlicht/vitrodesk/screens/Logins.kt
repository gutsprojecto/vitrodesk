package de.feldlicht.vitrodesk.screens

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.VitroDeskApp
import de.feldlicht.vitrodesk.data.Credential
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.ssh.NewKey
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.termix_ssh_core.KeyInfo
import uniffi.termix_ssh_core.SshException
import uniffi.termix_ssh_core.inspectCertificate
import uniffi.termix_ssh_core.inspectKey

/** The saved logins, read again after every change. */
@Composable
private fun rememberLogins(app: VitroDeskApp): List<Credential> {
  val version by app.database.changes.collectAsState()
  var logins by remember { mutableStateOf(emptyList<Credential>()) }
  LaunchedEffect(version) { logins = runCatching { app.hosts.credentials() }.getOrDefault(emptyList()) }
  return logins
}

@Composable
internal fun LoginsWindow(app: VitroDeskApp, hosts: List<Host>, onClose: () -> Unit) {
  val scope = rememberCoroutineScope()
  val logins = rememberLogins(app)
  var editing by remember { mutableStateOf<Credential?>(null) }
  var removing by remember { mutableStateOf<Credential?>(null) }
  FloatingWindow(stringResource(R.string.logins), onClose, width = 420.dp) {
    Words(stringResource(R.string.logins_hint), Modifier.padding(Space.s4), size = Type.small, color = look.dim, lines = 3)
    for (login in logins) Row(
      Modifier.fillMaxWidth().height(Size.row).press { editing = login }.padding(start = Space.s4, end = Space.s1), Arrangement.spacedBy(Space.s3), Alignment.CenterVertically,
    ) {
      LoginLine(login, Modifier.weight(1f))
      IconButton(Icons.Trash, stringResource(R.string.delete)) { removing = login }
    }
    WindowButtons { Button(stringResource(R.string.login_add), icon = Icons.Plus, kind = Kind.PRIMARY) { editing = NEW } }
  }
  editing?.let { login -> LoginForm(app, login, onSaved = {}) { editing = null } }
  removing?.let { login ->
    FloatingWindow(stringResource(R.string.host_delete_title, login.name), { removing = null }) {
      Words(stringResource(R.string.login_delete_text, hosts.count { it.credentialId == login.id }), Modifier.padding(Space.s4), color = look.dim, lines = 5)
      WindowButtons {
        Button(stringResource(R.string.cancel)) { removing = null }
        Button(stringResource(R.string.delete), kind = Kind.DANGER) { removing = null; scope.launch { app.hosts.removeCredential(login.id) } }
      }
    }
  }
}

private val NEW = Credential(0, "", null, null, null, null, null)

@Composable
private fun LoginLine(login: Credential, modifier: Modifier = Modifier) = Row(modifier, Arrangement.spacedBy(Space.s3), Alignment.CenterVertically) {
  Glyph(if (login.hasKey) Icons.Key else Icons.Lock, color = look.dim)
  Column {
    Words(login.name)
    Words(listOfNotNull(login.username?.ifBlank { null }, stringResource(if (login.hasKey) R.string.host_with_key else R.string.host_with_password)).joinToString(" · "), size = Type.small, color = look.dim)
  }
}

/** Shows the picked login and opens the list of all. */
@Composable
internal fun LoginPicker(app: VitroDeskApp, value: Long?, clearable: Boolean = false, onPick: (Long?) -> Unit) {
  val logins = rememberLogins(app)
  var open by remember { mutableStateOf(false) }
  var adding by remember { mutableStateOf(false) }
  Row(
    Modifier.fillMaxWidth().height(Size.row).clip(RoundedCornerShape(Size.control)).background(look.fg.copy(alpha = .07f)).press { open = true }.padding(horizontal = Space.s3),
    Arrangement.spacedBy(Space.s2), Alignment.CenterVertically,
  ) {
    val login = logins.find { it.id == value }
    if (login != null) LoginLine(login, Modifier.weight(1f)) else Words(stringResource(R.string.host_pick_login), Modifier.weight(1f), color = look.dim)
    Glyph(Icons.ChevronDown, color = look.dim)
  }
  if (open) FloatingWindow(stringResource(R.string.logins), { open = false }) {
    if (logins.isEmpty()) Hint(stringResource(R.string.host_no_logins))
    if (clearable && value != null) MenuRow(Icons.X, stringResource(R.string.host_none)) { open = false; onPick(null) }
    for (login in logins) MenuRow(if (login.hasKey) Icons.Key else Icons.Lock, login.name) { open = false; onPick(login.id) }
    MenuRow(Icons.Plus, stringResource(R.string.login_add)) { open = false; adding = true }
  }
  if (adding) LoginForm(app, NEW, onSaved = onPick) { adding = false }
}

@Composable
private fun LoginForm(app: VitroDeskApp, login: Credential, onSaved: (Long) -> Unit, onClose: () -> Unit) {
  val scope = rememberCoroutineScope()
  var draft by remember { mutableStateOf(login) }
  var withKey by remember { mutableStateOf(login.hasKey) }
  val certificate = remember(draft.certificate) { draft.certificate.isNullOrBlank() || runCatching { inspectCertificate(draft.certificate!!.trim()) }.isSuccess }
  val valid = draft.name.isNotBlank() && if (withKey) draft.hasKey && certificate else !draft.password.isNullOrEmpty()
  FloatingWindow(stringResource(if (login.id == 0L) R.string.login_add else R.string.login_edit), onClose, Place.CENTER, 460.dp) {
    Column(Modifier.height(300.dp).padding(Space.s4), Arrangement.spacedBy(Space.s2)) {
      Field(draft.name, { draft = draft.copy(name = it) }, stringResource(R.string.login_name), Modifier.fillMaxWidth())
      Field(draft.username.orEmpty(), { draft = draft.copy(username = it) }, stringResource(R.string.host_user), Modifier.fillMaxWidth())
      Segments(listOf(false to stringResource(R.string.host_with_password), true to stringResource(R.string.host_with_key)), withKey) { withKey = it }
      if (withKey) {
        KeyFields(draft.key.orEmpty(), draft.keyPassword.orEmpty()) { key, phrase -> draft = draft.copy(key = key, keyPassword = phrase) }
        if (draft.hasKey) Field(draft.certificate.orEmpty(), { draft = draft.copy(certificate = it) }, stringResource(R.string.login_certificate), Modifier.fillMaxWidth())
      } else Field(draft.password.orEmpty(), { draft = draft.copy(password = it) }, stringResource(R.string.host_password), Modifier.fillMaxWidth(), secret = true)
    }
    WindowButtons {
      Button(stringResource(R.string.cancel), onClick = onClose)
      Button(stringResource(R.string.save), kind = Kind.PRIMARY, enabled = valid) {
        val done = if (withKey) draft.copy(password = null) else draft.copy(key = null, keyPassword = null, certificate = null)
        scope.launch { onSaved(app.hosts.saveCredential(done)); onClose() }
      }
    }
  }
}

private sealed interface KeyState {
  data object Bad : KeyState
  /** Can't be read without its passphrase. */
  data object Locked : KeyState
  data class Good(val info: KeyInfo) : KeyState
}

/** A private key: pasted, from a file or made here. Once it is there only its name shows, never the key. */
@Composable
internal fun ColumnScope.KeyFields(key: String, phrase: String, onChange: (key: String, phrase: String) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val change by rememberUpdatedState(onChange)
  var state by remember { mutableStateOf<KeyState?>(null) }
  var making by remember { mutableStateOf(false) }
  LaunchedEffect(key, phrase) {
    if (key.isBlank()) { state = null; return@LaunchedEffect }
    // A passphrase takes a while to try, so not at every letter.
    if (state != null) delay(300)
    state = withContext(Dispatchers.Default) {
      try {
        KeyState.Good(inspectKey(key, phrase.ifEmpty { null }))
      } catch (_: SshException.PassphraseRequired) {
        KeyState.Locked
      } catch (_: SshException.BadPassphrase) {
        KeyState.Locked
      } catch (_: SshException) {
        KeyState.Bad
      }
    }
  }
  val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) scope.launch {
      val text = withContext(Dispatchers.IO) {
        // A key is small. Whatever is bigger is none.
        runCatching { context.contentResolver.openInputStream(uri)!!.use { input -> ByteArray(MAX_KEY).let { String(it, 0, maxOf(0, input.readNBytesInto(it))) } } }.getOrDefault("?")
      }
      change(text.ifBlank { "?" }, "")
    }
  }

  val now = state
  if (key.isBlank() || now == KeyState.Bad) {
    Field(key, { onChange(it, phrase) }, stringResource(R.string.key_paste), Modifier.fillMaxWidth(), lines = 3)
    if (now == KeyState.Bad && key.isNotBlank()) Words(stringResource(R.string.key_bad), size = Type.small, color = look.error, lines = 2)
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s2)) {
      Button(stringResource(R.string.key_file), icon = Icons.File) { pick.launch(arrayOf("*/*")) }
      Button(stringResource(R.string.key_make), icon = Icons.Plus) { making = true }
    }
  } else if (now != null) {
    val info = (now as? KeyState.Good)?.info
    Row(verticalAlignment = Alignment.CenterVertically) {
      Column(Modifier.weight(1f)) {
        Words(info?.keyType ?: stringResource(R.string.host_with_key), strong = true)
        Words(info?.sha256 ?: stringResource(R.string.key_locked), size = Type.small, color = look.dim, lines = 2)
      }
      if (info != null) IconButton(Icons.Copy, stringResource(R.string.key_copy_public)) {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("public key", info.publicOpenssh.trim().let { if (info.comment.isBlank()) "$it vitrodesk" else it }))
      }
      IconButton(Icons.X, stringResource(R.string.host_remove)) { onChange("", "") }
    }
    if (now == KeyState.Locked || info?.encrypted == true) Field(phrase, { onChange(key, it) }, stringResource(R.string.host_key_password), Modifier.fillMaxWidth(), secret = true)
    else Words(stringResource(R.string.key_public_hint), size = Type.small, color = look.dim)
  }
  if (making) FloatingWindow(stringResource(R.string.key_make), { making = false }, width = 260.dp) {
    fun make(with: () -> String) { making = false; scope.launch { change(withContext(Dispatchers.Default) { with() }, "") } }
    MenuRow(Icons.Key, "Ed25519") { make(NewKey::ed25519) }
    MenuRow(Icons.Key, "ECDSA P-256") { make(NewKey::ecdsa) }
  }
}

private const val MAX_KEY = 64 * 1024

/** Fills [into] as far as the stream goes. (`readNBytes` needs a newer Android.) */
private fun java.io.InputStream.readNBytesInto(into: ByteArray): Int {
  var at = 0
  while (at < into.size) {
    val n = read(into, at, into.size - at)
    if (n < 0) break
    at += n
  }
  return at
}
