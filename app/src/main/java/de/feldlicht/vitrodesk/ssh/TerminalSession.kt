package de.feldlicht.vitrodesk.ssh

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.data.Choices
import de.feldlicht.vitrodesk.data.History
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.data.Secrets
import de.feldlicht.vitrodesk.data.Snippets
import de.feldlicht.vitrodesk.pipe.BytePipe
import de.feldlicht.vitrodesk.pipe.PipeProducer
import de.feldlicht.vitrodesk.pipe.PipeWriter
import de.feldlicht.vitrodesk.pipe.TermixPipes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import uniffi.termix_ssh_core.CancelToken
import uniffi.termix_ssh_core.DialConfig
import uniffi.termix_ssh_core.ExecResult
import uniffi.termix_ssh_core.Session
import uniffi.termix_ssh_core.Shell
import uniffi.termix_ssh_core.ShellCallbacks
import uniffi.termix_ssh_core.SshException
import uniffi.termix_ssh_core.TelnetConfig
import uniffi.termix_ssh_core.TelnetShell
import java.util.concurrent.atomic.AtomicLong
import uniffi.termix_ssh_core.connectTelnet

/** What terminals use of the rest of the app. */
class Around(val snippets: Snippets, val history: History, val choices: () -> Choices, val text: (Int, Any?) -> String, val fillAlways: suspend (Host) -> Boolean)

