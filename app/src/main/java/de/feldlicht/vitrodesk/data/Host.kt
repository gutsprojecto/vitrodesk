package de.feldlicht.vitrodesk.data

import android.database.Cursor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** A server as saved. JSON columns stay JSON here; what needs them reads what it knows. */
data class Host(
  val id: Long,
  val syncId: String,
  /** ssh, telnet, vnc or rdp. */
  val type: String,
  val name: String?,
  val address: String,
  val port: Int,
  val username: String,
  val folder: String?,
  val tags: List<String>,
  val pinned: Boolean,
  val sortOrder: Long?,
  val authType: String,
  val password: String?,
  val key: String?,
  val keyPassword: String?,
  val credentialId: Long?,
  val overrideCredentialUsername: Boolean,
  val forceKeyboardInteractive: Boolean,
  val sshPort: Int?,
  val jumpHostIds: List<Long>,
  val options: JsonObject,
  val proxy: SavedProxy?,
  val knocks: JsonArray,
  val hostKey: SavedHostKey?,
  val notes: String?,
  val plugins: JsonObject,
  val protocolAuth: JsonObject,
  /** "#rrggbb", as picked. */
  val color: String? = null,
  val icon: String? = null,
  val sudoPassword: String? = null,
  /** False for servers of the old app that are only a desktop or Telnet. */
  val withSsh: Boolean = true,
  /** Whether the lists show if it answers. */
  val checked: Boolean = true,
) {
  /** What a press on the server opens. The old app said it with switches instead of the type. */
  val kind: String get() = if (type != "ssh" || withSsh) type else more.firstOrNull() ?: "ssh"

  /** What else a server of the old app offers beside SSH. */
  val more: List<String> get() = listOf("vnc", "telnet", "rdp").filter { it != type && plugin("remote-desktop")["enable" + it.replaceFirstChar(Char::uppercase)].asFlag() }

  fun plugin(id: String): JsonObject = plugins[id] as? JsonObject ?: JsonObject(emptyMap())

  val autoTmux: Boolean get() = plugin("ssh-terminal")["autoTmux"].asFlag()
  val askTmux: Boolean get() = plugin("ssh-terminal")["autoTmuxAskWhenOne"].asFlag()
  /** The id of a snippet, or in older data its number. */
  val startSnippet: String? get() = plugin("snippets")["startupSnippetId"].asText()?.ifBlank { null }
  val mac: String? get() = plugin("wake-on-lan")["macAddress"].asText()?.ifBlank { null }
  val tunnels: List<Tunnel> get() = (plugin("tunnels")["tunnelConnections"].let { it as? JsonArray ?: jsonArray(it.asText()) }).filterIsInstance<JsonObject>().mapNotNull(Tunnel::of)

  fun portFor(kind: String): Int = when {
    kind == "ssh" -> sshPort ?: port
    kind == type -> port
    else -> plugin("remote-desktop")["${kind}Port"].asLong()?.toInt() ?: USUAL_PORTS.getValue(kind)
  }

  /** Name, password and saved login for a way in that is not SSH. */
  fun loginFor(kind: String): Triple<String?, String?, Long?> = (protocolAuth[kind] as? JsonObject).let { l ->
    Triple(l?.get("username").asText()?.ifBlank { null }, l?.get("password").asText()?.ifEmpty { null }, l?.get("credentialId").asLong()?.takeIf { it > 0 })
  }

  val title: String get() = name?.takeIf { it.isNotBlank() } ?: address

  /** The line under the name. */
  val subtitle: String get() = (if (username.isBlank()) address else "$username@$address") + ":${portFor(kind)}"
}

val USUAL_PORTS = mapOf("ssh" to 22, "telnet" to 23, "vnc" to 5900, "rdp" to 3389)

/** The six bytes of "aa:bb:cc:dd:ee:ff", or null when that is not one. */
fun macBytes(text: String): ByteArray? = text.filter { it.isLetterOrDigit() }.takeIf { it.length == 12 && Regex("[0-9a-fA-F:. -]+").matches(text.trim()) }?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()

