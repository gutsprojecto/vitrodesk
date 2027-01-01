package de.feldlicht.vitrodesk.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import de.feldlicht.vitrodesk.files.NotAll
import java.io.File
import android.content.ClipData
import android.content.ClipboardManager
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.files.Clip
import de.feldlicht.vitrodesk.files.FilesTab
import de.feldlicht.vitrodesk.files.NameTaken
import de.feldlicht.vitrodesk.files.OpenText
import de.feldlicht.vitrodesk.files.RemoteFile
import de.feldlicht.vitrodesk.files.TrashUnavailable
import de.feldlicht.vitrodesk.files.crumbs
import de.feldlicht.vitrodesk.files.remoteParent
import de.feldlicht.vitrodesk.data.Choices
import de.feldlicht.vitrodesk.data.Settings
import de.feldlicht.vitrodesk.files.validName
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
import de.feldlicht.vitrodesk.ui.Size
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.Type
import de.feldlicht.vitrodesk.ui.WindowButtons
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.look
import de.feldlicht.vitrodesk.ui.onRightClick
import de.feldlicht.vitrodesk.ui.press

/** What is asked right now. */
private sealed interface Ask {
  data class Menu(val file: RemoteFile) : Ask
  data class NewName(val folder: Boolean) : Ask
  data class Rename(val file: RemoteFile) : Ask
  data class Mode(val file: RemoteFile) : Ask
  data class Delete(val files: List<RemoteFile>) : Ask
  data class ForGood(val file: RemoteFile) : Ask
  data class About(val file: RemoteFile) : Ask
  data class NotText(val file: RemoteFile) : Ask
  data object EmptyTrash : Ask
}