/** One terminal tab: its server, its connection and the pipe its view reads from. */
class TerminalSession(
  val id: String,
  val host: Host,
  private val connector: Connector,
  private val scope: CoroutineScope,
  private val around: Around,
  /** Comes from an earlier run of the app: what was open there, and that its shell is gone. */
  restored: Boolean = false,
  attached: Tmux.Attached? = null,
  val telnet: Boolean = host.kind == "telnet",
  /** Typed into the shell instead of what the server is set to start with. */
  val command: String? = null,
) {
  sealed interface State {
    /** Opened again with the app. It connects when it is looked at. */
    data object Asleep : State
    data object Connecting : State
    data object Connected : State
    /** Lost by itself; the next try is on its way. */
    data class Waiting(val attempt: Int) : State
    /** The shell ended, as after "exit". */
    data object Ended : State
    data class Failed(val error: Throwable) : State
  }

  /** One line of what happened to the connection. */
  class Step(val text: Int, val value: Any?, val bad: Boolean, val at: Long = System.currentTimeMillis())

  private val pipe: BytePipe = TermixPipes.get(id).also { it.hold() }
  private val _state = MutableStateFlow<State>(if (restored) State.Asleep else State.Connecting)
  val state: StateFlow<State> = _state

  val log = mutableStateListOf<Step>()
  /** Told which tmux or screen session the shell went into, or that the old one is gone. */
  var onTmux: (Tmux.Attached?) -> Unit = {}
  /** The tmux or screen session this tab is in. */
  var attached by mutableStateOf(attached)
    private set
  /** Several tmux sessions wait to be picked from. */
  var choice by mutableStateOf<List<Tmux.Session>?>(null)
    private set
  /** The program asks for a password that is saved: true when it is for sudo. */
  var fillFor by mutableStateOf<Boolean?>(null)
    private set
  /** Commands from the history that go on where the typed line ends. */
  var suggested by mutableStateOf<List<String>>(emptyList())
    private set

  private var job: Job? = null
  @Volatile private var cols = 80
  @Volatile private var rows = 24
  @Volatile private var shell: Line? = null
  @Volatile private var chain: Chain? = null
  @Volatile private var input: TypedInput? = null
  /** A shell was here before, so the next one has to say that it is new. */
  private var hadShell = restored

  fun start() {
    if (job?.isActive == true) return
    job = scope.launch { run() }
  }

  /** The user asked for a new try. */
  fun reconnect() {
    job?.cancel()
    job = scope.launch { run() }
  }

  fun resize(cols: Int, rows: Int) {
    if (cols == this.cols && rows == this.rows) return
    this.cols = cols
    this.rows = rows
    val open = shell ?: return
    scope.launch { runCatching { open.resize(cols, rows) } }
  }

  fun close() {
    job?.cancel()
    pipe.clear()
    pipe.unhold()
    // The last output can still come in until the job is over.
    val last = job
    scope.launch { last?.join(); TermixPipes.drop(id) }
  }

  private fun note(text: Int, value: Any? = null, bad: Boolean = false) {
    // It comes from threads of the engine, too.
    scope.launch { log += Step(text, value, bad); if (log.size > MAX_STEPS) log.removeRange(0, log.size - MAX_STEPS) }
  }

  // What is typed

  private var promptLine = ""
  private var history: List<String> = emptyList()
  private var quietUntil = 0L

  private val typed = TypedLine { line ->
    if (around.choices().history && Secrets.mayKeep(line)) {
      history = listOf(line.trim()) + (history - line.trim())
      scope.launch { runCatching { around.history.add(host, line) } }
    }
  }

  /** What the view sent to the shell, or null without words for it: a password is on its way. */
  fun onTyped(data: ByteArray) {
    typed.track(data, hidden = PasswordLine.hides(promptLine))
    if (data.any { it == 13.toByte() }) { fillFor = null; promptLine = "" }
    suggested = if (around.choices().run { suggest && this.history }) suggestions(history, typed.line) else emptyList()
  }

  /** The line at the cursor, once the output has settled. */
  fun onPromptLine(line: String) {
    promptLine = line
    if (!PasswordLine.asks(line)) { fillFor = null; return }
    val sudo = PasswordLine.isSudo(line, typed.last)
    if (fillFor != null || passwordFor(sudo) == null || System.currentTimeMillis() < quietUntil) return
    scope.launch {
      // Any program can ask like this. Without a question only sudo gets one.
      if (sudo && around.fillAlways(host)) fill() else fillFor = sudo
    }
  }

  private fun passwordFor(sudo: Boolean): String? {
    val login = chain?.login?.password ?: host.password?.ifEmpty { null }
    return if (sudo) host.sudoPassword ?: login else login
  }

  /** Puts the saved password in, past everything that remembers what was typed. */
  fun fill() {
    val password = passwordFor(PasswordLine.isSudo(promptLine, typed.last)) ?: return
    // Only while the question still stands there.
    if (!PasswordLine.asks(promptLine)) { fillFor = null; return }
    fillFor = null
    promptLine = ""
    // Asked again right away, it was the wrong one.
    quietUntil = System.currentTimeMillis() + 3_000
    input?.write("$password\r".toByteArray())
  }

  fun dontFill() { fillFor = null; quietUntil = System.currentTimeMillis() + 15_000 }

  /** Types something of the app's own. */
  fun send(text: String) {
    val bytes = text.toByteArray()
    onTyped(bytes)
    input?.write(bytes)
  }

  /** Goes on with a suggested command, without running it. */
  fun take(command: String) = send(command.drop(typed.line.trimStart().length))

  // What the server is asked beside the shell

  suspend fun exec(command: String, seconds: Int = 10): ExecResult? =
    chain?.let { runCatching { it.session.exec(command, seconds.toUInt(), 256uL * 1024uL, null) }.getOrNull() }

  /** The windows of the tmux session in this tab, or of all when that is not known. */
  suspend fun windows(): List<Tmux.Window> {
    val all = Tmux.windows(exec(Tmux.WINDOWS)?.stdout?.decodeToString().orEmpty())
    val mine = attached?.takeIf { !it.screen } ?: return all
    return all.filter { it.session == mine.name }.ifEmpty { all }
  }

  // What a new shell gets first

  private suspend fun setUp() {
    if (telnet) return
    // Names of containers and services come from the server. In a terminal a control character in them would act.
    if (command != null) return type(command.filterNot(Char::isISOControl))
    if (hadShell) {
      val before = attached
      if (before != null) {
        if (isThere(before)) {
          onTmux(before)
          return type(Tmux.attach(before, create = false, tmuxTells))
        }
        attached = null
        onTmux(null)
        say(R.string.shell_is_new)
        // For a prompt below it.
        input?.write("\r".toByteArray())
      }
    }
    val snippet = host.startSnippet?.let { wanted -> around.snippets.all().find { it.syncId == wanted || it.id.toString() == wanted } }?.takeIf { it.inputs.isEmpty() }
    val first = snippet?.textFor(host)?.trim()?.ifEmpty { null }
    if (host.autoTmux) {
      val found = exec(Tmux.LIST)
      if (found?.exitCode == 127u) {
        val screens = exec(Tmux.SCREENS)
        if (screens?.exitCode == 127u || screens == null) say(R.string.tmux_missing)
        else {
          val free = Tmux.screens(screens.stdout.decodeToString()).find { !it.second }?.first
          attach(Tmux.Attached(true, free ?: Tmux.newName(host.title)), create = free == null, first)
          return
        }
      } else if (found != null) {
        val list = found.stdout.decodeToString()
        tmuxTells = Tmux.tells(list)
        val sessions = Tmux.sessions(list)
        // One that is open somewhere else would only be mirrored, so that is asked too.
        val name = if (sessions.isEmpty()) "" else if (sessions.size == 1 && !host.askTmux && sessions[0].attached == 0) sessions[0].name else pick(sessions)
        if (name != null) {
          attach(Tmux.Attached(false, name.ifEmpty { Tmux.newName(host.title) }), create = name.isEmpty(), first)
          return
        }
      }
    }
    if (first != null) type(first)
  }

  /** The tmux of the server can say when a screen is drawn. */
  private var tmuxTells = false

  private suspend fun isThere(what: Tmux.Attached): Boolean {
    val found = exec(if (what.screen) Tmux.SCREENS else Tmux.LIST)?.stdout?.decodeToString() ?: return false
    tmuxTells = !what.screen && Tmux.tells(found)
    return if (what.screen) Tmux.screens(found).any { it.first == what.name || it.first.substringAfter('.') == what.name } else Tmux.sessions(found).any { it.name == what.name }
  }

  private suspend fun attach(to: Tmux.Attached, create: Boolean, first: String?) {
    type(Tmux.attach(to, create, tmuxTells))
    attached = to
    onTmux(to)
    // A session that was there keeps its own state.
    if (create && first != null) { delay(800); type(first) }
  }

  private var picked = CompletableDeferred<String?>()
  private suspend fun pick(from: List<Tmux.Session>): String? {
    picked = CompletableDeferred()
    choice = from
    return try { picked.await() } finally { choice = null }
  }

  /** The name of a session, "" for a new one, null for none. */
  fun choose(name: String?) { picked.complete(name) }

  private fun type(line: String) { input?.write("$line\r".toByteArray()) }

  /** A dim line that only stands on the screen. */
  private fun say(text: Int) = pipe.push("\r\n\u001b[2m${around.text(text, null)}\u001b[0m\r\n".toByteArray())

  // The connection

  private suspend fun run() {
    var attempt = 0
    if (host.id > 0) history = runCatching { around.history.of(host) }.getOrDefault(emptyList())
    while (true) {
      if (attempt == 0) _state.value = State.Connecting
      val before = System.nanoTime()
      val end = try {
        connectOnce()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        note(R.string.log_failed, e, bad = true)
        // Only a connection that was up, or a dead network, is worth trying again by itself.
        if (attempt == 0 || !e.isNetwork()) {
          _state.value = State.Failed(e)
          return
        }
        End.LOST
      }
      if (end == End.EXITED) {
        note(R.string.log_ended)
        attached = null
        _state.value = State.Ended
        return
      }
      if (System.nanoTime() - before > STABLE_NS) attempt = 0
      attempt++
      if (attempt > MAX_TRIES) {
        _state.value = State.Failed(SshException.Disconnected())
        return
      }
      note(R.string.log_again, attempt)
      _state.value = State.Waiting(attempt)
      delay((1000L shl (attempt - 1).coerceAtMost(4)).coerceAtMost(15_000))
    }
  }

  private enum class End { EXITED, LOST }

  /** Connects, runs the shell and comes back when it is over. */
  private suspend fun connectOnce(): End {
    val cancel = CancelToken()
    val over = Channel<End>(Channel.CONFLATED)
    val seen = CompletableDeferred<Unit>()
    var hops: List<Session> = emptyList()
    var opened: Line? = null
    var typing: TypedInput? = null
    val producer = object : PipeProducer {
      override fun pause() { opened?.runCatching { pause() } }
      override fun resume() { opened?.runCatching { resume() } }
    }
    try {
      val sink = object : ShellCallbacks {
        override fun onData(data: ByteArray) { pipe.push(data); seen.complete(Unit) }
        // A lost line also ends the shell, but without a status.
        override fun onExit(exitCode: UInt?, exitSignal: String?) {
          over.trySend(if (exitCode == null && exitSignal == null) End.LOST else End.EXITED)
        }
      }
      if (hadShell && attached == null && !telnet) say(R.string.shell_is_new)
      val startCols = cols
      val startRows = rows
      if (telnet) {
        hops = connector.hopsTo(host, cancel) { text, value -> note(text, value) }
        note(R.string.log_dial, "${host.address}:${host.portFor("telnet")}")
        val (user, password, _) = host.loginFor("telnet")
        opened = OverTelnet(connectTelnet(
          TelnetConfig(DialConfig(host.address, host.portFor("telnet").toUShort(), if (hops.isEmpty()) proxies(host.proxy) else emptyList(), 20u), "xterm-256color", startCols.toUInt(), startRows.toUInt(), user, password),
          hops.lastOrNull(), sink,
        ))
      } else {
        val open = connector.open(
          host,
          cancel,
          onBanner = { pipe.push(it.replace("\n", "\r\n").toByteArray()) },
          onLost = { kind, reason -> note(R.string.log_lost, "$kind $reason".trim(), bad = true); over.trySend(End.LOST) },
          onStep = { text, value -> note(text, value) },
        )
        chain = open
        opened = OverSsh(open.session.openShell("xterm-256color", startCols.toUInt(), startRows.toUInt(), open.login.env, sink))
      }
      note(R.string.log_shell)
      shell = opened
      // The view may have got its size while the login ran.
      if (cols != startCols || rows != startRows) opened.resize(cols, rows)
      pipe.setProducer(producer)
      typing = TypedInput(opened).also { pipe.setWriter(it); input = it }
      typed.reset()
      val writer = scope.launch { typing.run() }
      // Its first lines wait for the prompt.
      val first = scope.launch {
        withTimeoutOrNull(5_000) { seen.await() }
        delay(300)
        setUp()
        hadShell = true
      }
      _state.value = State.Connected
      try {
        return over.receive()
      } finally {
        first.cancel()
        writer.cancel()
      }
    } finally {
      cancel.cancel()
      shell = null
      fillFor = null
      suggested = emptyList()
      typing?.let { it.close(); pipe.detachWriter(it) }
      input = null
      pipe.detachProducer(producer)
      val done = chain
      chain = null
      withContext(NonCancellable) {
        done?.close()
        opened?.destroy()
        connector.close(hops)
        cancel.destroy()
      }
    }
  }

  /** A shell, whatever it came over. */
  private interface Line {
    suspend fun write(data: ByteArray)
    suspend fun resize(cols: Int, rows: Int)
    fun pause()
    fun resume()
    fun destroy()
  }

  private class OverSsh(private val shell: Shell) : Line {
    override suspend fun write(data: ByteArray) = shell.write(data)
    override suspend fun resize(cols: Int, rows: Int) = shell.resize(cols.toUInt(), rows.toUInt())
    override fun pause() = shell.pause()
    override fun resume() = shell.resume()
    override fun destroy() = shell.destroy()
  }

  private class OverTelnet(private val shell: TelnetShell) : Line {
    override suspend fun write(data: ByteArray) = shell.write(data)
    override suspend fun resize(cols: Int, rows: Int) = shell.resize(cols.toUInt(), rows.toUInt())
    override fun pause() = shell.pause()
    override fun resume() = shell.resume()
    override fun destroy() = shell.destroy()
  }

  /** Typed bytes, sent one after the other. A failed write means the shell is going down. */
  private class TypedInput(private val shell: Line) : PipeWriter {
    private val queue = Channel<ByteArray>(Channel.UNLIMITED)
    @Volatile override var open = true
      private set

    private val waiting = AtomicLong()

    override fun write(data: ByteArray) {
      // A server that asks and asks but never reads must not fill the memory.
      if (waiting.addAndGet(data.size.toLong()) > MAX_WAITING) waiting.addAndGet(-data.size.toLong()) else queue.trySend(data)
    }

    suspend fun run() = withContext(Dispatchers.IO) {
      for (data in queue) { runCatching { shell.write(data) }; waiting.addAndGet(-data.size.toLong()) }
    }

    fun close() {
      open = false
      queue.close()
    }
  }

  internal companion object {
    private const val MAX_TRIES = 8
    private const val MAX_STEPS = 200
    private const val MAX_WAITING = 32L * 1024 * 1024
    /** Up this long, a connection counts as good and the tries start over. */
    const val STABLE_NS = 60_000_000_000L
  }
}

fun Throwable.isNetwork(): Boolean =
  this is SshException.Connect || this is SshException.Timeout || this is SshException.Io || this is SshException.Disconnected
