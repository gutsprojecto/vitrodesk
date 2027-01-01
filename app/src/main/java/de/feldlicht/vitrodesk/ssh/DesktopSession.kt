package de.feldlicht.vitrodesk.ssh

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.IntSize
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.display.FrameBuffer
import de.feldlicht.vitrodesk.display.TermixFrames
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.termix_ssh_core.CancelToken
import uniffi.termix_ssh_core.DialConfig
import uniffi.termix_ssh_core.DisplayCallbacks
import uniffi.termix_ssh_core.DisplayConfig
import uniffi.termix_ssh_core.DisplayProtocol
import uniffi.termix_ssh_core.RemoteDisplay
import uniffi.termix_ssh_core.Session
import uniffi.termix_ssh_core.SshException
import uniffi.termix_ssh_core.openDisplay
import java.util.UUID

/** Hosts of the old app can still have it. */
class RdpLater : Exception()

/** One desktop over VNC. The picture goes to a [FrameBuffer] that its view reads. */
class DesktopSession(val host: Host, val kind: String, private val connector: Connector, private val scope: CoroutineScope) {
  sealed interface State {
    data object Connecting : State
    data object Connected : State
    data class Failed(val error: Throwable) : State
  }

  val frameId: String = UUID.randomUUID().toString()
  private val frame: FrameBuffer = TermixFrames.get(frameId)
  var state by mutableStateOf<State>(State.Connecting)
    private set
  /** Pixels of the desktop, zero until it sent the first of them. */
  var size by mutableStateOf(IntSize.Zero)
    private set
  /** What was last copied over there. */
  var clipboard by mutableStateOf<String?>(null)
  private var job: Job? = null
  @Volatile private var display: RemoteDisplay? = null

  /** Connects one of an earlier run when it is looked at first. */
  fun wake() { if (job == null) start() }

  fun start() {
    if (job?.isActive == true) return
    job = scope.launch { run() }
  }

  fun reconnect() {
    job?.cancel()
    job = scope.launch { run() }
  }

  fun close() {
    job?.cancel()
    TermixFrames.release(frameId)
  }

  fun pointer(x: Int, y: Int, buttons: Int) { display?.runCatching { pointer(x.coerceAtLeast(0).toUInt(), y.coerceAtLeast(0).toUInt(), buttons.toUByte()) } }
  fun key(sym: Int, down: Boolean) { display?.runCatching { keySym(sym.toUInt(), down) } }
  /** All pressed in order, then let go. */
  fun keys(vararg syms: Int) { for (s in syms) key(s, true); for (s in syms.reversed()) key(s, false) }
  fun type(text: String) { for (c in text.codePoints()) keys(KeySyms.of(c)) }
  fun copyThere(text: String) { display?.runCatching { clipboardSet(text) } }

  private suspend fun run() {
    if (kind == "rdp") { state = State.Failed(RdpLater()); return }
    var tries = 0
    while (true) {
      state = State.Connecting
      val began = System.nanoTime()
      var up = false
      try {
        val reason = connectOnce { up = true }
        throw SshException.Connect(reason)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        if (System.nanoTime() - began > TerminalSession.STABLE_NS) tries = 0
        if (!up && tries == 0 || tries >= 5) { state = State.Failed(e); return }
        tries++
        delay(1000L * tries)
      }
    }
  }

  /** Comes back with the reason when it is over. */
  private suspend fun connectOnce(onUp: () -> Unit): String {
    val cancel = CancelToken()
    val over = Channel<String>(Channel.CONFLATED)
    var hops: List<Session> = emptyList()
    var opened: RemoteDisplay? = null
    try {
      hops = connector.hopsTo(host, cancel)
      val login = connector.desktopLogin(host)
      val callbacks = object : DisplayCallbacks {
        override fun onResize(width: UInt, height: UInt) {
          frame.resize(width.toInt(), height.toInt())
          scope.launch { size = IntSize(width.toInt(), height.toInt()) }
        }
        override fun onFrame(x: UInt, y: UInt, width: UInt, height: UInt, rgba: ByteArray) = frame.blit(x.toInt(), y.toInt(), width.toInt(), height.toInt(), rgba)
        override fun onClipboard(text: String) { scope.launch { clipboard = text } }
        override fun onClosed(reason: String?) { over.trySend(reason.orEmpty()) }
      }
      val dial = DialConfig(host.address, host.portFor("vnc").toUShort(), if (hops.isEmpty()) proxies(host.proxy) else emptyList(), 15u)
      opened = openDisplay(DisplayConfig(dial, DisplayProtocol.VNC, login.first, login.second, null, 1280u, 800u, 0u, "", null), hops.lastOrNull(), callbacks)
      display = opened
      state = State.Connected
      onUp()
      return over.receive()
    } finally {
      display = null
      cancel.cancel()
      withContext(NonCancellable) {
        opened?.run { stop(); destroy() }
        connector.close(hops)
        cancel.destroy()
      }
    }
  }
}

/** Keys as X11 names them, which VNC sends as they are. */
object KeySyms {
  const val ENTER = 0xff0d
  const val BACKSPACE = 0xff08
  const val TAB = 0xff09
  const val ESCAPE = 0xff1b
  const val DELETE = 0xffff
  const val SHIFT = 0xffe1
  const val CTRL = 0xffe3
  const val ALT = 0xffe9
  const val META = 0xffeb

  private val named = mapOf(
    "ENTER" to ENTER, "NUMPAD_ENTER" to ENTER, "DEL" to BACKSPACE, "FORWARD_DEL" to DELETE, "TAB" to TAB, "ESCAPE" to ESCAPE,
    "DPAD_LEFT" to 0xff51, "DPAD_UP" to 0xff52, "DPAD_RIGHT" to 0xff53, "DPAD_DOWN" to 0xff54, "MOVE_HOME" to 0xff50, "MOVE_END" to 0xff57, "PAGE_UP" to 0xff55, "PAGE_DOWN" to 0xff56, "INSERT" to 0xff63,
    "SHIFT_LEFT" to SHIFT, "SHIFT_RIGHT" to 0xffe2, "CTRL_LEFT" to CTRL, "CTRL_RIGHT" to 0xffe4, "ALT_LEFT" to ALT, "ALT_RIGHT" to 0xffea, "META_LEFT" to META, "META_RIGHT" to 0xffec,
    "CAPS_LOCK" to 0xffe5, "SPACE" to 0x20,
  )

  /** A typed character: Latin-1 as it is, the rest in the range for Unicode. */
  fun of(char: Int): Int = when {
    char == 0x0a || char == 0x0d -> ENTER
    char == 0x08 || char == 0x09 -> 0xff00 or char
    char in 0x20..0x7e || char in 0xa0..0xff -> char
    else -> 0x01000000 or char
  }

  /** For a key of a real keyboard: its name in Android and the character it types, or 0. */
  fun of(key: String, char: Int): Int? = named[key]
    ?: key.takeIf { it.startsWith("F") }?.drop(1)?.toIntOrNull()?.takeIf { it in 1..12 }?.let { 0xffbe + it - 1 }
    ?: char.takeIf { it > 0 }?.let(::of)
}