@Composable
fun FilesPage(tab: FilesTab, settings: Settings, active: Boolean = true) {
  val open = tab.text
  if (open != null) return TextPage(tab, open, settings.now, active)
  val context = LocalContext.current
  var ask by remember { mutableStateOf<Ask?>(null) }
  var clip by remember { mutableStateOf<Clip?>(null) }
  var wanted by remember { mutableStateOf<RemoteFile?>(null) }
  val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
    val file = wanted
    wanted = null
    if (uri != null && file != null) tab.download(file, uri, context.contentResolver)
  }
  val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> uris.forEach { tab.upload(it, context.contentResolver) } }
  var wantedAll by remember { mutableStateOf<List<RemoteFile>>(emptyList()) }
  val saveAll = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
    val list = wantedAll
    wantedAll = emptyList()
    if (uri != null && list.isNotEmpty()) { tab.selected.clear(); tab.downloadInto(list, uri, context.contentResolver) }
  }
  val download = { files: List<RemoteFile> ->
    val file = files.singleOrNull()
    if (file != null && !file.isFolder) { wanted = file; save.launch(file.name) } else { wantedAll = files; saveAll.launch(null) }
  }
  val openWith = { file: RemoteFile -> tab.fetch(file) { local -> if (!context.showFile(local)) tab.error = NoAppForIt() } }
  val delete = { files: List<RemoteFile> -> if (settings.now.askTrash) ask = Ask.Delete(files) else { ask = null; tab.change { for (f in files) toTrash(f) } } }
  val inTrash = tab.trash != null
  val path = tab.path

  BackHandler(active && (inTrash || tab.selected.isNotEmpty() || tab.canGoBack)) {
    if (inTrash) tab.trash = null else if (tab.selected.isNotEmpty()) tab.selected.clear() else tab.goBack()
  }

  PageFrame(
    stringResource(R.string.files_of, tab.host.title),
    bar = {
      if (!inTrash && path != null) {
        if (tab.incoming.isNotEmpty()) {
          Button(pluralStringResource(R.plurals.files_put_here, tab.incoming.size, tab.incoming.size), icon = Icons.Upload, kind = Kind.PRIMARY) {
            tab.incoming.forEach { tab.upload(it, context.contentResolver) }
            tab.incoming = emptyList()
          }
          IconButton(Icons.X, stringResource(R.string.cancel)) { tab.incoming = emptyList() }
        }
        clip?.let { c ->
          Button(stringResource(R.string.files_paste_here), icon = Icons.Paste) {
            clip = null
            tab.change { for (p in c.paths) if (c.cut) move(p, path) else copy(p, path) }
          }
        }
        IconButton(Icons.Folder, stringResource(R.string.files_new_folder)) { ask = Ask.NewName(folder = true) }
        IconButton(Icons.FileAdd, stringResource(R.string.files_new_file)) { ask = Ask.NewName(folder = false) }
        Button(stringResource(R.string.files_upload), icon = Icons.Upload, kind = Kind.PRIMARY) { pick.launch(arrayOf("*/*")) }
      }
    },
  ) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(bottom = Space.s2)) {
      val wide = maxWidth > 720.dp
      Row(horizontalArrangement = Arrangement.spacedBy(Grid.gap)) {
        if (wide) Card(Modifier.width(220.dp), stringResource(R.string.files_places)) {
          Column(Modifier.padding(Space.s1)) {
            PlaceRow(Icons.Home, stringResource(R.string.files_home), !inTrash && path != null && path == tab.home) { tab.trash = null; tab.go(tab.home) }
            PlaceRow(Icons.Server, stringResource(R.string.files_root), !inTrash && path == "/") { tab.trash = null; tab.go("/") }
            for (place in listOf("/etc", "/var/log", "/tmp")) PlaceRow(Icons.Folder, place, !inTrash && path == place) { tab.trash = null; tab.go(place) }
            PlaceRow(Icons.Trash, stringResource(R.string.files_trash), inTrash) { tab.showTrash() }
          }
        }
        Card(Modifier.weight(1f)) {
          if (inTrash) TrashList(tab) { ask = Ask.EmptyTrash }
          else FolderList(tab, settings, wide, onMenu = { ask = Ask.Menu(it) }, onDelete = delete, onDownload = download, onClip = { clip = it; tab.selected.clear() }, onNotText = { ask = Ask.NotText(it) })
        }
      }
    }
  }

  val close = { ask = null }
  when (val a = ask) {
    null -> {}
    is Ask.Menu -> FloatingWindow(a.file.name, close, width = 260.dp) {
      val file = a.file
      MenuRow(Icons.Eye, stringResource(if (file.isFolder) R.string.open else R.string.edit)) {
        ask = null
        if (file.isFolder) tab.go(file.path) else tab.openText(file) { ask = Ask.NotText(file) }
      }
      if (!file.isFolder && !file.isSpecial) MenuRow(Icons.Outside, stringResource(R.string.files_open_with)) { ask = null; openWith(file) }
      if (!file.isSpecial) MenuRow(Icons.Download, stringResource(R.string.files_download)) { ask = null; download(listOf(file)) }
      MenuRow(Icons.CheckBox, stringResource(R.string.files_select)) { ask = null; tab.selected += file.path }
      Line()
      MenuRow(Icons.Pencil, stringResource(R.string.files_rename)) { ask = Ask.Rename(file) }
      MenuRow(Icons.Copy, stringResource(R.string.files_copy)) { ask = null; clip = Clip(listOf(file.path), cut = false) }
      MenuRow(Icons.Cut, stringResource(R.string.files_cut)) { ask = null; clip = Clip(listOf(file.path), cut = true) }
      MenuRow(Icons.Link, stringResource(R.string.files_copy_path)) {
        ask = null
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("path", file.path))
      }
      if (!file.isLink) MenuRow(Icons.Lock, stringResource(R.string.files_mode)) { ask = Ask.Mode(file) }
      MenuRow(Icons.Info, stringResource(R.string.files_about)) { ask = Ask.About(file) }
      Line()
      MenuRow(Icons.Trash, stringResource(R.string.delete), danger = true) { delete(listOf(file)) }
    }
    is Ask.NewName -> NameWindow(stringResource(if (a.folder) R.string.files_new_folder else R.string.files_new_file), "", stringResource(R.string.files_create), close) { name ->
      ask = null
      path?.let { dir -> tab.change { if (a.folder) makeFolder(dir, name) else makeFile(dir, name) } }
    }
    is Ask.Rename -> NameWindow(stringResource(R.string.files_rename), a.file.name, stringResource(R.string.files_rename), close) { name ->
      ask = null
      tab.change { rename(a.file.path, name) }
    }
    is Ask.Mode -> NameWindow(
      stringResource(R.string.files_mode), a.file.mode.toString(8).padStart(3, '0'), stringResource(R.string.save), close,
      hint = stringResource(R.string.files_mode_hint), valid = { Regex("[0-7]{3,4}").matches(it) },
    ) { typed ->
      ask = null
      tab.change { chmod(a.file.path, typed.toInt(8)) }
    }
    is Ask.Delete -> FloatingWindow(if (a.files.size == 1) stringResource(R.string.host_delete_title, a.files[0].name) else pluralStringResource(R.plurals.files_delete, a.files.size, a.files.size), close, width = 380.dp) {
      Words(stringResource(R.string.files_trash_text), Modifier.padding(Space.s4), color = look.dim, lines = 4)
      WindowButtons {
        Button(stringResource(R.string.cancel), onClick = close)
        Button(stringResource(R.string.delete), kind = Kind.DANGER) { ask = null; tab.change { for (f in a.files) toTrash(f) } }
      }
    }
    is Ask.ForGood -> FloatingWindow(stringResource(R.string.files_no_trash_title), close, Place.CENTER, 400.dp) {
      Words(stringResource(R.string.files_no_trash, a.file.name), Modifier.padding(Space.s4), color = look.dim, lines = 4)
      WindowButtons {
        Button(stringResource(R.string.cancel), onClick = close)
        Button(stringResource(R.string.files_for_good), kind = Kind.DANGER) { ask = null; tab.change { removeForGood(a.file) } }
      }
    }
    is Ask.About -> AboutFile(a.file, close)
    is Ask.NotText -> FloatingWindow(a.file.name, close, width = 380.dp) {
      Words(stringResource(R.string.files_not_text), Modifier.padding(Space.s4), color = look.dim, lines = 4)
      WindowButtons {
        Button(stringResource(R.string.cancel), onClick = close)
        Button(stringResource(R.string.files_download)) { ask = null; download(listOf(a.file)) }
        Button(stringResource(R.string.files_open_with), kind = Kind.PRIMARY) { ask = null; openWith(a.file) }
      }
    }
    Ask.EmptyTrash -> FloatingWindow(stringResource(R.string.files_trash_clear), close, width = 380.dp) {
      Words(stringResource(R.string.files_trash_clear_text), Modifier.padding(Space.s4), color = look.dim, lines = 4)
      WindowButtons {
        Button(stringResource(R.string.cancel), onClick = close)
        Button(stringResource(R.string.files_for_good), kind = Kind.DANGER) { ask = null; tab.change(refresh = false) { emptyTrash(); tab.trash = trashItems() } }
      }
    }
  }

  // The trash refused something: ask before it goes for good.
  val error = tab.error
  LaunchedEffect(error) {
    if (error is TrashUnavailable) tab.rows.find { it.name == error.name }?.let { ask = Ask.ForGood(it); tab.error = null }
  }
}