data class SavedProxy(
  val host: String?,
  val port: Int?,
  val username: String?,
  val password: String?,
  val chain: JsonArray,
)

/** A trusted server key: the raw blob in hex, and what kind it is. */
data class SavedHostKey(val blobHex: String, val type: String?)

data class Credential(
  val id: Long,
  val name: String,
  val username: String?,
  val password: String?,
  val key: String?,
  val keyPassword: String?,
  val certificate: String?,
) {
  /** With a key it is used, otherwise the password. */
  val hasKey: Boolean get() = !key.isNullOrBlank()
}

private val json = Json { ignoreUnknownKeys = true; isLenient = true }

private fun parse(text: String?): JsonElement? =
  text?.takeIf { it.isNotBlank() }?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() }

fun jsonObject(text: String?) = parse(text) as? JsonObject ?: JsonObject(emptyMap())
fun jsonArray(text: String?) = parse(text) as? JsonArray ?: JsonArray(emptyList())

fun JsonElement?.asText(): String? = (this as? JsonPrimitive)?.contentOrNull
/** Numbers may be saved as text. */
fun JsonElement?.asLong(): Long? =
  (this as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() ?: it.contentOrNull?.trim()?.toLongOrNull() }
fun JsonElement?.asFlag(): Boolean = (this as? JsonPrimitive)?.booleanOrNull == true

/** Tags are a JSON list, or words between commas in old rows. */
fun parseTags(text: String?): List<String> = when (val value = parse(text)) {
  is JsonArray -> value.mapNotNull { it.asText() }
  else -> text.orEmpty().split(',').map { it.trim() }
}.filter { it.isNotEmpty() }

fun Cursor.toHost() = Host(
  id = number("id")!!,
  syncId = text("sync_id")!!,
  type = text("connection_type") ?: "ssh",
  name = text("name"),
  address = text("ip").orEmpty(),
  port = number("port")?.toInt() ?: 22,
  username = text("username").orEmpty(),
  folder = text("folder")?.takeIf { it.isNotBlank() },
  tags = parseTags(text("tags")),
  pinned = flag("pin"),
  sortOrder = number("sort_order"),
  authType = text("auth_type") ?: "none",
  password = text("password"),
  key = text("key"),
  keyPassword = text("key_password"),
  credentialId = number("credential_id"),
  overrideCredentialUsername = flag("override_credential_username"),
  forceKeyboardInteractive = text("force_keyboard_interactive") in listOf("true", "1"),
  sshPort = number("ssh_port")?.toInt(),
  jumpHostIds = jsonArray(text("jump_hosts")).mapNotNull { (it as? JsonObject)?.get("hostId").asLong() }.filter { it > 0 },
  options = jsonObject(text("ssh_options")),
  proxy = if (!flag("use_socks5")) null else SavedProxy(
    host = text("socks5_host"),
    port = number("socks5_port")?.toInt(),
    username = text("socks5_username"),
    password = text("socks5_password"),
    chain = jsonArray(text("socks5_proxy_chain")),
  ),
  knocks = jsonArray(text("port_knock_sequence")),
  hostKey = text("host_key_fingerprint")?.takeIf { it.isNotBlank() }?.let { SavedHostKey(it, text("host_key_type")) },
  notes = text("notes"),
  plugins = jsonObject(text("plugin_settings")),
  protocolAuth = jsonObject(text("protocol_auth")),
  color = text("color"),
  icon = text("icon"),
  sudoPassword = text("sudo_password")?.ifEmpty { null },
  withSsh = flag("enable_ssh"),
  checked = number("status_check_enabled") != 0L,
)

fun Cursor.toCredential() = Credential(
  id = number("id")!!,
  name = text("name").orEmpty(),
  username = text("username"),
  password = text("password"),
  key = text("key") ?: text("private_key"),
  keyPassword = text("key_password"),
  certificate = text("cert_public_key"),
)
