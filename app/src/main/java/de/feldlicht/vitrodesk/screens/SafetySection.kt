package de.feldlicht.vitrodesk.screens

import de.feldlicht.vitrodesk.ui.Place
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.VitroDeskApp
import de.feldlicht.vitrodesk.data.AppLock
import de.feldlicht.vitrodesk.data.BadBackup
import de.feldlicht.vitrodesk.data.Backups
import de.feldlicht.vitrodesk.data.HostFile
import de.feldlicht.vitrodesk.data.HostFiles
import de.feldlicht.vitrodesk.ui.Button
import de.feldlicht.vitrodesk.ui.Card
import de.feldlicht.vitrodesk.ui.Field
import de.feldlicht.vitrodesk.ui.FloatingWindow
import de.feldlicht.vitrodesk.ui.Icons
import de.feldlicht.vitrodesk.ui.Kind
import de.feldlicht.vitrodesk.ui.Line
import de.feldlicht.vitrodesk.ui.MenuRow
import de.feldlicht.vitrodesk.ui.Segments
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.WindowButtons
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.look
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface SafetyStep {
  data object NewPin : SafetyStep
  data object OtherPin : SafetyStep
  data object LockOff : SafetyStep
  data object Backup : SafetyStep
  data class Restore(val text: String) : SafetyStep
  data object Export : SafetyStep
  data class Import(val file: HostFile) : SafetyStep
  data object History : SafetyStep
  data object Everything : SafetyStep
  data class Note(val text: String) : SafetyStep
}