@Composable
private fun FolderList(
  tab: FilesTab,
  settings: Settings,
  wide: Boolean,
  onMenu: (RemoteFile) -> Unit,
  onDelete: (List<RemoteFile>) -> Unit,
  onDownload: (List<RemoteFile>) -> Unit,
  onClip: (Clip) -> Unit,
  onNotText: (RemoteFile) -> Unit,
) {
  val hidden = settings.now.hiddenFiles
  val path = tab.path
  Row(Modifier.fillMaxWidth().height(Size.touch).padding(horizontal = Space.s1), verticalAlignment = Alignment.CenterVertically) {
    if (tab.selected.isEmpty()) {
      IconButton(Icons.ArrowLeft, stringResource(R.string.files_back), color = look.dim.copy(alpha = if (tab.canGoBack) 1f else .35f)) { tab.goBack() }
      IconButton(Icons.ArrowUp, stringResource(R.string.files_up)) { path?.let { tab.go(remoteParent(it)) } }
      val scroll = rememberScrollState()
      // The end of a long path is what counts.
      LaunchedEffect(path, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
      Row(Modifier.weight(1f).horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
        val parts = crumbs(path ?: "/")
        parts.forEachIndexed { i, (name, to) ->
          if (i > 1) Words("/", color = look.dim)
          Words(name, Modifier.clip(RoundedCornerShape(8.dp)).press { tab.go(to) }.padding(horizontal = 6.dp, vertical = Space.s2), color = if (i == parts.lastIndex) look.fg else look.dim, strong = i == parts.lastIndex)
        }
      }
      IconButton(if (hidden) Icons.Eye else Icons.EyeClosed, stringResource(if (hidden) R.string.files_hidden_hide else R.string.files_hidden_show)) { settings.change { copy(hiddenFiles = !hiddenFiles) } }
      IconButton(Icons.Sync, stringResource(R.string.files_refresh), color = if (tab.busy) look.accent else look.dim) { tab.refresh() }
    } else {
      IconButton(Icons.X, stringResource(R.string.files_select_none)) { tab.selected.clear() }
      Words("${tab.selected.size}", Modifier.weight(1f), strong = true)
      IconButton(Icons.Copy, stringResource(R.string.files_copy)) { onClip(Clip(tab.selected.toList(), cut = false)) }
      IconButton(Icons.Cut, stringResource(R.string.files_cut)) { onClip(Clip(tab.selected.toList(), cut = true)) }
      IconButton(Icons.Download, stringResource(R.string.files_download)) { onDownload(tab.rows.filter { it.path in tab.selected }) }
      IconButton(Icons.Trash, stringResource(R.string.delete), color = look.error) { onDelete(tab.rows.filter { it.path in tab.selected }) }
    }
  }
  Line()
  Troubles(tab)
  for (t in tab.transfers) Row(Modifier.fillMaxWidth().height(Size.touch).padding(start = Space.s4), Arrangement.spacedBy(Space.s3), Alignment.CenterVertically) {
    Glyph(if (t.up) Icons.Upload else Icons.Download, color = look.accent)
    Words(t.name, Modifier.weight(1f))
    Words(t.part?.let { "${(it * 100).toInt()} %" } ?: "…", color = look.dim)
    IconButton(Icons.X, stringResource(R.string.cancel)) { t.cancel() }
  }
  val rows = remember(tab.rows, hidden) {
    // A broken server can name a file twice, and the list takes each only once.
    (if (hidden) tab.rows else tab.rows.filter { !it.name.startsWith('.') }).distinctBy { it.path }
  }
  if (rows.isEmpty() && path != null && !tab.busy && tab.error == null) Words(stringResource(R.string.files_empty), Modifier.padding(Space.s4), color = look.dim)
  LazyColumn {
    items(rows, { it.path }) { file ->
      FileRow(file, file.path in tab.selected, wide, { onMenu(file) }) {
        when {
          tab.selected.isNotEmpty() -> if (!tab.selected.remove(file.path)) tab.selected += file.path
          file.isFolder -> tab.go(file.path)
          else -> tab.openText(file) { onNotText(file) }
        }
      }
    }
  }
}

@Composable
private fun Troubles(tab: FilesTab) {
  val error = tab.error ?: return
  Row(Modifier.fillMaxWidth().padding(start = Space.s4), verticalAlignment = Alignment.CenterVertically) {
    Words(
      when (error) {
        is NameTaken -> stringResource(R.string.files_taken, error.name)
        is NotAll -> stringResource(R.string.files_not_all, error.names.take(5).joinToString(), error.names.size)
        is NoAppForIt -> stringResource(R.string.files_no_app)
        else -> explain(error)
      }, Modifier.weight(1f), color = look.error, lines = 3)
    if (tab.path == null) Button(stringResource(R.string.reconnect)) { tab.refresh() }
    IconButton(Icons.X, stringResource(R.string.close)) { tab.error = null }
  }
}

@Composable
private fun FileRow(file: RemoteFile, selected: Boolean, wide: Boolean, onMenu: () -> Unit, onClick: () -> Unit) {
  val context = LocalContext.current
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  Row(
    Modifier.fillMaxWidth().height(Size.touch)
      .background(if (selected) look.accent.copy(alpha = .20f) else if (hovered) look.fg.copy(alpha = .06f) else Color.Transparent)
      .hoverable(source).onRightClick(onMenu).combinedClickable(source, indication = null, onLongClick = onMenu, onClick = onClick)
      .padding(start = Space.s4, end = Space.s1),
    Arrangement.spacedBy(Space.s3),
    Alignment.CenterVertically,
  ) {
    Glyph(if (file.isFolder) Icons.FolderFill else Icons.File, color = if (file.isFolder) look.accent else look.dim)
    Words(if (file.isLink && file.linkTarget != null) "${file.name} → ${file.linkTarget}" else file.name, Modifier.weight(1f))
    if (wide) Words(modeText(file.mode), Modifier.width(80.dp), Type.small, look.dim)
    Words(if (file.isFolder) "" else Formatter.formatShortFileSize(context, file.size), Modifier.width(72.dp), Type.small, look.dim)
    if (wide) Words(if (file.modified == 0L) "" else DateUtils.formatDateTime(context, file.modified * 1000, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL), Modifier.width(130.dp), Type.small, look.dim)
    IconButton(Icons.More, stringResource(R.string.more), onClick = onMenu)
  }
}

internal fun modeText(mode: Int): String = buildString {
  for (shift in listOf(6, 3, 0)) for ((bit, sign) in listOf(4 to 'r', 2 to 'w', 1 to 'x')) append(if (mode shr shift and bit != 0) sign else '-')
}

@Composable
internal fun PlaceRow(icon: ImageVector, name: String, active: Boolean, onClick: () -> Unit) =
  Row(
    Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(Size.control)).background(if (active) look.fg.copy(alpha = .10f) else Color.Transparent).press(onClick = onClick).padding(horizontal = Space.s3),
    Arrangement.spacedBy(Space.s3), Alignment.CenterVertically,
  ) {
    Glyph(icon, color = if (active) look.fg else look.dim)
    Words(name, strong = active)
  }

