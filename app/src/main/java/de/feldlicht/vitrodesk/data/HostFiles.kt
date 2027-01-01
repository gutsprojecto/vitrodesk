package de.feldlicht.vitrodesk.data

import android.content.ContentValues
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.zetetic.database.sqlcipher.SQLiteDatabase

/** Servers read from a file, not saved yet. [refused] are entries that are no usable server. */
class HostFile(val rows: List<JsonObject>, val logins: List<JsonObject>, val refused: Int)

/**
 * Servers in and out of files: the host file of Termix and VitroDesk, and `~/.ssh/config`.
 * Both become the same rows, with the names of that file.
 */
class HostFiles(private val db: Database, private val hosts: Hosts) {
  class Result(val added: Int, val changed: Int, val skipped: Int, val failed: Int)

  /** Saves the servers of a file. One with the same address, port and user is there already. */
  suspend fun import(file: HostFile, overwrite: Boolean): Result = db.write { d ->
    val logins = saveLogins(d, file.logins)
    val before = d.rows("SELECT * FROM ssh_data") { it.toHost() }
    val there = before.associateTo(HashMap()) { place(it.address, it.portFor(it.kind), it.username) to it.id }
    val ids = HashMap<Long, Long>()
    val written = ArrayList<Pair<Long, JsonObject>>()
    var added = 0
    var changed = 0
    var skipped = 0
    var failed = file.refused
    for (row in file.rows) {
      val at = place(row["ip"].word()!!, row["port"].asLong()!!.toInt(), row["username"].word().orEmpty())
      val known = there[at]
      val id = when {
        known != null && !overwrite -> { skipped++; known }
        else -> {
          val values = values(row, logins)
          if (values == null) { failed++; continue }
          if (known != null) {
            // Null for one that the same file brought: the later entry counts.
            before.find { it.id == known }?.let { old ->
              for (column in untold(row, old)) values.remove(column)
              values.put("plugin_settings", merged(old.plugins, row["pluginSettings"]).toString())
              values.put("ssh_options", merged(old.options, row["sshOptions"]).toString())
            }
            d.update("ssh_data", SQLiteDatabase.CONFLICT_ABORT, values, "id = ?", arrayOf(known.toString())); changed++; known
          }
          else { values.put("sync_id", UUID.randomUUID().toString()); added++; d.insertOrThrow("ssh_data", null, values) }.also { written += it to row }
        }
      }
      there[at] = id
      row["exportId"].asLong()?.let { ids[it] = id }
    }
    // Now that every server has its number here.
    for ((id, row) in written) {
      if ("jumpHosts" !in row && before.any { it.id == id }) continue
      val jumps = jumps(row).mapNotNull(ids::get).filter { it != id }
      d.execSQL("UPDATE ssh_data SET jump_hosts = ? WHERE id = ?", arrayOf<Any?>(if (jumps.isEmpty()) null else buildJsonArray { for (j in jumps) add(buildJsonObject { put("hostId", j) }) }.toString(), id))
    }
    Result(added, changed, skipped, failed)
  }

  /** The logins a file without secrets names. New ones have to be filled in. */
  private fun saveLogins(d: SQLiteDatabase, wanted: List<JsonObject>): Map<String, Long> {
    val ids = d.rows("SELECT id, name FROM ssh_credentials") { it.text("name").orEmpty().lowercase() to it.number("id")!! }.toMap(HashMap())
    for (login in wanted) {
      val alias = login["alias"].word() ?: continue
      val name = login["name"].word() ?: alias
      ids[alias.lowercase()] = ids[name.lowercase()] ?: d.insertOrThrow("ssh_credentials", null, ContentValues().apply {
        put("sync_id", UUID.randomUUID().toString())
        put("name", name)
        put("username", login["username"].word())
        put("auth_type", if (login["authType"].asText() == "key") "key" else "password")
      }).also { ids[name.lowercase()] = it }
    }
    return ids
  }

