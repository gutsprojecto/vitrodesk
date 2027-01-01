package de.feldlicht.vitrodesk.files

import android.util.Log
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.ssh.Chain
import de.feldlicht.vitrodesk.ssh.Connector
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import uniffi.termix_ssh_core.CancelToken
import uniffi.termix_ssh_core.FileEntry
import uniffi.termix_ssh_core.ProgressCallback
import uniffi.termix_ssh_core.Sftp
import uniffi.termix_ssh_core.SshException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID

/** One row of a folder. */
data class RemoteFile(
  val name: String,
  val path: String,
  val isLink: Boolean,
  /** Opens as a folder: one, or a link to one. */
  val isFolder: Boolean,
  val size: Long,
  /** Seconds since 1970, 0 when the server does not say. */
  val modified: Long,
  /** The permission bits alone. */
  val mode: Int,
  val linkTarget: String?,
  /** Number of the owner and of the group, when the server tells. */
  val owner: Long? = null,
  val group: Long? = null,
  /** A pipe, a device or a socket: reading one may never end. */
  val isSpecial: Boolean = false,
)

data class TrashItem(val id: String, val name: String, val originalPath: String, val isFolder: Boolean, val deletedAt: Instant)

class NameTaken(val name: String) : Exception(name)

/** The trash can't take it, as on another file system. Deleting for good still works. */
class TrashUnavailable(val name: String, cause: Throwable) : Exception(cause)

/** Of many files these were not brought over. */
class NotAll(val names: List<String>) : Exception(names.joinToString())

class CommandFailed(message: String) : Exception(message)

/**
 * The files of one server over a login of its own. A call that finds the connection gone logs in
 * again once.
 */
class RemoteFiles(private val host: Host, private val connector: Connector) {
  private class Open(val chain: Chain, val sftp: Sftp)

  private val lock = Mutex()
  private var current: Open? = null
  private var closed = false
  private var trash: Trash? = null

  private suspend fun session(): Open = lock.withLock {
    if (closed) throw SshException.Disconnected()
    current ?: run {
      val cancel = CancelToken()
      try {
        val chain = connector.open(host, cancel)
        val sftp = try {
          chain.session.openSftp()
        } catch (e: Throwable) {
          withContext(NonCancellable) { chain.close() }
          throw e
        }
        Open(chain, sftp).also { current = it }
      } catch (e: Throwable) {
        cancel.cancel()
        throw e
      } finally {
        cancel.destroy()
      }
    }
  }

  /** Closes this session, unless another call has replaced it already. */
  private suspend fun drop(stale: Open) = withContext(NonCancellable) {
    val mine = lock.withLock { (current === stale).also { if (it) { current = null; trash = null } } }
    if (mine) {
      runCatching { stale.sftp.shutdown() }
      stale.sftp.destroy()
      stale.chain.close()
    }
  }

  private suspend fun <T> call(block: suspend (Open) -> T): T {
    val open = session()
    return try {
      block(open)
    } catch (e: SshException) {
      if (e !is SshException.Disconnected && e !is SshException.Channel) throw e
      drop(open)
      block(session())
    }
  }

  private suspend fun <T> sftp(block: suspend (Sftp) -> T): T = call { block(it.sftp) }

  suspend fun close() {
    val open = lock.withLock { closed = true; current }
    if (open != null) drop(open)
  }

  suspend fun home(): String = sftp { it.realpath(".") }

  suspend fun list(path: String): Pair<String, List<RemoteFile>> {
    val real = sftp { it.realpath(path) }
    val rows = sftp { it.list(real) }.filter { it.name != "." && it.name != ".." }.map { it.toRemote(joinRemote(real, it.name)) }
    // What a link points to decides whether it opens as a folder.
    val few = Semaphore(LINK_LOOKUPS)
    return real to coroutineScope {
      rows.map { row ->
        async { if (!row.isLink) row else few.withPermit { row.copy(isFolder = runCatching { sftp { it.stat(row.path) }.isDir }.getOrDefault(false)) } }
      }.awaitAll()
    }
  }

  suspend fun stat(path: String): RemoteFile = sftp { it.stat(path) }.toRemote(path)

  private suspend fun exists(path: String): Boolean = sftp { s -> there(s, path) }

  suspend fun makeFolder(dir: String, name: String) = joinRemote(dir, name).let { path ->
    if (exists(path)) throw NameTaken(name)
    sftp { it.mkdir(path, null) }
  }

  suspend fun makeFile(dir: String, name: String) = joinRemote(dir, name).let { path ->
    if (exists(path)) throw NameTaken(name)
    sftp { it.writeFile(path, ByteArray(0), null) }
  }