@Composable
private fun TrashList(tab: FilesTab, onEmpty: () -> Unit) {
  val items = tab.trash.orEmpty()
  Row(Modifier.fillMaxWidth().height(Size.touch).padding(start = Space.s4), verticalAlignment = Alignment.CenterVertically) {
    Words(stringResource(R.string.files_trash), Modifier.weight(1f), strong = true)
    if (items.isNotEmpty()) IconButton(Icons.Trash, stringResource(R.string.files_trash_clear), color = look.error, onClick = onEmpty)
  }
  Line()
  Troubles(tab)
  if (items.isEmpty()) Words(stringResource(R.string.files_trash_empty), Modifier.padding(Space.s4), color = look.dim)
  LazyColumn {
    items(items, { it.id }) { item ->
      Row(Modifier.fillMaxWidth().height(Size.row).padding(start = Space.s4, end = Space.s1), Arrangement.spacedBy(Space.s3), Alignment.CenterVertically) {
        Glyph(if (item.isFolder) Icons.FolderFill else Icons.File, color = look.dim)
        Column(Modifier.weight(1f)) {
          Words(item.name)
          Words(item.originalPath, size = Type.small, color = look.dim)
        }
        IconButton(Icons.Undo, stringResource(R.string.files_restore)) { tab.change { restore(item.id); tab.trash = trashItems() } }
      }
    }
  }
}