  private fun values(row: JsonObject, logins: Map<String, Long>): ContentValues? {
    val type = row["connectionType"].word() ?: "ssh"
    val login = row["credentialAlias"].word()?.let { logins[it.lowercase()] }
    fun raw(name: String) = row[name].asText()?.ifEmpty { null }
    val auth = (row["authType"].word() ?: "password").let { if (it != "credential" || login != null) it else if (raw("key") != null) "key" else if (raw("password") != null) "password" else return null }
    val port = row["port"].asLong()!!.toInt()
    return ContentValues().apply {
      put("connection_type", type)
      put("enable_ssh", if (type == "ssh") 1 else 0)
      put("name", row["name"].word())
      put("ip", row["ip"].word())
      put("port", port)
      if (type == "ssh") put("ssh_port", port)
      put("username", row["username"].word().orEmpty())
      put("folder", row["folder"].word())
      put("tags", JsonArray(tags(row["tags"]).map(::JsonPrimitive)).toString())
      put("pin", if (row["pin"].asFlag()) 1 else 0)
      put("notes", row["notes"].word())
      put("color", row["color"].word())
      put("icon", row["icon"].word())
      put("auth_type", if (auth == "password" && raw("password") == null) "none" else auth)
      put("password", raw("password").takeIf { auth == "password" })
      put("key", raw("key").takeIf { auth == "key" })
      put("key_password", raw("keyPassword").takeIf { auth == "key" })
      put("credential_id", login.takeIf { auth == "credential" })
      put("override_credential_username", if (row["overrideCredentialUsername"].asFlag()) 1 else 0)
      put("force_keyboard_interactive", if (row["forceKeyboardInteractive"].asFlag()) "true" else null)
      put("sudo_password", raw("sudoPassword"))
      put("ssh_options", (row["sshOptions"] as? JsonObject)?.toString())
      put("plugin_settings", (row["pluginSettings"] as? JsonObject)?.toString())
      put("protocol_auth", (row["protocolAuth"] as? JsonObject)?.toString())
      put("port_knock_sequence", (row["portKnockSequence"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.toString())
      put("use_socks5", if (row["useSocks5"].asFlag()) 1 else 0)
      put("socks5_host", row["socks5Host"].word())
      put("socks5_port", row["socks5Port"].asLong())
      put("socks5_username", row["socks5Username"].word())
      put("socks5_password", raw("socks5Password"))
      put("socks5_proxy_chain", (row["socks5ProxyChain"] as? JsonArray)?.takeIf { it.isNotEmpty() }?.toString())
      put("updated_at", Hosts.now())
    }
  }

  /** All servers as a file. Without [secrets] it can be given away: nobody gets in with it. */
  suspend fun export(secrets: Boolean): String {
    val logins = hosts.credentials().associateBy { it.id }
    val all = hosts.all()
    val used = all.filter { it.authType == "credential" }.mapNotNull { logins[it.credentialId] }.distinct()
    return buildJsonObject {
      put("version", "1")
      put("exportedAt", Instant.now().toString())
      if (!secrets) put("credentials", buildJsonArray {
        for (l in used) add(buildJsonObject { put("alias", l.name); put("name", l.name); put("authType", if (l.hasKey) "key" else "password"); put("username", l.username) })
      })
      put("hosts", JsonArray(all.map { row(it, logins[it.credentialId].takeIf { _ -> it.authType == "credential" }, secrets) }))
    }.toString()
  }

  companion object {
    private val AUTH = setOf("password", "key", "credential", "none", "tailscale")

    private fun place(address: String, port: Int, user: String) = "$address:$port:$user"
    private fun JsonElement?.word() = asText()?.trim()?.ifEmpty { null }
    private fun tags(value: JsonElement?): List<String> = (if (value is JsonArray) value.mapNotNull { it.asText() } else value.asText().orEmpty().split(',')).map { it.trim() }.filter { it.isNotEmpty() }

    private val COLUMNS = mapOf(
      "name" to "name", "folder" to "folder", "tags" to "tags", "pin" to "pin", "notes" to "notes", "color" to "color", "icon" to "icon",
      "override_credential_username" to "overrideCredentialUsername", "force_keyboard_interactive" to "forceKeyboardInteractive",
      "port_knock_sequence" to "portKnockSequence", "sudo_password" to "sudoPassword",
    )
    private val LOGIN = setOf("auth_type", "password", "key", "key_password", "credential_id")
    private val PROXY = setOf("use_socks5", "socks5_host", "socks5_port", "socks5_username", "socks5_password", "socks5_proxy_chain")

    /**
     * What a file says nothing about, for a server that is here already: a file without secrets must
     * not take them away, and an ssh config knows neither folders nor colors.
     */
    internal fun untold(row: JsonObject, old: Host): Set<String> = buildSet {
      for ((column, name) in COLUMNS) if (row[name] == null || row[name] == JsonNull) add(column)
      if (row["password"].asText().isNullOrEmpty() && row["key"].asText().isNullOrEmpty()) addAll(LOGIN)
      if ((row["protocolAuth"] as? JsonObject).isNullOrEmpty()) add("protocol_auth")
      if ("useSocks5" !in row) addAll(PROXY)
      // A password belongs to its proxy.
      else if (row["socks5Password"].asText().isNullOrEmpty() && row["socks5Host"].word() == old.proxy?.host) { add("socks5_password"); add("socks5_proxy_chain") }
    }

    /** [new] over [old], and the same for the objects in them. */
    internal fun merged(old: JsonObject, new: JsonElement?): JsonObject =
      JsonObject(old + (new as? JsonObject).orEmpty().mapValues { (k, v) -> val was = old[k]; if (v is JsonObject && was is JsonObject) merged(was, v) else v })

    private fun jumps(row: JsonObject): List<Long> = (row["jumpHosts"] as? JsonArray).orEmpty().mapNotNull { (if (it is JsonObject) it["hostId"] else it).asLong() }

    internal fun row(host: Host, login: Credential?, secrets: Boolean): JsonObject = buildJsonObject {
      val kind = host.kind
      fun secret(name: String, value: String?) = put(name, value.takeIf { secrets })
      put("exportId", host.id)
      put("connectionType", kind)
      put("name", host.title)
      put("ip", host.address)
      put("port", host.portFor(kind))
      put("username", login?.username?.takeIf { secrets && !host.overrideCredentialUsername && host.username.isEmpty() } ?: host.username)
      put("folder", host.folder)
      put("tags", JsonArray(host.tags.map(::JsonPrimitive)))
      put("pin", host.pinned)
      put("notes", host.notes)
      put("color", host.color)
      put("icon", host.icon)
      put("pluginSettings", if (secrets) host.plugins else scrubbed(host.plugins))
      put("protocolAuth", if (secrets) host.protocolAuth else JsonObject(emptyMap()))
      // With its secrets a saved login becomes that of the server itself.
      put("authType", if (login == null || !secrets) host.authType else if (login.hasKey) "key" else "password")
      if (login != null && !secrets) put("credentialAlias", login.name)
      secret("password", if (login != null) login.password else host.password)
      secret("key", if (login != null) login.key else host.key)
      secret("keyPassword", if (login != null) login.keyPassword else host.keyPassword)
      secret("sudoPassword", host.sudoPassword)
      put("overrideCredentialUsername", host.overrideCredentialUsername)
      put("forceKeyboardInteractive", host.forceKeyboardInteractive)
      put("jumpHosts", if (host.jumpHostIds.isEmpty()) JsonNull else buildJsonArray { for (j in host.jumpHostIds) add(buildJsonObject { put("hostId", j) }) })
      // Variables may hold anything, a token too.
      put("sshOptions", if (secrets) host.options else JsonObject(host.options - "environmentVariables"))
      if (host.knocks.isNotEmpty() && secrets) put("portKnockSequence", host.knocks)
      host.proxy?.let { p ->
        put("useSocks5", true); put("socks5Host", p.host); put("socks5Port", p.port); put("socks5Username", p.username)
        secret("socks5Password", p.password)
        if (p.chain.isNotEmpty() && secrets) put("socks5ProxyChain", p.chain)
      }
    }

    private val SECRET = Regex("pass(word|phrase)?|secret|token|private|key$", RegexOption.IGNORE_CASE)

    internal fun scrubbed(value: JsonObject): JsonObject = JsonObject(value.filterNot { (k, v) -> v is JsonPrimitive && v.isString && SECRET.containsMatchIn(k) }.mapValues { (_, v) -> clean(v) })
    private fun clean(value: JsonElement): JsonElement = when (value) { is JsonObject -> scrubbed(value); is JsonArray -> JsonArray(value.map(::clean)); else -> value }

    /** Reads either kind of file. Null when there is no server in it. */
    fun read(text: String): HostFile? {
      val start = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
      if (!start.startsWith("{") && !start.startsWith("[")) return readConfig(text)
      val whole = jsonObject(start)
      val list = whole["hosts"] as? JsonArray ?: jsonArray(start)
      if (list.isEmpty()) return null
      val rows = list.filterIsInstance<JsonObject>().filter(::usable).map { r -> if ("exportId" in r || "id" !in r) r else JsonObject(r + ("exportId" to r.getValue("id"))) }
      return HostFile(rows, (whole["credentials"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>(), list.size - rows.size)
    }

    private fun usable(row: JsonObject): Boolean {
      val ssh = (row["connectionType"].word() ?: "ssh") == "ssh"
      val auth = row["authType"].word() ?: "password"
      return row["ip"].word() != null && row["port"].asLong() in 1L..65535L && (!ssh || auth in AUTH && (row["username"].word() != null || auth == "credential"))
    }

    // ~/.ssh/config

    private class Block(val names: List<String>) { val values = HashMap<String, String>() }

    private val WORD = Regex("\"[^\"]*\"|\\S+")
    private val ENTRY = Regex("(\\S+?)(?:\\s*=\\s*|\\s+)(.+)")
    private val HOP = Regex("(?:(.+)@)?(?:\\[([^]]+)]|([^:]+))(?::(\\d+))?")

    /** Host, HostName, User, Port, IdentityFile and ProxyJump. Patterns are for many servers and left out. */
    internal fun readConfig(text: String): HostFile? {
      val blocks = ArrayList<Block>()
      var now: Block? = null
      for (line in text.lines().map { it.trim() }) {
        if (line.isEmpty() || line.startsWith("#")) continue
        val (key, value) = ENTRY.matchEntire(line)?.destructured ?: continue
        when (key.lowercase()) {
          "host" -> now = Block(WORD.findAll(value).map { it.value.trim('"') }.filter { n -> n.none { it in "*?!" } }.toList()).also { blocks += it }
          "match" -> now = null
          // As ssh does: the first one counts.
          else -> now?.values?.putIfAbsent(key.lowercase(), value.trim().trim('"'))
        }
      }
      val named = blocks.flatMap { b -> b.names.map { it to b.values } }.distinctBy { it.first }
      if (named.isEmpty()) return null
      val numbers = named.withIndex().associate { (i, n) -> n.first to i + 1L }
      return HostFile(
        named.map { (name, values) ->
          val hops = values["proxyjump"]?.takeIf { !it.equals("none", true) }?.split(',').orEmpty().mapNotNull { HOP.matchEntire(it.trim())?.groupValues }.map { it[2].ifEmpty { it[3] } }
          val outside = hops.filter { it !in numbers }
          buildJsonObject {
            put("exportId", numbers.getValue(name))
            put("connectionType", "ssh")
            put("name", name)
            put("ip", values["hostname"] ?: name)
            put("port", values["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 22)
            put("username", values["user"])
            // The file only names the key. It is asked for at the first login.
            put("authType", "none")
            put("notes", listOfNotNull(values["identityfile"]?.let { "IdentityFile $it" }, outside.takeIf { it.isNotEmpty() }?.let { "ProxyJump ${it.joinToString(",")}" }).joinToString("\n").ifEmpty { null })
            put("jumpHosts", JsonArray(hops.mapNotNull(numbers::get).map(::JsonPrimitive)))
          }
        },
        emptyList(), 0,
      )
    }
  }
}
