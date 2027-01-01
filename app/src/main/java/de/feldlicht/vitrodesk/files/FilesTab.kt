package de.feldlicht.vitrodesk.files

import android.provider.DocumentsContract
import uniffi.termix_ssh_core.SshException
import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.ssh.Connector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** One transfer to or from the tablet. */
class Transfer(name: String, val up: Boolean) {
  var name by mutableStateOf(name)
    internal set
  var part by mutableStateOf<Float?>(null)
  internal var job: Job? = null
  /** What it is called once it is done; null for several things at once. */
  internal var title: String? = name
  /** How many files it brought. */
  internal var brought = 1
  fun cancel() { job?.cancel() }
}

/** Transfers that ended well: one by its [name], or how many files. */
class Done(val up: Boolean, val name: String?, val count: Int) {
  companion object {
    /** One message for all of one direction that ran together. */
    internal fun of(all: List<Transfer>): Done? = when {
      all.isEmpty() -> null
      all.size == 1 && all[0].title != null -> Done(all[0].up, all[0].title, 1)
      else -> Done(all[0].up, null, all.sumOf { it.brought })
    }
  }
}

/** An open text file, with what was typed into it. */
class OpenText(file: RemoteFile, text: String) {
  /** As it was on the server when last read or saved. */
  var file by mutableStateOf(file)
  var saved by mutableStateOf(text)
  var typed by mutableStateOf(text)
}

/** The state of a files tab. It stays when another tab is in front. */
class FilesTab(val host: Host, connector: Connector, parent: CoroutineScope, private val cache: File, private val onDone: (Done) -> Unit = {}) {
  private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
  val files = RemoteFiles(host, connector)
  private val back = ArrayList<String>()
  private var loading: Job? = null

  var path by mutableStateOf<String?>(null)
    private set
  var home by mutableStateOf<String?>(null)
    private set
  var rows by mutableStateOf<List<RemoteFile>>(emptyList())
    private set
  var busy by mutableStateOf(false)
    private set
  var error by mutableStateOf<Throwable?>(null)
  var canGoBack by mutableStateOf(false)
    private set
  val selected = mutableStateListOf<String>()
  var text by mutableStateOf<OpenText?>(null)
  var trash by mutableStateOf<List<TrashItem>?>(null)
  /** What another app handed over, until it is put into a folder. */
  var incoming by mutableStateOf<List<Uri>>(emptyList())
  val transfers = mutableStateListOf<Transfer>()
  private val arrived = ArrayList<Transfer>()

  fun start(path: String? = null) = go(path)

  /** Set for a tab of an earlier run: its folder, to be opened when it is looked at. */
  var later: String? = null

  fun wake() { later?.let { later = null; start(it.ifEmpty { null }) } }