@Composable
internal fun NameWindow(
  title: String, start: String, action: String, onClose: () -> Unit,
  hint: String = stringResource(R.string.files_name), valid: (String) -> Boolean = ::validName, onDone: (String) -> Unit,
) {
  var name by remember { mutableStateOf(start) }
  FloatingWindow(title, onClose, width = 360.dp) {
    Field(name, { name = it }, hint, Modifier.fillMaxWidth().padding(start = Space.s4, end = Space.s4, top = Space.s4), onDone = { if (valid(name)) onDone(name) })
    WindowButtons {
      Button(stringResource(R.string.cancel), onClick = onClose)
      Button(action, kind = Kind.PRIMARY, enabled = valid(name)) { onDone(name) }
    }
  }
}

private class NoAppForIt : Exception()

/** Gives a file to an app that can show it. False when there is none. */
private fun Context.showFile(file: File): Boolean {
  val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: "*/*"
  val show = Intent(Intent.ACTION_VIEW).setDataAndType(FileProvider.getUriForFile(this, "$packageName.open", file), type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
  return try { startActivity(Intent.createChooser(show, null)); true } catch (_: ActivityNotFoundException) { false }
}

@Composable
private fun AboutFile(file: RemoteFile, onClose: () -> Unit) = FloatingWindow(file.name, onClose, width = 440.dp) {
  val context = LocalContext.current
  val kind = if (file.isLink) R.string.files_link else if (file.isFolder) R.string.files_folder else if (file.isSpecial) R.string.files_special else R.string.files_file
  Column(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s2)) {
    for ((name, value) in listOfNotNull(
      R.string.files_kind to stringResource(kind), R.string.files_where to file.path, file.linkTarget?.let { R.string.files_leads_to to it },
      if (file.isFolder) null else R.string.files_size to Formatter.formatFileSize(context, file.size) + if (file.size < 1000) "" else " (${"%,d".format(file.size)} B)",
      if (file.modified == 0L) null else R.string.files_changed_at to DateUtils.formatDateTime(context, file.modified * 1000, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME),
      R.string.files_mode to "${modeText(file.mode)}  ${file.mode.toString(8).padStart(3, '0')}", file.owner?.let { R.string.files_owner to "$it : ${file.group ?: "?"}" },
    )) Row(horizontalArrangement = Arrangement.spacedBy(Space.s3)) {
      Words(stringResource(name), Modifier.width(120.dp), color = look.dim)
      Words(value, Modifier.weight(1f), lines = 4)
    }
  }
  WindowButtons { Button(stringResource(R.string.close), onClick = onClose) }
}

