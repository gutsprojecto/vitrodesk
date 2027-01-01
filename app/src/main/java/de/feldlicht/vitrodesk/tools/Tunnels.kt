package de.feldlicht.vitrodesk.tools

import androidx.compose.runtime.mutableStateMapOf
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.data.Tunnel
import de.feldlicht.vitrodesk.ssh.Chain
import de.feldlicht.vitrodesk.ssh.Connector
import de.feldlicht.vitrodesk.ssh.TerminalSession
import de.feldlicht.vitrodesk.ssh.isNetwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.termix_ssh_core.CancelToken
import uniffi.termix_ssh_core.Forward

/** Only this device itself: nobody else in the network gets through a tunnel. */
private const val HERE = "127.0.0.1"

/** The tunnels that run. Each has a login of its own and comes back when the line was lost. */
class Tunnels(private val connector: Connector, private val scope: CoroutineScope) {
  sealed interface State {
    data object Connecting : State
    data object Running : State
    data class Failed(val error: Throwable) : State
  }

  class Entry(val host: Host, val tunnel: Tunnel, val state: State)

  private val _entries = mutableStateMapOf<String, Entry>()
  private val jobs = HashMap<String, Job>()
  val entries: Map<String, Entry> get() = _entries
  /** Those that run or try to. */
  val live: List<Entry> get() = _entries.values.filter { it.state !is State.Failed }

  fun start(host: Host, tunnel: Tunnel) {
    val key = tunnel.key(host)
    jobs.remove(key)?.cancel()
    fun show(state: State) { _entries[key] = Entry(host, tunnel, state) }
    show(State.Connecting)
    jobs[key] = scope.launch {
      var tries = 0
      while (true) {
        val began = System.nanoTime()
        try {
          once(host, tunnel) { show(State.Running) }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          // A port that is taken, or a wrong password, does not get better by itself.
          if (!e.isNetwork() || tries >= 20) { show(State.Failed(e)); return@launch }
        }
        // A server that hangs up right after the login is not asked every two seconds for ever.
        if (System.nanoTime() - began > TerminalSession.STABLE_NS) tries = 0
        tries++
        show(State.Connecting)
        delay((2_000L * tries).coerceAtMost(30_000))
      }
    }
  }

  fun stop(host: Host, tunnel: Tunnel) = tunnel.key(host).let { jobs.remove(it)?.cancel(); _entries.remove(it); Unit }
  fun stopAll() { for (j in jobs.values) j.cancel(); jobs.clear(); _entries.clear() }

  /** Holds the tunnel until the line is lost. */
  private suspend fun once(host: Host, t: Tunnel, onUp: () -> Unit) {
    val cancel = CancelToken()
    val lost = CompletableDeferred<Unit>()
    var chain: Chain? = null
    var forward: Forward? = null
    try {
      chain = connector.open(host, cancel, onLost = { _, _ -> lost.complete(Unit) })
      val s = chain.session
      forward = when (t.mode) {
        Tunnel.Mode.LOCAL -> s.forwardLocal(HERE, t.port.toUShort(), t.target, t.targetPort.toUShort())
        Tunnel.Mode.REMOTE -> s.forwardRemote(t.target, t.targetPort.toUShort(), HERE, t.port.toUShort())
        Tunnel.Mode.SOCKS -> s.forwardDynamic(HERE, t.port.toUShort())
      }
      onUp()
      lost.await()
    } finally {
      cancel.cancel()
      withContext(NonCancellable) {
        forward?.let { runCatching { it.shutdown() }; it.destroy() }
        chain?.close()
        cancel.destroy()
      }
    }
  }
}
