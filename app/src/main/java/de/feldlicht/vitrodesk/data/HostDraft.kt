package de.feldlicht.vitrodesk.data

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A server as the form shows it. Lists are lines of text there. */
data class HostDraft(
  val name: String = "",
  val address: String = "",
  val port: Int = 22,
  val username: String = "",
  /** [PASSWORD], [KEY], [SAVED], or what the form does not know. */
  val auth: String = PASSWORD,
  val password: String = "",
  val key: String = "",
  val keyPassword: String = "",
  val credentialId: Long? = null,
  val folder: String = "",
  val tags: List<String> = emptyList(),
  val color: String? = null,
  val icon: String? = null,
  val notes: String = "",
  val jumps: List<Long> = emptyList(),
  val oldAlgorithms: Boolean = false,
  val keepalive: Int = 30,
  /** One NAME=value in each line. */
  val environment: String = "",
  /** Ports before the login, like "7000, 8000/udp". */
  val knock: String = "",
  val proxyAddress: String = "",
  val proxyPort: Int = 1080,
  val proxyUser: String = "",
  val proxyPassword: String = "",
  /** Several proxies in a row, which the form can't show. */
  val proxyChain: Boolean = false,
  /** The ways in that are on. One of them at least. */
  val ssh: Boolean = true,
  val telnet: Way = Way(port = 23),
  val vnc: Way = Way(port = 5900),
  val sudoPassword: String = "",
  val autoTmux: Boolean = false,
  val askTmux: Boolean = false,
  val startSnippet: String? = null,
  val mac: String = "",
  /** Waits between knocks that were not the usual ones, kept by port. */
  private val delays: Map<String, Long> = emptyMap(),
) {
  /** VNC or Telnet of a server. */
  data class Way(val on: Boolean = false, val port: Int, val user: String = "", val password: String = "")

  val macValid: Boolean get() = mac.isBlank() || macBytes(mac) != null

  /** The settings the old app calls plugins. What is not shown here stays as it was [before]. */
  internal fun plugins(before: Host?): JsonObject {
    fun part(id: String, vararg values: Pair<String, JsonElement?>): Pair<String, JsonElement> =
      id to JsonObject((before?.plugin(id).orEmpty() + values.mapNotNull { (k, v) -> v?.let { k to it } }).filterKeys { k -> values.none { it.first == k && it.second == null } })
    val desktop = listOfNotNull(
      "enableVnc" to JsonPrimitive(vnc.on), "vncPort" to JsonPrimitive(vnc.port),
      "enableTelnet" to JsonPrimitive(telnet.on), "telnetPort" to JsonPrimitive(telnet.port),
      // A server that is only RDP says so with its type. The type goes, so the switch has to say it.
      before?.takeIf { it.type == "rdp" }?.let { "enableRdp" to JsonPrimitive(true) }, before?.takeIf { it.type == "rdp" }?.let { "rdpPort" to JsonPrimitive(it.port) },
    )
    val snippet: JsonElement? = startSnippet?.let { id -> id.toLongOrNull()?.let(::JsonPrimitive) ?: JsonPrimitive(id) }
    return JsonObject(
      before?.plugins.orEmpty() + part("remote-desktop", *desktop.toTypedArray()) + part("ssh-terminal", "autoTmux" to JsonPrimitive(autoTmux), "autoTmuxAskWhenOne" to JsonPrimitive(askTmux)) +
        part("snippets", "startupSnippetId" to snippet) + part("wake-on-lan", "macAddress" to mac.trim().ifEmpty { null }?.let(::JsonPrimitive)),
    )
  }

  internal fun logins(before: Host?): JsonObject = JsonObject(
    before?.protocolAuth.orEmpty() + listOf("telnet" to telnet, "vnc" to vnc).filter { it.second.on }.associate { (id, way) ->
      val old = before?.protocolAuth?.get(id) as? JsonObject
      id to JsonObject(
        old.orEmpty() + mapOf("authType" to JsonPrimitive("direct"), "username" to JsonPrimitive(way.user.trim().ifEmpty { null }), "password" to JsonPrimitive(way.password.ifEmpty { null }), "credentialId" to
          // A saved login that is behind it goes as soon as something is typed.
          if (way.user.isBlank() && way.password.isEmpty()) old?.get("credentialId") ?: JsonNull else JsonNull),
      )
    },
  )

  internal fun options(): Map<String, JsonElement> = mapOf(
    "allowLegacyAlgorithms" to JsonPrimitive(oldAlgorithms),
    "keepaliveInterval" to JsonPrimitive(keepalive),
    "environmentVariables" to JsonArray(
      environment.lines().filter { it.substringBefore('=').isNotBlank() }
        .map { buildJsonObject { put("key", it.substringBefore('=').trim()); put("value", it.substringAfter('=', "")) } },
    ),
  )

  internal fun knocks(): List<JsonObject> = knockParts().mapNotNull { part ->
    val port = part.substringBefore('/').trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return@mapNotNull null
    buildJsonObject {
      put("port", port)
      put("protocol", if (part.endsWith("/udp", ignoreCase = true)) "udp" else "tcp")
      put("delay", delays[part.lowercase()] ?: 100L)
    }
  }

  private fun knockParts() = knock.split(',', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }

  val knockValid: Boolean get() = knockParts().all { Regex("""\d{1,5}(/(udp|tcp))?""", RegexOption.IGNORE_CASE).matches(it) && it.substringBefore('/').toInt() in 1..65535 }

  /** The same server, not saved, for a login that is only tried. */
  fun toHost(known: Host?): Host = Host(
    id = Hosts.unsavedId(), syncId = "", type = "ssh", name = name.trim().ifEmpty { null }, address = address.trim(), port = port,
    username = username.trim(), folder = null, tags = emptyList(), pinned = false, sortOrder = null,
    authType = when (auth) { PASSWORD -> if (password.isEmpty()) "none" else "password"; SAVED -> "credential"; else -> auth },
    password = password.ifEmpty { null }, key = key.ifBlank { null }, keyPassword = keyPassword.ifEmpty { null },
    credentialId = credentialId.takeIf { auth == SAVED },
    overrideCredentialUsername = known?.overrideCredentialUsername == true, forceKeyboardInteractive = known?.forceKeyboardInteractive == true,
    sshPort = port, jumpHostIds = jumps, options = JsonObject(known?.options.orEmpty() + options()),
    proxy = if (proxyChain) known?.proxy else if (proxyAddress.isBlank()) null
    else SavedProxy(proxyAddress.trim(), proxyPort, proxyUser.trim(), proxyPassword, JsonArray(emptyList())),
    knocks = JsonArray(knocks()), hostKey = known?.hostKey?.takeIf { known.address == address.trim() && (known.sshPort ?: known.port) == port },
    notes = null, plugins = plugins(known), protocolAuth = logins(known), sudoPassword = sudoPassword.ifEmpty { null }, withSsh = ssh,
  )

  companion object {
    const val PASSWORD = "password"
    const val KEY = "key"
    const val SAVED = "credential"

    private fun way(host: Host, id: String) = host.loginFor(id).let { (user, password, _) -> Way(host.type == id || id in host.more, host.portFor(id), user.orEmpty(), password.orEmpty()) }

    fun of(host: Host): HostDraft {
      val knocks = host.knocks.filterIsInstance<JsonObject>().mapNotNull { k ->
        val port = k["port"].asLong() ?: return@mapNotNull null
        (if (k["protocol"].asText() == "udp") "$port/udp" else "$port") to (k["delay"].asLong() ?: 100L)
      }
      return HostDraft(
        name = host.name.orEmpty(), address = host.address, port = host.sshPort ?: host.port, username = host.username,
        auth = if (host.authType == "none") PASSWORD else host.authType,
        password = host.password.orEmpty(), key = host.key.orEmpty(), keyPassword = host.keyPassword.orEmpty(), credentialId = host.credentialId,
        folder = host.folder.orEmpty(), tags = host.tags, color = host.color, icon = host.icon, notes = host.notes.orEmpty(), jumps = host.jumpHostIds,
        oldAlgorithms = host.options["allowLegacyAlgorithms"].asFlag(), keepalive = (host.options["keepaliveInterval"].asLong() ?: 30L).coerceIn(0, 86_400).toInt(),
        environment = (host.options["environmentVariables"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
          .joinToString("\n") { "${it["key"].asText().orEmpty()}=${it["value"].asText().orEmpty()}" },
        knock = knocks.joinToString(", ") { it.first }, delays = knocks.toMap(),
        proxyAddress = host.proxy?.host.orEmpty(), proxyPort = host.proxy?.port ?: 1080, proxyUser = host.proxy?.username.orEmpty(),
        proxyPassword = host.proxy?.password.orEmpty(), proxyChain = !host.proxy?.chain.isNullOrEmpty(),
        ssh = host.type == "ssh" && host.withSsh, telnet = way(host, "telnet"), vnc = way(host, "vnc"),
        sudoPassword = host.sudoPassword.orEmpty(), autoTmux = host.autoTmux, askTmux = host.askTmux, startSnippet = host.startSnippet, mac = host.mac.orEmpty(),
      )
    }
  }
}
