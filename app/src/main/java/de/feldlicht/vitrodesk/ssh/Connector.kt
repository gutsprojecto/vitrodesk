package de.feldlicht.vitrodesk.ssh

import android.util.Base64
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.data.Hosts
import uniffi.termix_ssh_core.CancelToken
import uniffi.termix_ssh_core.ConnectConfig
import uniffi.termix_ssh_core.DisconnectKind
import uniffi.termix_ssh_core.HostKeyInfo
import uniffi.termix_ssh_core.KbdRequest
import uniffi.termix_ssh_core.Session
import uniffi.termix_ssh_core.SessionCallbacks
import uniffi.termix_ssh_core.SshException
import uniffi.termix_ssh_core.connect
import de.feldlicht.vitrodesk.R
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** An open login with the jump hosts it goes through. */
class Chain(val session: Session, val login: Login, private val hops: List<Session>) {
  suspend fun close() {
    for (s in listOf(session) + hops.asReversed()) {
      runCatching { s.disconnect() }
      s.destroy()
    }
  }
}

/** Logs in to servers: every jump host in order, then the server itself. */
class Connector(private val hosts: Hosts, private val prompts: Prompts) {
  suspend fun open(
    saved: Host,
    cancel: CancelToken,
    onBanner: (String) -> Unit = {},
    onLost: (DisconnectKind, String) -> Unit = { _, _ -> },
    onStep: (Int, Any?) -> Unit = { _, _ -> },
  ): Chain {
    // The newest state: a key may have been trusted since the list was read.
    val host = if (saved.id > 0) hosts.get(saved.id) ?: saved else saved
    val hops = hopsTo(host, cancel, onStep)
    try {
      onStep(R.string.log_dial, "${host.address}:${host.portFor("ssh")}")
      val login = loginFor(host, host.credentialId?.let { hosts.credential(it) })
      val session = try {
        dial(hops.lastOrNull(), host, login, cancel, onBanner, onLost)
      } catch (e: SshException) {
        // Servers behind Tailscale that refuse a login without anything take this one.
        if (login.authType != "tailscale" || (e !is SshException.Auth && e !is SshException.AuthMethodNotAvailable)) throw e
        val retry = login.copy(
          config = login.config.copy(username = login.config.username + "+password", password = "termix", tryKeyboard = false),
        )
        dial(hops.lastOrNull(), host, retry, cancel, onBanner, onLost)
      }
      onStep(R.string.log_login, session.algorithms()?.let { "${it.cipher}, ${it.kex}" })
      return Chain(session, login, hops)
    } catch (e: Throwable) {
      close(hops)
      throw e
    }
  }

  /** The jump hosts of a server, each reached through the one before. */
  suspend fun hopsTo(host: Host, cancel: CancelToken, onStep: (Int, Any?) -> Unit = { _, _ -> }): List<Session> {
    val hops = ArrayList<Session>()
    try {
      for (id in host.jumpHostIds) {
        val jump = hosts.get(id) ?: throw CannotLogin(CannotLogin.Reason.JUMP_HOST_MISSING)
        onStep(R.string.log_jump, jump.title)
        val login = loginFor(jump, jump.credentialId?.let { hosts.credential(it) }, jump = true)
        hops += dial(hops.lastOrNull(), jump, login, cancel, {}, { _, _ -> })
      }
      return hops
    } catch (e: Throwable) {
      close(hops)
      throw e
    }
  }

  suspend fun close(hops: List<Session>) = withContext(NonCancellable) {
    for (s in hops.asReversed()) {
      runCatching { s.disconnect() }
      s.destroy()
    }
  }

  /** Name and password for the desktop of a server, its own or those of a saved login. */
  suspend fun desktopLogin(host: Host): Pair<String?, String?> {
    val (user, password, credential) = host.loginFor("vnc")
    return credential?.let { hosts.credential(it) }?.let { it.username to it.password } ?: (user to password)
  }

  /** Whom a typed password was for. At another address it must not be tried. */
  private data class For(val host: Long, val place: String)
  private fun whom(host: Host) = For(host.id, host.subtitle)
  private val typedPasswords = ConcurrentHashMap<For, String>()

  /** Nothing of this server is open any more. */
  fun forget(host: Host) { typedPasswords.keys.removeAll { it.host == host.id } }