  suspend fun rename(path: String, name: String) {
    val target = joinRemote(remoteParent(path), name)
    if (target == path) return
    // Some servers put the new name over a file that has it already.
    if (exists(target)) throw NameTaken(name)
    sftp { it.rename(path, target) }
  }

  suspend fun move(path: String, toDir: String) {
    val target = joinRemote(toDir, remoteName(path))
    if (target == path) return
    if (exists(target)) throw NameTaken(remoteName(path))
    try {
      sftp { it.rename(path, target) }
    } catch (e: SshException) {
      // SFTP can't move between file systems; mv can.
      command("mv -n -- ${shellQuote(path)} ${shellQuote(target)}", 300u)
    }
  }

  suspend fun copy(path: String, toDir: String) =
    command("cp -a -- ${shellQuote(path)} ${shellQuote(freeTarget(toDir, remoteName(path)))}", 600u)

  private suspend fun freeTarget(dir: String, name: String): String =
    joinRemote(dir, name).let { if (exists(it)) joinRemote(dir, copyName(name)) else it }

  suspend fun chmod(path: String, mode: Int) = sftp { it.chmod(path, (mode and 0xfff).toUInt()) }

  suspend fun toTrash(file: RemoteFile) {
    try {
      sftp { trash(it).put(file.path) }
    } catch (e: SshException) {
      throw TrashUnavailable(file.name, e)
    }
  }

  suspend fun removeForGood(file: RemoteFile) {
    // A link to a folder is only a link: what it points to stays.
    sftp { if (file.isFolder && !file.isLink) it.removeRecursive(file.path, null, null) else it.remove(file.path) }
  }

  suspend fun trashItems(): List<TrashItem> = sftp { trash(it).items() }
  suspend fun restore(id: String) = sftp { trash(it).restore(id) }
  suspend fun emptyTrash() = sftp { s -> trash(s).let { t -> t.items(keepOld = true).forEach { t.remove(it.id) } } }

  /** The text, or null for a file that could not be written back as it was: binary, or not UTF-8. */
  suspend fun readText(path: String): String? = sftp { it.readFile(path, MAX_TEXT.toULong()) }.let(::readable)

  suspend fun writeText(path: String, text: String) = sftp { it.writeFile(path, text.toByteArray(), null) }

  suspend fun download(remote: String, local: String, onProgress: (Long, Long) -> Unit) =
    transfer(onProgress) { sftp, progress, cancel -> sftp.download(remote, local, 0u, progress, cancel) }

  /** Never writes over a file that is there: the upload gets a name of its own then. */
  suspend fun upload(local: String, dir: String, name: String, onProgress: (Long, Long) -> Unit) {
    val target = freeTarget(dir, name)
    transfer(onProgress) { sftp, progress, cancel -> sftp.upload(local, target, 0u, progress, cancel) }
  }

  private suspend fun transfer(onProgress: (Long, Long) -> Unit, block: suspend (Sftp, ProgressCallback, CancelToken) -> Unit) {
    val cancel = CancelToken()
    val progress = object : ProgressCallback {
      override fun onProgress(done: ULong, total: ULong) = onProgress(done.toLong(), total.toLong())
    }
    try {
      sftp { block(it, progress, cancel) }
    } finally {
      cancel.cancel()
      cancel.destroy()
    }
  }

  private suspend fun command(line: String, seconds: UInt) {
    val result = call { it.chain.session.exec(line, seconds, 64uL * 1024uL, null) }
    if (result.exitCode != 0u) throw CommandFailed(result.stderr.decodeToString().trim().ifEmpty { "exit ${result.exitCode}" })
  }

  private suspend fun trash(sftp: Sftp): Trash = trash ?: Trash.open(sftp).also { trash = it }

  companion object {
    const val MAX_TEXT = 2L * 1024 * 1024
    private const val LINK_LOOKUPS = 6

    internal suspend fun there(sftp: Sftp, path: String): Boolean = try {
      sftp.lstat(path)
      true
    } catch (e: SshException) {
      // A lost line is no answer.
      if (e is SshException.Disconnected || e is SshException.Channel) throw e
      false
    }
  }
}

internal fun readable(bytes: ByteArray): String? {
  if (bytes.take(8000).contains(0)) return null
  return runCatching {
    Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
      .decode(ByteBuffer.wrap(bytes)).toString()
  }.getOrNull()
}

private const val TYPE_MASK = 0xf000u
private const val TYPE_FILE = 0x8000u
private const val TYPE_FOLDER = 0x4000u
private const val TYPE_LINK = 0xa000u