  fun go(to: String?, remember: Boolean = true) {
    loading?.cancel()
    loading = scope.launch {
      busy = true
      try {
        if (home == null) home = files.home()
        val (real, found) = files.list(to ?: home!!)
        if (remember && path != null && path != real) back += path!!
        if (path != real) selected.clear()
        path = real
        rows = found.sortedWith(compareByDescending<RemoteFile> { it.isFolder }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        selected.retainAll(found.mapTo(HashSet()) { it.path })
        canGoBack = back.isNotEmpty()
        error = null
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        error = e
      }
      busy = false
    }
  }

  fun goBack() { back.removeLastOrNull()?.let { go(it, remember = false) } }

  fun refresh() = go(path, remember = false)

  /** Runs a change, then shows the folder as it is now. */
  fun change(refresh: Boolean = true, block: suspend RemoteFiles.() -> Unit) {
    scope.launch {
      try {
        files.block()
        if (refresh) refresh()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // Part of it may have worked.
        if (refresh) refresh().also { loading?.join() }
        error = e
      }
    }
  }

  fun openText(file: RemoteFile, onNotText: () -> Unit) = change(refresh = false) {
    val now = stat(file.path)
    val content = if (now.size > RemoteFiles.MAX_TEXT) null else readText(file.path)
    // The path stays the one that was pressed, so a link is kept when saving.
    if (content == null) onNotText() else text = OpenText(now, content)
  }

  fun showTrash() = change(refresh = false) { trash = trashItems() }

  fun download(file: RemoteFile, to: Uri, resolver: ContentResolver) = transfer(file.name, up = false) { local, onProgress ->
    files.download(file.path, local.path, onProgress)
    withContext(Dispatchers.IO) { resolver.openOutputStream(to, "wt")!!.use { out -> local.inputStream().use { it.copyTo(out) } } }
  }

  /** Brings files and whole folders into a folder of the tablet. */
  fun downloadInto(list: List<RemoteFile>, folder: Uri, resolver: ContentResolver) = transfer(list.singleOrNull()?.name ?: "${list.size}", up = false) { local, onProgress ->
    val entry = this
    val first = entry.name
    if (list.size > 1) entry.title = null
    var count = 0
    val missed = ArrayList<String>()
    suspend fun put(file: RemoteFile, to: Uri, top: Boolean) {
      // A link to a folder could lead back to where it lies. Only one that was asked for is followed.
      if (file.isSpecial || (file.isLink && file.isFolder && !top)) { missed += file.name; return }
      try {
        if (file.isFolder) {
          val inside = files.list(file.path).second
          val made = withContext(Dispatchers.IO) { DocumentsContract.createDocument(resolver, to, DocumentsContract.Document.MIME_TYPE_DIR, file.name) } ?: throw CommandFailed(file.name)
          for (f in inside) put(f, made, top = false)
        } else {
          files.download(file.path, local.path, onProgress)
          withContext(Dispatchers.IO) {
            val made = DocumentsContract.createDocument(resolver, to, "application/octet-stream", file.name) ?: throw CommandFailed(file.name)
            resolver.openOutputStream(made, "wt")!!.use { out -> local.inputStream().use { it.copyTo(out) } }
          }
          count++
          if (list.size > 1 || list[0].isFolder) entry.name = "$first ($count)"
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: SshException.Disconnected) {
        throw e
      } catch (_: Exception) {
        // One that can't be read does not keep the others from coming.
        missed += file.name
      }
    }
    val root = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
    for (f in list) put(f, root, top = true)
    if (missed.isNotEmpty()) throw NotAll(missed)
    entry.brought = count
  }

  /** Brings a file over for another app to show. */
  fun fetch(file: RemoteFile, onDone: (File) -> Unit) = transfer(file.name, up = false, tell = false) { local, onProgress ->
    files.download(file.path, local.path, onProgress)
    val shown = withContext(Dispatchers.IO) {
      // A folder of its own, so it can keep its name.
      File(cache, "$OPENED/${UUID.randomUUID()}").run { mkdirs(); File(this, file.name).also { check(local.renameTo(it)) } }
    }
    onDone(shown)
  }

  fun upload(from: Uri, resolver: ContentResolver) {
    val dir = path ?: return
    val name = nameOf(from, resolver)
    transfer(name, up = true) { local, onProgress ->
      withContext(Dispatchers.IO) { resolver.openInputStream(from)!!.use { input -> local.outputStream().use { input.copyTo(it) } } }
      files.upload(local.path, dir, name, onProgress)
      refresh()
    }
  }

  private fun transfer(name: String, up: Boolean, tell: Boolean = true, block: suspend Transfer.(File, (Long, Long) -> Unit) -> Unit) {
    val entry = Transfer(name, up)
    transfers += entry
    entry.job = scope.launch {
      // A name of our own: the server's may hold anything.
      val local = File(cache, "transfer-${UUID.randomUUID()}")
      try {
        entry.block(local) { done, total -> entry.part = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null }
        if (tell) arrived += entry
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        error = e
      } finally {
        local.delete()
        transfers -= entry
        if (transfers.none { it.up == up }) {
          val (now, later) = arrived.partition { it.up == up }
          arrived.clear()
          arrived += later
          Done.of(now)?.let(onDone)
        }
      }
    }
  }

  private fun nameOf(uri: Uri, resolver: ContentResolver): String {
    val shown = runCatching {
      resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()
    return (shown ?: uri.lastPathSegment.orEmpty()).substringAfterLast('/').takeIf(::validName) ?: "upload"
  }

  companion object {
    /** Under the cache: files that were given to other apps to show. */
    const val OPENED = "open"
  }

  fun close(after: CoroutineScope) {
    scope.cancel()
    after.launch { files.close() }
  }
}

/** What was cut or copied, for the folder it goes to. Works within one tab. */
data class Clip(val paths: List<String>, val cut: Boolean)