  private suspend fun dial(
    via: Session?,
    host: Host,
    login: Login,
    cancel: CancelToken,
    onBanner: (String) -> Unit,
    onLost: (DisconnectKind, String) -> Unit,
  ): Session {
    // Typed before for a tab that is still open: its files and a new try don't ask again.
    val known = typedPasswords[whom(host)].takeIf { login.authType == "none" }
    val keyType = hosts.trusted(host)?.type
    var config: ConnectConfig = login.config.copy(password = known ?: login.config.password, knownKeyType = keyType)
    var wrong = false
    var typed = 0
    while (true) {
      val callbacks = Callbacks(host, login, onBanner, onLost)
      try {
        val session = via?.connectVia(config, callbacks, cancel) ?: connect(config, callbacks, cancel)
        if (typed > 0) typedPasswords[whom(host)] = config.password!!
        callbacks.connected()
        return session
      } catch (e: SshException) {
        // Nothing saved, and the server asks nothing by itself: it wants a plain password.
        if ((e is SshException.Auth || e is SshException.AuthMethodNotAvailable) && login.authType == "none" && !callbacks.asked && typed < 3) {
          typedPasswords -= whom(host)
          val password = prompts.ask(
            Prompt.Questions(host.title, if (typed == 0) TITLE_PASSWORD else TITLE_WRONG_PASSWORD, "", listOf(Prompt.Field("", shown = false))),
          )?.firstOrNull() ?: throw SshException.AuthCancelled()
          config = config.copy(password = password, tryKeyboard = false)
          typed++
          continue
        }
        if (e !is SshException.PassphraseRequired && e !is SshException.BadPassphrase) throw e
        val again = wrong || e is SshException.BadPassphrase
        val phrase = prompts.ask(
          Prompt.Questions(host.title, if (again) TITLE_WRONG_PASSPHRASE else TITLE_PASSPHRASE, "", listOf(Prompt.Field("", shown = false))),
        )?.firstOrNull() ?: throw SshException.AuthCancelled()
        config = config.copy(passphrase = phrase)
        wrong = true
      }
    }
  }

  private inner class Callbacks(
    private val host: Host,
    private val login: Login,
    private val banner: (String) -> Unit,
    private val lost: (DisconnectKind, String) -> Unit,
  ) : SessionCallbacks {
    private var passwordUsed = false
    /** The server asked something and got an answer. */
    @Volatile var asked = false
      private set

    override suspend fun verifyHostKey(info: HostKeyInfo): Boolean {
      val saved = hosts.trusted(host)
      if (saved != null && saved.blobHex.equals(info.blobHex, ignoreCase = true)) return true
      val ok = prompts.ask(Prompt.NewKey(host.title, info.keyType, info.sha256, saved?.let { fingerprint(it.blobHex) })) != null
      if (ok) hosts.trust(host, info.blobHex, info.keyType, changed = saved != null)
      return ok
    }

    override suspend fun keyboardInteractive(request: KbdRequest): List<String>? {
      if (request.prompts.isEmpty()) return emptyList()
      // The saved password answers the first password question by itself, once.
      val only = request.prompts.singleOrNull()
      if (!passwordUsed && login.password != null && only != null && !only.echo && PASSWORD.containsMatchIn(only.prompt)) {
        passwordUsed = true
        return listOf(login.password)
      }
      asked = true
      return prompts.ask(
        Prompt.Questions(host.title, request.name, request.instructions, request.prompts.map { Prompt.Field(it.prompt, it.echo) }),
      )
    }

    override fun onBanner(banner: String) = banner(banner)

    // A try that failed also ends with a lost connection. Only that of the one that worked counts.
    private var up = false
    private var ended: Pair<DisconnectKind, String>? = null

    fun connected() {
      val early = synchronized(this) { up = true; ended }
      if (early != null) lost(early.first, early.second)
    }

    override fun onDisconnect(kind: DisconnectKind, reason: String) {
      synchronized(this) { if (!up) { ended = kind to reason; return } }
      lost(kind, reason)
    }
  }

  companion object {
    /** Marks the questions the app asks itself, for the screen to put into words. */
    const val TITLE_PASSPHRASE = "\u0000passphrase"
    const val TITLE_WRONG_PASSPHRASE = "\u0000passphrase-wrong"
    const val TITLE_PASSWORD = "\u0000password"
    const val TITLE_WRONG_PASSWORD = "\u0000password-wrong"
    private val PASSWORD = Regex("passwor[dt]|passphrase|kennwort", RegexOption.IGNORE_CASE)

    /** "SHA256:..." as OpenSSH prints it. */
    fun fingerprint(blobHex: String): String {
      if (blobHex.length % 2 != 0 || !blobHex.all { it.isLetterOrDigit() && it.digitToIntOrNull(16) != null }) return blobHex
      val bytes = blobHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
      val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
      return "SHA256:" + Base64.encodeToString(hash, Base64.NO_WRAP or Base64.NO_PADDING)
    }
  }
}