/** The editor. Files keep their line ends and their last line as they are. */
@Composable
private fun TextPage(tab: FilesTab, open: OpenText, choices: Choices, active: Boolean) {
  var asking by remember { mutableStateOf<Boolean?>(null) } // true: changed on the server, false: leaving
  val changed = open.typed != open.saved
  val leave = { if (changed) asking = false else tab.text = null }
  fun write(force: Boolean) = tab.change(refresh = false) {
    val there = stat(open.file.path)
    if (!force && (there.modified != open.file.modified || there.size != open.file.size)) asking = true
    else {
      val saving = open.typed
      writeText(open.file.path, saving)
      // What was typed in the meantime stays; only the base moves.
      open.saved = saving
      open.file = stat(open.file.path)
      tab.refresh()
    }
  }
  BackHandler(onBack = leave)
  PageFrame(
    open.file.name,
    bar = {
      Button(stringResource(R.string.close), onClick = leave)
      Button(stringResource(R.string.save), kind = Kind.PRIMARY, enabled = changed) { write(force = false) }
    },
  ) {
    Card(Modifier.fillMaxSize().padding(bottom = Space.s2)) {
      Troubles(tab)
      BoxWithConstraints {
        val room = maxWidth
        BasicTextField(
          open.typed, { open.typed = it }, if (choices.wrapLines) Modifier.fillMaxSize().padding(Space.s4) else Modifier.horizontalScroll(rememberScrollState()).fillMaxHeight().widthIn(min = room).padding(Space.s4),
          textStyle = TextStyle(color = look.fg, fontSize = choices.fontSize.sp, fontFamily = FontFamily.Monospace),
          cursorBrush = SolidColor(look.accent),
          keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        )
      }
    }
  }
  when (asking) {
    null -> {}
    true -> FloatingWindow(stringResource(R.string.files_changed_title), { asking = null }, width = 400.dp) {
      Words(stringResource(R.string.files_changed), Modifier.padding(Space.s4), color = look.dim, lines = 4)
      WindowButtons {
        Button(stringResource(R.string.cancel)) { asking = null }
        Button(stringResource(R.string.files_replace), kind = Kind.DANGER) { asking = null; write(force = true) }
      }
    }
    false -> FloatingWindow(stringResource(R.string.files_leave_title), { asking = null }, width = 400.dp) {
      Words(stringResource(R.string.files_leave), Modifier.padding(Space.s4), color = look.dim, lines = 4)
      WindowButtons {
        Button(stringResource(R.string.cancel)) { asking = null }
        Button(stringResource(R.string.files_discard), kind = Kind.DANGER) { asking = null; tab.text = null }
      }
    }
  }
}