private fun FileEntry.toRemote(path: String): RemoteFile {
  val kind = permissions and TYPE_MASK
  val link = isSymlink || kind == TYPE_LINK
  return RemoteFile(
    name = remoteName(path), path = path, isLink = link, isFolder = !link && (isDir || kind == TYPE_FOLDER),
    size = size.toLong(), modified = mtime.toLong(), mode = (permissions and 0xfffu).toInt(), linkTarget = linkTarget,
    owner = uid?.toLong(), group = gid?.toLong(), isSpecial = kind != 0u && kind != TYPE_FILE && kind != TYPE_FOLDER && kind != TYPE_LINK,
  )
}

/** Whether a path may go to, or come from, the trash at [root]: never the trash itself. */
internal fun canBeTrashed(path: String, root: String) = normalizeRemote(path).let { it != "/" && it != root && !it.startsWith("$root/") }

/** Reads the note of a trashed file. Throws when anything in it does not fit: its paths get used. */
internal fun trashNote(json: String, id: String, root: String): TrashItem {
  val note = Json.parseToJsonElement(json).jsonObject
  fun text(name: String) = requireNotNull(note[name]) { "No $name" }.jsonPrimitive.content
  val deletedAt = try { Instant.parse(text("deletedAt")) } catch (e: DateTimeParseException) { throw IllegalArgumentException(e) }
  require(text("id") == id && text("trashPath") == joinRemote(joinRemote(root, "files"), id) && canBeTrashed(text("originalPath"), root)) { "Not a trash item" }
  return TrashItem(id, text("name"), text("originalPath"), text("isDirectory") == "true", deletedAt)
}

/** The trash in the user's home on the server, laid out as in Termix. */
private class Trash(private val sftp: Sftp, private val root: String) {
  private val files = joinRemote(root, "files")
  private val info = joinRemote(root, "info")

  suspend fun put(path: String) {
    require(safe(path)) { "This path can't go to the trash" }
    val stat = sftp.lstat(path)
    val id = UUID.randomUUID().toString()
    val to = joinRemote(files, id)
    val note = buildJsonObject {
      put("id", id)
      put("name", remoteName(path))
      put("originalPath", path)
      put("trashPath", to)
      put("isDirectory", stat.isDir)
      put("deletedAt", Instant.now().toString())
      put("size", stat.size.toLong())
    }
    sftp.rename(path, to)
    try {
      sftp.writeFile(joinRemote(info, "$id.json"), note.toString().toByteArray(), null)
    } catch (e: Throwable) {
      withContext(NonCancellable) { runCatching { sftp.rename(to, path) } }
      throw e
    }
  }

  /** What is in the trash, newest first. What lies there longer than a week goes. */
  suspend fun items(keepOld: Boolean = false): List<TrashItem> {
    val oldest = Instant.now().minusSeconds(KEEP_DAYS * 86_400)
    return sftp.list(info).filter { it.name.endsWith(".json") }.mapNotNull { entry ->
      val item = try {
        read(entry.name.removeSuffix(".json"))
      } catch (e: IllegalArgumentException) {
        // Not a note of the trash (broken JSON is one of these too): left alone, never trusted as a path.
        Log.w("VitroDesk", "Not a trash note", e)
        return@mapNotNull null
      }
      if (!keepOld && item.deletedAt < oldest) {
        remove(item.id)
        null
      } else item
    }.sortedByDescending { it.deletedAt }
  }

  suspend fun restore(id: String) {
    val item = read(id)
    if (RemoteFiles.there(sftp, item.originalPath)) throw NameTaken(item.name)
    sftp.rename(joinRemote(files, id), item.originalPath)
    sftp.remove(joinRemote(info, "$id.json"))
  }

  suspend fun remove(id: String) {
    read(id)
    val path = joinRemote(files, id)
    if (RemoteFiles.there(sftp, path)) {
      val stat = sftp.lstat(path)
      if (stat.isDir && !stat.isSymlink) sftp.removeRecursive(path, null, null) else sftp.remove(path)
    }
    sftp.remove(joinRemote(info, "$id.json"))
  }

  private suspend fun read(id: String): TrashItem {
    require(ID.matches(id)) { "Not a trash item" }
    return trashNote(sftp.readFile(joinRemote(info, "$id.json"), 64uL * 1024uL).decodeToString(), id, root)
  }

  private fun safe(path: String) = canBeTrashed(path, root)

  companion object {
    private const val KEEP_DAYS = 7L
    private val ID = Regex("[0-9a-fA-F-]{36}")

    suspend fun open(sftp: Sftp): Trash {
      val root = joinRemote(sftp.realpath("."), ".termix-trash")
      for (dir in listOf(root, joinRemote(root, "files"), joinRemote(root, "info"))) {
        if (!RemoteFiles.there(sftp, dir)) sftp.mkdir(dir, 448u /* only the user: 0700 */)
      }
      return Trash(sftp, root)
    }
  }
}