/** App Lock, and what goes into files and out of them. */
@Composable
internal fun ColumnScope.SafetySection(app: VitroDeskApp) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val lock = app.lock
  val now = app.settings.now
  var step by remember { mutableStateOf<SafetyStep?>(null) }
  val close = { step = null }
  val fingerTitle = stringResource(R.string.lock_finger)
  val cancel = stringResource(R.string.cancel)

  // Files. What is to be written waits until its place is chosen.
  var waiting by remember { mutableStateOf<String?>(null) }
  fun write(uri: Uri?) {
    val text = waiting
    waiting = null
    if (uri == null) return
    // Android ended the app while the place was chosen: the file is there and empty.
    if (text == null) { step = SafetyStep.Note(context.getString(R.string.data_not_saved)); return }
    scope.launch {
      val written = runCatching { withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) } } }
      step = SafetyStep.Note(context.getString(if (written.isSuccess) R.string.data_saved else R.string.data_not_saved))
    }
  }
  val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { write(it) }
  val createBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { write(it) }
  val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) scope.launch {
      val text = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(uri)!!.use { it.readNBytesUpTo(MAX_FILE) } }.getOrNull() }
      // Either file is recognized by what is in it.
      step = when {
        text == null -> SafetyStep.Note(context.getString(R.string.data_unreadable))
        runCatching { Backups.check(text) }.isSuccess -> SafetyStep.Restore(text)
        else -> withContext(Dispatchers.Default) { HostFiles.read(text) }?.let(SafetyStep::Import) ?: SafetyStep.Note(context.getString(R.string.data_unknown))
      }
    }
  }

  Card(Modifier.fillMaxWidth(), stringResource(R.string.lock)) {
    Toggle(stringResource(R.string.lock), lock.on, stringResource(R.string.lock_hint)) { step = if (it) SafetyStep.NewPin else SafetyStep.LockOff }
    if (lock.on) {
      Line()
      MenuRow(Icons.Key, stringResource(R.string.lock_change)) { step = SafetyStep.OtherPin }
      if (canUseFinger(context)) {
        Line()
        Toggle(fingerTitle, lock.finger) { on ->
          if (!on) lock.forgetFinger()
          else scope.launch { runCatching { askFinger(context.findActivity()!!, fingerTitle, cancel, lock.cipherToKeep())?.let(lock::keepFinger) }.onFailure { step = SafetyStep.Note(it.message ?: "$it") } }
        }
      }
      Line()
      Setting(stringResource(R.string.lock_after), below = false) {
        Segments(
          listOf(0L to stringResource(R.string.lock_now), 15_000L to "15 s", 60_000L to "1 min", 300_000L to "5 min"), now.lockAfter,
        ) { app.settings.change { copy(lockAfter = it) } }
      }
    }
    Line()
    Toggle(stringResource(R.string.lock_preview), now.hidePreview, stringResource(R.string.lock_preview_hint)) { app.settings.change { copy(hidePreview = it) } }
  }
  Card(Modifier.fillMaxWidth(), stringResource(R.string.data_backup)) {
    Words(stringResource(R.string.data_backup_hint), Modifier.padding(Space.s4), color = look.dim, lines = 4)
    Line()
    MenuRow(Icons.Upload, stringResource(R.string.data_backup_make)) { step = SafetyStep.Backup }
    MenuRow(Icons.Download, stringResource(R.string.data_backup_open)) { pick.launch(arrayOf("*/*")) }
  }
  Card(Modifier.fillMaxWidth(), stringResource(R.string.data_servers)) {
    MenuRow(Icons.FileAdd, stringResource(R.string.data_import)) { pick.launch(arrayOf("*/*")) }
    MenuRow(Icons.Share, stringResource(R.string.data_export)) { step = SafetyStep.Export }
  }
  Card(Modifier.fillMaxWidth(), stringResource(R.string.data_delete)) {
    MenuRow(Icons.History, stringResource(R.string.data_history)) { step = SafetyStep.History }
    MenuRow(Icons.Trash, stringResource(R.string.data_all), danger = true) { step = SafetyStep.Everything }
  }

  when (val s = step) {
    null -> {}
    SafetyStep.NewPin -> PinWindow(lock, stringResource(R.string.lock), old = false, new = true, close) { _, pin -> lock.setPin(pin); true }
    SafetyStep.OtherPin -> PinWindow(lock, stringResource(R.string.lock_change), old = true, new = true, close) { old, pin -> lock.check(old).also { if (it) lock.setPin(pin) } }
    SafetyStep.LockOff -> PinWindow(lock, stringResource(R.string.lock_off), old = true, new = false, close) { old, _ -> lock.check(old).also { if (it) lock.switchOff() } }
    SafetyStep.Backup -> PassphraseWindow(stringResource(R.string.data_backup_make), stringResource(R.string.data_passphrase_hint), twice = true, stringResource(R.string.save), Kind.PRIMARY, close) { passphrase ->
      waiting = app.backups.create(passphrase)
      step = null
      createBackup.launch("VitroDesk-${LocalDate.now()}.${Backups.ENDING}")
    }
    is SafetyStep.Restore -> PassphraseWindow(stringResource(R.string.data_backup_open), stringResource(R.string.data_restore_hint), twice = false, stringResource(R.string.data_restore), Kind.DANGER, close, Place.CENTER) { passphrase ->
      val dump = app.backups.open(s.text, passphrase)
      // The tabs belong to servers that are about to be others.
      app.endAll()
      app.backups.restore(dump)
      step = SafetyStep.Note(context.getString(R.string.data_restored))
    }
    SafetyStep.Export -> {
      var secrets by remember { mutableStateOf(false) }
      FloatingWindow(stringResource(R.string.data_export), close, width = 420.dp) {
        Toggle(stringResource(R.string.data_secrets), secrets, stringResource(if (secrets) R.string.data_secrets_on else R.string.data_secrets_off)) { secrets = it }
        WindowButtons {
          Button(cancel, onClick = close)
          Button(stringResource(R.string.save), kind = Kind.PRIMARY) {
            scope.launch { waiting = app.hostFiles.export(secrets); step = null; create.launch("VitroDesk-Server.json") }
          }
        }
      }
    }
    is SafetyStep.Import -> {
      var overwrite by remember { mutableStateOf(false) }
      FloatingWindow(stringResource(R.string.data_import), close, Place.CENTER, 440.dp) {
        Column(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s3)) {
          Words(stringResource(R.string.data_found, s.file.rows.size), strong = true)
          Words(s.file.rows.take(6).joinToString("\n") { row -> listOf("name", "ip").firstNotNullOfOrNull { k -> (row[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content }.orEmpty() } + if (s.file.rows.size > 6) "\n…" else "", color = look.dim, lines = 7)
        }
        Toggle(stringResource(R.string.data_overwrite), overwrite, stringResource(R.string.data_overwrite_hint)) { overwrite = it }
        WindowButtons {
          Button(cancel, onClick = close)
          Button(stringResource(R.string.data_import_do), kind = Kind.PRIMARY) {
            step = null
            scope.launch {
              step = SafetyStep.Note(
                runCatching { app.hostFiles.import(s.file, overwrite) }.fold({ context.getString(R.string.data_imported, it.added, it.changed, it.skipped, it.failed) }, { it.message ?: "$it" }),
              )
            }
          }
        }
      }
    }
    SafetyStep.History -> Sure(stringResource(R.string.data_history), stringResource(R.string.data_history_hint), close) { step = null; app.later { app.history.clear() } }
    SafetyStep.Everything -> Sure(stringResource(R.string.data_all), stringResource(R.string.data_all_hint), close) {
      step = null
      scope.launch {
        app.endAll()
        step = SafetyStep.Note(runCatching { app.backups.erase(); if (lock.on) lock.switchOff() }.fold({ context.getString(R.string.data_erased) }, { it.message ?: "$it" }))
      }
    }
    is SafetyStep.Note -> FloatingWindow(stringResource(R.string.set_safety), close, Place.CENTER, 380.dp) {
      Words(s.text, Modifier.padding(Space.s4), lines = 8)
      WindowButtons { Button(stringResource(R.string.close), kind = Kind.PRIMARY, onClick = close) }
    }
  }
}

private const val MAX_FILE = 64 * 1024 * 1024

