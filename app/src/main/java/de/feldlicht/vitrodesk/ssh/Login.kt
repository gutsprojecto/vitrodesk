package de.feldlicht.vitrodesk.ssh

import de.feldlicht.vitrodesk.data.Credential
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.data.SavedProxy
import de.feldlicht.vitrodesk.data.asFlag
import de.feldlicht.vitrodesk.data.asLong
import de.feldlicht.vitrodesk.data.asText
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import uniffi.termix_ssh_core.ConnectConfig
import uniffi.termix_ssh_core.EnvVar
import uniffi.termix_ssh_core.PortKnock
import uniffi.termix_ssh_core.ProxyHop
import uniffi.termix_ssh_core.ProxyKind

/** Something about the saved server makes a login from here impossible. */
class CannotLogin(val reason: Reason) : Exception(reason.name) {
  enum class Reason { SAVED_LOGIN_MISSING, JUMP_HOST_MISSING, UNSUPPORTED_AUTH }
}

/** One login, ready for the engine. */
data class Login(
  val config: ConnectConfig,
  val authType: String,
  /** Fills password questions of the server by itself. */
  val password: String?,
  val env: List<EnvVar>,
)

private val SUPPORTED = setOf("none", "password", "key", "credential", "tailscale")

/** Turns a saved server into a login: the linked login fills the secrets, the options the rest. */
fun loginFor(host: Host, credential: Credential?, jump: Boolean = false): Login {
  if (host.authType !in SUPPORTED) throw CannotLogin(CannotLogin.Reason.UNSUPPORTED_AUTH)
  var username = host.username
  var password = host.password?.ifEmpty { null }
  var key = host.key?.ifEmpty { null }
  var keyPassword = host.keyPassword?.ifEmpty { null }
  var certificate: String? = null
  if (host.credentialId != null && credential != null) {
    password = credential.password?.ifEmpty { null }
    key = credential.key?.ifEmpty { null }
    keyPassword = credential.keyPassword?.ifEmpty { null }
    certificate = credential.certificate?.ifEmpty { null }
    // The server's own name wins, the login's fills in.
    if (!host.overrideCredentialUsername && username.isEmpty()) username = credential.username.orEmpty()
  }
  var auth = host.authType
  if (auth == "credential") {
    if (key == null && password == null) throw CannotLogin(CannotLogin.Reason.SAVED_LOGIN_MISSING)
    auth = if (key != null) "key" else "password"
  }
  val tailscale = auth == "tailscale"
  val withKey = auth == "key"
  return Login(
    config = ConnectConfig(
      host = host.address,
      port = (host.sshPort ?: host.port).takeIf { it in 1..65535 }?.toUShort() ?: 22u,
      username = username,
      password = password.takeIf { withKey || auth == "password" },
      privateKey = key.takeIf { withKey },
      passphrase = keyPassword.takeIf { withKey },
      certificate = certificate.takeIf { withKey },
      forceKeyboardInteractive = host.forceKeyboardInteractive,
      tryKeyboard = !tailscale && (!jump || auth != "none"),
      allowLegacyAlgorithms = host.options["allowLegacyAlgorithms"].asFlag(),
      connectTimeoutSecs = if (tailscale) 60u else 20u,
      keepaliveIntervalSecs = keepalive(host.options["keepaliveInterval"].asLong()),
      keepaliveCountMax = host.options["keepaliveCountMax"].asLong()?.coerceIn(0, 1000)?.toUInt() ?: if (jump) 3u else 5u,
      proxies = proxies(host.proxy),
      portKnock = knocks(host.knocks),
      knownKeyType = null,
    ),
    authType = auth,
    password = password,
    env = environment(host.options),
  )
}

/** Seconds; 0 turns it off, anything else is at least 5. */
private fun keepalive(saved: Long?): UInt = when {
  saved == null -> 30u
  saved <= 0 -> 0u
  else -> saved.coerceIn(5, 86_400).toUInt()
}

internal fun proxies(proxy: SavedProxy?): List<ProxyHop> {
  if (proxy == null) return emptyList()
  if (proxy.chain.isNotEmpty()) return proxy.chain.filterIsInstance<JsonObject>().mapNotNull { hop ->
    val address = hop["host"].asText()?.ifEmpty { null } ?: return@mapNotNull null
    ProxyHop(
      kind = when (hop["type"].asText()) {
        "http" -> ProxyKind.HTTP
        "4", "socks4" -> ProxyKind.SOCKS4
        else -> ProxyKind.SOCKS5
      },
      host = address,
      port = port(hop["port"].asLong()) ?: 1080u,
      username = hop["username"].asText()?.ifEmpty { null },
      password = hop["password"].asText()?.ifEmpty { null },
    )
  }
  val address = proxy.host?.ifEmpty { null } ?: return emptyList()
  return listOf(
    ProxyHop(ProxyKind.SOCKS5, address, port(proxy.port?.toLong()) ?: 1080u, proxy.username?.ifEmpty { null }, proxy.password?.ifEmpty { null }),
  )
}

internal fun knocks(saved: JsonArray): List<PortKnock> = saved.filterIsInstance<JsonObject>().mapNotNull { knock ->
  PortKnock(
    port = port(knock["port"].asLong()) ?: return@mapNotNull null,
    udp = knock["protocol"].asText().equals("udp", ignoreCase = true),
    delayMs = (knock["delay"].asLong() ?: 100).coerceIn(0, 60_000).toUInt(),
  )
}

private fun environment(options: JsonObject): List<EnvVar> =
  (options["environmentVariables"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { item ->
    item["key"].asText()?.trim()?.ifEmpty { null }?.let { EnvVar(it, item["value"].asText().orEmpty()) }
  }

private fun port(value: Long?): UShort? = value?.takeIf { it in 1..65535 }?.toUShort()
