package de.feldlicht.vitrodesk.screens

import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import de.feldlicht.vitrodesk.Asked
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.VitroDeskApp
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.data.HostDraft
import de.feldlicht.vitrodesk.ui.Button
import de.feldlicht.vitrodesk.ui.FloatingWindow
import de.feldlicht.vitrodesk.ui.Kind
import de.feldlicht.vitrodesk.ui.Place
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.WindowButtons
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.widgets.Outside
import de.feldlicht.vitrodesk.files.FilesTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** What another app, the widget or the tile wants from this one. */
@Composable
internal fun AskedWindows(app: VitroDeskApp) {
  val hosts = rememberHosts(app)?.getOrNull()
  val context = LocalContext.current
  var form by remember { mutableStateOf<HostDraft?>(null) }
  val done = { app.asked = null }
  when (val asked = app.asked) {
    null -> {}
    is Asked.Server -> LaunchedEffect(asked, hosts) {
      if (hosts == null) return@LaunchedEffect
      done()
      // Back to what is open already, before one more is opened.
      hosts.find { it.id == asked.id }?.let { host -> app.sessions.tabs.find { it.files == null && it.isOf(host) }?.let { app.sessions.select(it.id) } ?: app.sessions.open(host) }
    }
    is Asked.Link -> {
      val link = asked.link
      val saved = hosts?.let(link::find)
      FloatingWindow(stringResource(R.string.link_connect), done, Place.CENTER, 420.dp) {
        Words(stringResource(R.string.link_text, link.kind.uppercase(), saved?.let { "${it.title} (${link.text})" } ?: link.text), Modifier.padding(Space.s4), lines = 5)
        WindowButtons {
          Button(stringResource(R.string.cancel), onClick = done)
          Button(stringResource(R.string.connect), kind = Kind.PRIMARY, enabled = hosts != null) {
            done()
            val to = link.target
            val way = HostDraft.Way(true, link.port, to.user.orEmpty())
            val draft = HostDraft(
              name = if (to.user == null) "" else "${to.user}@${to.address}", address = to.address, port = if (link.kind == "ssh") link.port else 22, username = to.user.orEmpty(), ssh = link.kind == "ssh",
              vnc = if (link.kind == "vnc") way else HostDraft().vnc, telnet = if (link.kind == "telnet") way else HostDraft().telnet,
            )
            if (saved != null) app.sessions.open(saved, link.kind)
            else if (link.kind == "ssh" && to.user == null) form = draft
            else app.sessions.open(draft.toHost(null))
          }
        }
      }
    }
    is Asked.Files -> PickServer(pluralStringResource(R.plurals.share_files, asked.files.size, asked.files.size), hosts?.filter { it.kind == "ssh" }, done) { done(); app.receive(it, asked.files) }
    is Asked.Text -> PickServer(stringResource(R.string.share_text), hosts?.filter { it.kind == "ssh" }, done) { host ->
      done()
      app.later {
        val file = File(context.cacheDir, "${FilesTab.OPENED}/${UUID.randomUUID()}/text.txt")
        withContext(Dispatchers.IO) { file.parentFile?.mkdirs(); file.writeText(asked.text) }
        app.receive(host, listOf(Uri.fromFile(file)))
      }
    }
    Asked.Tile -> PickServer(stringResource(R.string.tile_choose), hosts, done) { done(); Outside.setTile(context, it.id) }
  }
  form?.let { HostForm(app, null, it) { form = null } }
}

/** The files wait on the page of the server until they get their folder. */
private fun VitroDeskApp.receive(host: Host, files: List<Uri>) { sessions.openFiles(host).files?.let { it.incoming += files } }

@Composable
private fun PickServer(title: String, hosts: List<Host>?, onClose: () -> Unit, onPick: (Host) -> Unit) = FloatingWindow(title, onClose, Place.CENTER, 420.dp) {
  if (hosts?.isEmpty() == true) Hint(stringResource(R.string.hosts_none))
  for (host in hosts.orEmpty()) HostRow(host, onMenu = null) { onPick(host) }
}
