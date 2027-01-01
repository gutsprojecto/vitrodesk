package de.feldlicht.vitrodesk.data

import android.content.ContentValues
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** What a new server starts with, for all or for one folder. */
data class HostDefaults(val username: String? = null, val port: Int? = null, val credentialId: Long? = null) {
  /** What is missing here comes from [other]. */
  fun orElse(other: HostDefaults) = HostDefaults(username ?: other.username, port ?: other.port, credentialId ?: other.credentialId)
}

class Hosts(private val db: Database) {
  suspend fun all(): List<Host> = db.read { d ->
    d.rows("SELECT * FROM ssh_data") { it.toHost() }
      .sortedWith(compareByDescending<Host> { it.pinned }.thenBy { it.sortOrder ?: Long.MAX_VALUE }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title })
  }

  suspend fun get(id: Long): Host? = db.read { d -> d.rows("SELECT * FROM ssh_data WHERE id = ?", id) { it.toHost() }.firstOrNull() }

  /** Adds a server, or changes only what the form shows of a saved one. */
  suspend fun save(id: Long?, draft: HostDraft): Long = db.write { d ->
    val before = id?.let { d.rows("SELECT * FROM ssh_data WHERE id = ?", it) { c -> c.toHost() }.firstOrNull() }
    val values = ContentValues().apply {
      put("name", draft.name.trim().ifEmpty { null })
      put("ip", draft.address.trim())
      put("port", draft.port)
      put("username", draft.username.trim())
      put("folder", draft.folder.trim().ifEmpty { null })
      put("tags", JsonArray(draft.tags.map(::JsonPrimitive)).toString())
      put("notes", draft.notes.trim().ifEmpty { null })
      put("color", draft.color)
      put("icon", draft.icon)
      put("updated_at", now())
      when (draft.auth) {
        HostDraft.PASSWORD -> login(if (draft.password.isEmpty()) "none" else "password", password = draft.password)
        HostDraft.KEY -> login("key", key = draft.key, keyPassword = draft.keyPassword)
        HostDraft.SAVED -> login("credential", credential = draft.credentialId)
        // Another way to log in, which the form does not know, stays as it is.
        else -> {}
      }
      put("jump_hosts", if (draft.jumps.isEmpty()) null else buildJsonArray { for (jump in draft.jumps) add(buildJsonObject { put("hostId", jump) }) }.toString())
      put("ssh_options", JsonObject(before?.options.orEmpty() + draft.options()).toString())
      put("port_knock_sequence", draft.knocks().ifEmpty { null }?.let { JsonArray(it).toString() })
      put("use_socks5", if (draft.proxyAddress.isBlank() && !draft.proxyChain) 0 else 1)
      // A chain of proxies has no fields in the form and stays.
      if (!draft.proxyChain) {
        put("socks5_host", draft.proxyAddress.trim().ifEmpty { null })
        put("socks5_port", draft.proxyPort)
        put("socks5_username", draft.proxyUser.trim().ifEmpty { null })
        put("socks5_password", draft.proxyPassword.ifEmpty { null })
      }
      put("ssh_port", draft.port)
      // What the server is, the switches say. The older way with a type of its own is not written any more.
      put("connection_type", "ssh")
      put("enable_ssh", if (draft.ssh) 1 else 0)
      put("sudo_password", draft.sudoPassword.ifEmpty { null })
      put("plugin_settings", draft.plugins(before).toString())
      put("protocol_auth", draft.logins(before).toString())
      // A key belongs to an address. At a new one the question comes again.
      val moved = before == null || before.address != draft.address.trim() || (before.sshPort ?: before.port) != draft.port
      val known = keys[place(draft.address.trim(), draft.port)]
      if (known != null || moved) {
        put("host_key_fingerprint", known?.blobHex)
        put("host_key_type", known?.type)
      }
    }
    if (id != null) {
      d.update("ssh_data", SQLiteDatabase.CONFLICT_ABORT, values, "id = ?", arrayOf(id.toString()))
      id
    } else {
      values.put("sync_id", UUID.randomUUID().toString())
      d.insertOrThrow("ssh_data", null, values)
    }
  }

  private fun ContentValues.login(type: String, password: String = "", key: String = "", keyPassword: String = "", credential: Long? = null) {
    put("auth_type", type)
    put("password", password.ifEmpty { null })
    put("key", key.trim().ifEmpty { null })
    put("key_password", keyPassword.ifEmpty { null })
    put("credential_id", credential)
  }

  suspend fun setTunnels(host: Host, tunnels: List<Tunnel>) = db.write { d ->
    val plugins = d.rows("SELECT * FROM ssh_data WHERE id = ?", host.id) { it.toHost() }.firstOrNull()?.plugins ?: return@write
    val part = JsonObject((plugins["tunnels"] as? JsonObject).orEmpty() + mapOf("enableTunnel" to JsonPrimitive(tunnels.isNotEmpty()), "tunnelConnections" to JsonArray(tunnels.map { it.json() })))
    d.execSQL("UPDATE ssh_data SET plugin_settings = ?, updated_at = ? WHERE id = ?", arrayOf<Any?>(JsonObject(plugins + ("tunnels" to part)).toString(), now(), host.id))
  }

  /** With all that is kept by its name. */
  suspend fun remove(id: Long) = db.write { d ->
    for (table in listOf("command_history", "host_prefs", "metric_samples")) d.execSQL("DELETE FROM $table WHERE host_sync_id = (SELECT sync_id FROM ssh_data WHERE id = ?)", arrayOf<Any?>(id))
    d.delete("ssh_data", "id = ?", arrayOf(id.toString()))
  }

  suspend fun setPinned(id: Long, pinned: Boolean) =
    db.write { d -> d.execSQL("UPDATE ssh_data SET pin = ?, updated_at = ? WHERE id = ?", arrayOf<Any?>(if (pinned) 1 else 0, now(), id)) }

  /** Small things kept for one server, as "always" for its saved password. */
  suspend fun pref(host: Host, key: String): String? = db.read { d -> d.rows("SELECT value FROM host_prefs WHERE host_sync_id = ? AND key = ?", host.syncId, key) { it.text("value") }.firstOrNull() }

  suspend fun setPref(host: Host, key: String, value: String?) = db.write(quiet = true) { d ->
    d.execSQL("DELETE FROM host_prefs WHERE host_sync_id = ? AND key = ?", arrayOf<Any?>(host.syncId, key))
    if (value != null) d.execSQL("INSERT INTO host_prefs (host_sync_id, key, value, updated_at) VALUES (?, ?, ?, ?)", arrayOf<Any?>(host.syncId, key, value, now()))
  }

  // Keys of servers

  /** Trusted for servers that are not saved, by address, until the app ends. */
  private val keys = ConcurrentHashMap<String, SavedHostKey>()
  private fun place(address: String, port: Int) = "[$address]:$port"

  /** The key trusted for this server, read again: another tab may have just asked. */
  suspend fun trusted(host: Host): SavedHostKey? =
    if (host.id > 0) get(host.id)?.hostKey else keys[place(host.address, host.sshPort ?: host.port)] ?: host.hostKey

  suspend fun trust(host: Host, blobHex: String, type: String, changed: Boolean) {
    if (host.id <= 0) {
      keys[place(host.address, host.sshPort ?: host.port)] = SavedHostKey(blobHex, type)
      return
    }
    db.write { d ->
      d.execSQL(
        """UPDATE ssh_data SET host_key_fingerprint = ?, host_key_type = ?, host_key_algorithm = 'sha256',
           host_key_first_seen = ?, host_key_last_verified = ?,
           host_key_changed_count = COALESCE(host_key_changed_count, 0) + ? WHERE id = ?""",
        arrayOf<Any?>(blobHex, type, now(), now(), if (changed) 1 else 0, host.id),
      )
    }
  }

  // Saved logins

  suspend fun credentials(): List<Credential> =
    db.read { d -> d.rows("SELECT * FROM ssh_credentials") { it.toCredential() }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }) }

  suspend fun credential(id: Long): Credential? =
    db.read { d -> d.rows("SELECT * FROM ssh_credentials WHERE id = ?", id) { it.toCredential() }.firstOrNull() }

  /** An [Credential.id] of 0 adds it. */
  suspend fun saveCredential(login: Credential): Long = db.write { d ->
    val values = ContentValues().apply {
      put("name", login.name.trim())
      put("username", login.username?.trim()?.ifEmpty { null })
      put("auth_type", if (login.hasKey) "key" else "password")
      put("password", login.password?.ifEmpty { null })
      put("key", login.key?.trim()?.ifEmpty { null })
      // The old app kept a second copy here; it must not outlive the key.
      put("private_key", null as String?)
      put("public_key", null as String?)
      put("key_password", login.keyPassword?.ifEmpty { null })
      put("cert_public_key", login.certificate?.trim()?.ifEmpty { null })
      put("updated_at", now())
    }
    if (login.id > 0) {
      d.update("ssh_credentials", SQLiteDatabase.CONFLICT_ABORT, values, "id = ?", arrayOf(login.id.toString()))
      login.id
    } else {
      values.put("sync_id", UUID.randomUUID().toString())
      d.insertOrThrow("ssh_credentials", null, values)
    }
  }

  /** The servers that used it stay and say that it is missing. */
  suspend fun removeCredential(id: Long) = db.write { d -> d.delete("ssh_credentials", "id = ?", arrayOf(id.toString())) }

  // Folders: a server only knows the name of its folder. A path has " / " between its parts.

  /** Renames a folder and all below it. An empty [to] takes the servers out of it. */
  suspend fun renameFolder(from: String, to: String) = db.write { d ->
    val name = to.trim()
    for (host in d.rows("SELECT * FROM ssh_data") { it.toHost() }) {
      val folder = host.folder?.let { movedFolder(it, from, name) } ?: continue
      d.execSQL("UPDATE ssh_data SET folder = ?, updated_at = ? WHERE id = ?", arrayOf<Any?>(folder.ifEmpty { null }, now(), host.id))
    }
    for ((id, old) in d.rows("SELECT id, name FROM ssh_folders") { it.number("id")!! to it.text("name").orEmpty() }) {
      val folder = movedFolder(old, from, name) ?: continue
      if (folder.isEmpty()) {
        d.execSQL("DELETE FROM host_defaults WHERE folder_sync_id = (SELECT sync_id FROM ssh_folders WHERE id = ?)", arrayOf<Any?>(id))
        d.execSQL("DELETE FROM ssh_folders WHERE id = ?", arrayOf<Any?>(id))
      } else d.execSQL("UPDATE ssh_folders SET name = ?, updated_at = ? WHERE id = ?", arrayOf<Any?>(folder, now(), id))
    }
  }

  // What new servers start with. A null folder stands for all.

  suspend fun defaults(folder: String?): HostDefaults = db.read { d -> readDefaults(d, folder) }

  /** The nearest value wins: the folder, those around it, then what holds for all. */
  suspend fun defaultsFor(folder: String): HostDefaults = db.read { d ->
    folderPath(folder).reversed().map { readDefaults(d, it) }.plus(readDefaults(d, null)).reduce(HostDefaults::orElse)
  }

  private fun readDefaults(d: SQLiteDatabase, folder: String?): HostDefaults {
    val pick: (android.database.Cursor) -> Pair<String, JsonElement> = { it.text("key").orEmpty() to parseJson(it.text("value")) }
    val rows = (
      if (folder == null) d.rows("SELECT key, value FROM host_defaults WHERE level = 'user' AND namespace = 'core'", map = pick)
      else d.rows("SELECT key, value FROM host_defaults WHERE level = 'folder' AND namespace = 'core' AND folder_sync_id IN (SELECT sync_id FROM ssh_folders WHERE name = ?)", folder, map = pick)
    ).toMap()
    return HostDefaults(
      username = rows["username"].asText()?.ifBlank { null },
      port = rows["sshPort"].asLong()?.toInt()?.takeIf { it in 1..65535 },
      // One that was deleted since would keep every new server from being saved.
      credentialId = (rows["auth"] as? JsonObject)?.takeIf { it["authType"].asText() == "credential" }?.get("credentialId").asLong()
        ?.takeIf { id -> d.rows("SELECT id FROM ssh_credentials WHERE id = ?", id) { }.isNotEmpty() },
    )
  }

  suspend fun setDefaults(folder: String?, defaults: HostDefaults) = db.write { d ->
    val sync = folder?.let { name ->
      d.rows("SELECT sync_id FROM ssh_folders WHERE name = ?", name) { it.text("sync_id")!! }.firstOrNull() ?: UUID.randomUUID().toString().also {
        d.execSQL("INSERT INTO ssh_folders (sync_id, name) VALUES (?, ?)", arrayOf<Any?>(it, name))
      }
    }
    fun set(key: String, value: JsonElement?) {
      val id = if (sync == null) "u:core.$key" else "f:$sync:core.$key"
      d.execSQL("DELETE FROM host_defaults WHERE sync_id = ?", arrayOf<Any?>(id))
      if (value != null) d.execSQL(
        "INSERT INTO host_defaults (sync_id, level, folder_sync_id, namespace, key, value, updated_at) VALUES (?, ?, ?, 'core', ?, ?, ?)",
        arrayOf<Any?>(id, if (sync == null) "user" else "folder", sync, key, value.toString(), now()),
      )
    }
    set("username", defaults.username?.trim()?.ifEmpty { null }?.let(::JsonPrimitive))
    set("sshPort", defaults.port?.let(::JsonPrimitive))
    set("auth", defaults.credentialId?.let { buildJsonObject { put("authType", "credential"); put("credentialId", it) } })
  }

  companion object {
    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val unsaved = AtomicLong(-1)

    internal fun now(): String = LocalDateTime.now(ZoneOffset.UTC).format(TIME)

    /** For a server that is used but not saved. */
    fun unsavedId(): Long = unsaved.getAndDecrement()

    private fun parseJson(text: String?): JsonElement = jsonArray("[${text ?: "null"}]").firstOrNull() ?: JsonNull
  }
}

private const val BETWEEN = " / "

/** "a / b" gives "a" and "a / b". */
internal fun folderPath(folder: String): List<String> =
  folder.split(BETWEEN).filter { it.isNotBlank() }.runningReduce { path, part -> path + BETWEEN + part }

/** The new name of [folder] when [from] is renamed to [to], or null when it is not concerned. */
internal fun movedFolder(folder: String, from: String, to: String): String? = when {
  folder == from -> to
  folder.startsWith(from + BETWEEN) -> if (to.isEmpty()) folder.removePrefix(from + BETWEEN) else to + folder.removePrefix(from)
  else -> null
}