/** The text of a file, or an error for one that is far too big. */
private fun java.io.InputStream.readNBytesUpTo(most: Int): String {
  val out = java.io.ByteArrayOutputStream()
  val part = ByteArray(64 * 1024)
  while (true) {
    val n = read(part)
    if (n < 0) return out.toString("UTF-8")
    out.write(part, 0, n)
    check(out.size() <= most) { "Too big" }
  }
}

@Composable
private fun Sure(title: String, text: String, onClose: () -> Unit, onYes: () -> Unit) = FloatingWindow(title, onClose, width = 400.dp) {
  Words(text, Modifier.padding(Space.s4), color = look.dim, lines = 6)
  WindowButtons {
    Button(stringResource(R.string.cancel), onClick = onClose)
    Button(stringResource(R.string.delete), kind = Kind.DANGER, onClick = onYes)
  }
}

/** Asks for the PIN there is, a new one twice, or both. [onDone] says whether the old one was right. */
@Composable
private fun PinWindow(lock: AppLock, title: String, old: Boolean, new: Boolean, onClose: () -> Unit, onDone: suspend (String, String) -> Boolean) {
  val scope = rememberCoroutineScope()
  var before by remember { mutableStateOf("") }
  var pin by remember { mutableStateOf("") }
  var again by remember { mutableStateOf("") }
  var wrong by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<Throwable?>(null) }
  var busy by remember { mutableStateOf(false) }
  val wait = secondsLeft(lock)
  val ready = !busy && (!old || (before.isNotEmpty() && wait == 0L)) && (!new || (pin.length >= AppLock.SHORTEST && pin == again))
  fun go() {
    if (!ready) return
    busy = true
    scope.launch {
      try { if (onDone(before, pin)) onClose() else { wrong = true; before = "" } } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e }
      busy = false
    }
  }
  FloatingWindow(title, onClose, width = 360.dp) {
    Column(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s2)) {
      if (old) Field(before, { before = it }, stringResource(R.string.lock_pin_now), Modifier.fillMaxWidth(), secret = true, numbers = true, onDone = if (new) null else ::go)
      if (new) {
        Field(pin, { typed -> pin = typed.filter(Char::isDigit) }, stringResource(R.string.lock_pin_new), Modifier.fillMaxWidth(), secret = true, numbers = true)
        Field(again, { typed -> again = typed.filter(Char::isDigit) }, stringResource(R.string.lock_pin_again), Modifier.fillMaxWidth(), secret = true, numbers = true, onDone = ::go)
        Words(stringResource(R.string.lock_pin_hint, AppLock.SHORTEST), color = look.dim, lines = 5)
      }
      when {
        error != null -> Words(explain(error!!), color = look.error, lines = 5)
        wait > 0 -> Words(stringResource(R.string.lock_wait, wait), color = look.error)
        wrong -> Words(stringResource(R.string.lock_wrong), color = look.error)
        again.length >= AppLock.SHORTEST && pin != again -> Words(stringResource(R.string.lock_differ), color = look.error)
      }
    }
    WindowButtons {
      Button(stringResource(R.string.cancel), onClick = onClose)
      Button(stringResource(if (new) R.string.save else R.string.lock_off), kind = Kind.PRIMARY, enabled = ready, onClick = ::go)
    }
  }
}

@Composable
private fun PassphraseWindow(title: String, hint: String, twice: Boolean, action: String, kind: Kind, onClose: () -> Unit, place: Place = Place.AT_PRESS, onDone: suspend (String) -> Unit) {
  val scope = rememberCoroutineScope()
  var typed by remember { mutableStateOf("") }
  var again by remember { mutableStateOf("") }
  var error by remember { mutableStateOf<Throwable?>(null) }
  var busy by remember { mutableStateOf(false) }
  val ready = !busy && if (twice) typed.length >= Backups.SHORTEST && typed == again else typed.isNotEmpty()
  fun go() {
    if (!ready) return
    busy = true
    error = null
    scope.launch {
      try { onDone(typed) } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e }
      busy = false
    }
  }
  FloatingWindow(title, onClose, place, 420.dp) {
    Column(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s2)) {
      Words(hint, color = look.dim, lines = 6)
      Field(typed, { typed = it }, stringResource(R.string.data_passphrase), Modifier.fillMaxWidth(), secret = true, onDone = if (twice) null else ::go)
      if (twice) Field(again, { again = it }, stringResource(R.string.lock_pin_again), Modifier.fillMaxWidth(), secret = true, onDone = ::go)
      error?.let { e ->
        val text = when ((e as? BadBackup)?.reason) {
          BadBackup.Reason.PASSPHRASE -> stringResource(R.string.data_wrong_passphrase)
          BadBackup.Reason.NEWER -> stringResource(R.string.data_newer)
          BadBackup.Reason.NOT_ONE -> stringResource(R.string.data_unknown)
          null -> explain(e)
        }
        Words(text, color = look.error, lines = 5)
      }
      if (busy) Words(stringResource(R.string.data_busy), color = look.dim)
    }
    WindowButtons {
      Button(stringResource(R.string.cancel), onClick = onClose)
      Button(action, kind = kind, enabled = ready, onClick = ::go)
    }
  }
}
