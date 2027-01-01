package de.feldlicht.vitrodesk.tools

import android.util.Base64
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.ssh.Chain
import de.feldlicht.vitrodesk.ssh.Connector
import de.feldlicht.vitrodesk.files.shellQuote
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.termix_ssh_core.CancelToken
import uniffi.termix_ssh_core.ExecCallbacks
import uniffi.termix_ssh_core.SshException
import java.io.ByteArrayOutputStream

/** sudo wants a password: none is saved, or the saved one was wrong. */
class SudoNeeded(val wrong: Boolean) : Exception()

/** The user may not use sudo at all. */
class NoSudo : Exception()

/** What a script said before it gave up. */
class ScriptFailed(message: String) : Exception(message)

/**
 * Runs small scripts on one server, over a login of its own that opens with the first of them.
 * A script goes over stdin, so nothing in it can be read as something else by the login shell.
 */
class Remote(val host: Host, private val connector: Connector) {
  private val lock = Mutex()
  private var chain: Chain? = null
  private var closed = false
  /** Typed for this visit; never saved. */
  var sudoPassword: String? = null

  val isRoot: Boolean get() = chain?.login?.config?.username == "root" || host.username == "root"

  private suspend fun open(): Chain = lock.withLock {
    if (closed) throw SshException.Disconnected()
    chain?.takeIf { !it.session.isClosed() }?.let { return it }
    chain?.let { old -> chain = null; withContext(NonCancellable) { old.close() } }
    val cancel = CancelToken()
    try {
      connector.open(host, cancel).also { chain = it }
    } finally {
      cancel.cancel()
      cancel.destroy()
    }
  }

  suspend fun close() = lock.withLock { closed = true; chain?.close(); chain = null }

  class Output(val out: String, val err: String, val code: Int?) {
    val all get() = (out + "\n" + err).trim()
  }

  /** Runs [script] and gives what it printed. With [root] it runs as root or not at all. */
  suspend fun run(script: String, root: Boolean = false, seconds: Int = 30): String {
    val result = raw(script, root, seconds)
    if (result.code != 0) throw ScriptFailed(result.all.ifEmpty { "exit ${result.code}" }.takeLast(600))
    return result.out
  }

  /** The same, for scripts whose failure tells something. */
  suspend fun raw(script: String, root: Boolean = false, seconds: Int = 30): Output {
    val open = open()
    if (!root) return exec(open, "$PRELUDE exec sh -s", script.toByteArray(), seconds)
    val typed = sudoPassword
    val password = (typed ?: host.sudoPassword ?: open.login.password)?.takeIf { p -> p.isNotEmpty() && p.none { it == '\n' || it == '\r' || it == '\u0000' } }
    // The first line of stdin is the password. It is read into a variable, so it is never part of a command line.
    val command = """
IFS= read -r P
if [ "${'$'}(id -u)" = 0 ]; then exec sh -c "${'$'}S"; fi
if sudo -n true 2>/dev/null; then exec sudo -n sh -c "${'$'}S"; fi
[ -n "${'$'}P" ] || { echo @@NEEDS_SUDO@@ >&2; exit 97; }
printf '%s\n' "${'$'}P" | sudo -k -S -p '' sh -c "${'$'}S"
"""
    // The script itself travels encoded, after the password.
    val stdin = "${password.orEmpty()}\n"
    val encoded = Base64.encodeToString("$PRELUDE $script".toByteArray(), Base64.NO_WRAP)
    val result = if (open.login.config.username == "root") exec(open, "$PRELUDE exec sh -s", script.toByteArray(), seconds)
    else exec(open, "$PRELUDE S=\$(printf %s $encoded | base64 -d); $command", stdin.toByteArray(), seconds)
    if (result.code != 0) {
      if ("@@NEEDS_SUDO@@" in result.err) throw SudoNeeded(wrong = false)
      if (WRONG.containsMatchIn(result.err)) { sudoPassword = null; throw SudoNeeded(wrong = true) }
      if (NOT_ALLOWED.containsMatchIn(result.err)) throw NoSudo()
    }
    return result
  }

  private suspend fun exec(open: Chain, script: String, stdin: ByteArray, seconds: Int): Output {
    val out = ByteArrayOutputStream()
    val err = ByteArrayOutputStream()
    val over = CompletableDeferred<Int?>()
    // The login shell may be fish or csh; from here on it is sh.
    val handle = open.session.execStream("sh -c ${shellQuote(script)}", null, object : ExecCallbacks {
      override fun onStdout(data: ByteArray) { synchronized(out) { if (out.size() < MAX) out.write(data) } }
      override fun onStderr(data: ByteArray) { synchronized(err) { if (err.size() < MAX) err.write(data) } }
      override fun onExit(exitCode: UInt?, exitSignal: String?) { over.complete(exitCode?.toInt()) }
    })
    try {
      runCatching { handle.write(stdin); handle.eof() }
      val code = withTimeoutOrNull(seconds * 1000L) { over.await() ?: -1 } ?: throw SshException.Timeout()
      return Output(synchronized(out) { out.toByteArray().decodeToString() }, synchronized(err) { err.toByteArray().decodeToString() }, code)
    } finally {
      withContext(NonCancellable) { runCatching { handle.end() }; handle.destroy() }
    }
  }

  private companion object {
    const val MAX = 8 * 1024 * 1024
    /** systemctl and others live where a plain login does not look; docker on a Mac somewhere else again. */
    const val PRELUDE = "export PATH=\"\$PATH:/usr/sbin:/sbin:/usr/local/sbin:/usr/local/bin:/opt/homebrew/bin\" LC_ALL=C SYSTEMD_COLORS=0 SYSTEMD_PAGER=cat;"
    val WRONG = Regex("incorrect password|sorry, try again|no password was provided|a password is required", RegexOption.IGNORE_CASE)
    val NOT_ALLOWED = Regex("is not in the sudoers file|not allowed to (run sudo|execute)|sudo: (command )?not found|may not run sudo", RegexOption.IGNORE_CASE)
  }
}
