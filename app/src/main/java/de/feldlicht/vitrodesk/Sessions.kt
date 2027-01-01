package de.feldlicht.vitrodesk

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.ssh.Around
import de.feldlicht.vitrodesk.ssh.Connector
import de.feldlicht.vitrodesk.ssh.DesktopSession
import de.feldlicht.vitrodesk.ssh.TerminalSession
import de.feldlicht.vitrodesk.ssh.Tmux
import de.feldlicht.vitrodesk.files.Done
import de.feldlicht.vitrodesk.files.FilesTab
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

/** One open tab: a terminal, files, or a desktop. */
class Tab(val id: String, val host: Host, title: String, val session: TerminalSession?, val files: FilesTab?, val desktop: DesktopSession? = null) {
  var title by mutableStateOf(title)
  /** The title as the app gave it. Once it differs, someone chose their own, and that one stays. */
  var given: String? = title
  /** Just opened and not looked at so far. */
  var fresh = false
  /** Its bell rang, and nobody has looked at it since. */
  var rang by mutableStateOf(false)
  /** Connected without saving the server, so far. */
  var unsaved by mutableStateOf(host.id <= 0)

  /** Terminals and files of one server belong together. */
  fun isOf(other: Host) = host.id == other.id && host.address == other.address
}

/** Two tabs next to each other. Every other tab still has the whole room for itself. */
data class SideBySide(val left: String, val right: String) {
  operator fun contains(id: String?) = id == left || id == right
  fun other(id: String) = if (id == left) right else left
}

/** The open tabs. They live as long as the app, whatever is on screen. */
class Sessions(private val connector: Connector, private val scope: CoroutineScope, private val cache: File, private val around: Around, private val onDone: (Done) -> Unit) {
  private val _tabs = mutableStateListOf<Tab>()
  val tabs: List<Tab> get() = _tabs
  var activeId by mutableStateOf<String?>(null)
    private set
  val active: Tab? get() = _tabs.find { it.id == activeId }
  /** Counts how often a tab was asked for, also the one that is in front already. */
  var asked by mutableIntStateOf(0)
    private set
  var pair by mutableStateOf<SideBySide?>(null)
    private set

  /** The saved servers as they are now. A tab keeps the one it was opened with. */
  var known: Map<Long, Host> = emptyMap()
  private fun now(host: Host) = known[host.id] ?: host

  private fun front(id: String?) {
    activeId = id
    if (id == null) return
    asked++
    wake(id)
    pair?.takeIf { id in it }?.let { wake(it.other(id)) }
  }

  private fun wake(id: String) {
    val tab = _tabs.find { it.id == id } ?: return
    tab.session?.let { if (it.state.value == TerminalSession.State.Asleep) it.start() }
    tab.files?.wake()
    tab.desktop?.wake()
  }

  /** A tab is called like the tmux session it is in, until someone renames it. */
  private fun follow(tab: Tab) {
    tab.session?.onTmux = { to ->
      if (tab.title == tab.given) {
        val title = freeTitle(to?.let(Tmux::titleOf) ?: tab.host.title, tab)
        tab.given = title
        tab.title = title
      }
    }
  }

  private fun freeTitle(wanted: String, but: Tab? = null): String {
    val taken = _tabs.filter { it.files == null && it !== but }.map { it.title }
    return generateSequence(1) { it + 1 }.map { if (it == 1) wanted else "$wanted ($it)" }.first { it !in taken }
  }

  /** Next to the others of its server, before its files. */
  private fun put(tab: Tab) {
    val last = _tabs.indexOfLast { it.files == null && it.isOf(tab.host) }
    val files = _tabs.indexOfFirst { it.files != null && it.isOf(tab.host) }
    _tabs.add(if (last >= 0) last + 1 else if (files >= 0) files else _tabs.size, tab)
  }

  /** Opens what the server is, or another way into it. [command] is typed into the shell first. */
  fun open(from: Host, kind: String = from.kind, command: String? = null, name: String = from.title): Tab {
    val host = now(from)
    val id = UUID.randomUUID().toString()
    val title = freeTitle(name)
    val tab = if (kind == "vnc" || kind == "rdp") Tab(id, host, title, null, null, DesktopSession(host, kind, connector, scope))
    else Tab(id, host, title, TerminalSession(id, host, connector, scope, around, telnet = kind == "telnet", command = command), null)
    tab.fresh = true
    follow(tab)
    put(tab)
    front(tab.id)
    tab.session?.start()
    tab.desktop?.start()
    return tab
  }

  /** The files of a server. There is one such tab for each; asking again brings it to the front. */
  fun openFiles(host: Host, path: String? = null): Tab {
    val open = _tabs.find { it.files != null && it.isOf(host) }
    val tab = open ?: Tab(UUID.randomUUID().toString(), host, host.title, null, FilesTab(host, connector, scope, cache, onDone)).also {
      val last = _tabs.indexOfLast { t -> t.isOf(host) }
      _tabs.add(if (last >= 0) last + 1 else _tabs.size, it)
      it.files!!.start(path)
    }
    if (open != null && path != null) open.files?.go(path)
    front(tab.id)
    return tab
  }

  /** The same way in once more. */
  fun again(tab: Tab) = open(tab.host, if (tab.desktop != null) tab.desktop.kind else if (tab.session?.telnet == true) "telnet" else tab.host.kind)

  fun closeAll() { for (tab in _tabs.toList()) close(tab.id) }

  fun select(id: String) {
    if (_tabs.any { it.id == id }) front(id)
  }

  fun close(id: String) {
    val index = _tabs.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
    val beside = pair?.takeIf { id in it }?.other(id)
    if (beside != null) pair = null
    val tab = _tabs.removeAt(index)
    if (activeId == id) front(beside ?: (_tabs.getOrNull(index) ?: _tabs.lastOrNull())?.id)
    tab.session?.close()
    tab.desktop?.close()
    tab.files?.close(scope)
    if (_tabs.none { it.isOf(tab.host) }) connector.forget(tab.host)
  }

  /** Puts a tab at the right of the one in front. */
  fun beside(id: String) {
    val left = activeId ?: return
    if (left == id || _tabs.none { it.id == id }) return
    pair = SideBySide(left, id)
    wake(id)
  }

  fun alone() { pair = null }
  fun swap() { pair = pair?.let { SideBySide(it.right, it.left) } }

  /** Moves a tab among those of its server, and at the end of them all of the server's. */
  fun canMove(tab: Tab, by: Int): Boolean = moved(tab, by) != null
  fun move(tab: Tab, by: Int) {
    val next = moved(tab, by) ?: return
    _tabs.clear()
    _tabs.addAll(next)
  }

  private fun moved(tab: Tab, by: Int): List<Tab>? = movedTab(_tabs, tab, by, { a, b -> a.isOf(b.host) }) { it.files != null }

  private fun step(by: Int) {
    if (_tabs.isEmpty()) return
    val at = _tabs.indexOfFirst { it.id == activeId }.coerceAtLeast(0)
    front(_tabs[(at + by).mod(_tabs.size)].id)
  }

  /** Runs a shortcut that belongs to the tabs. False when it is for someone else. */
  fun shortcut(id: String): Boolean {
    when {
      id == "nextTab" -> step(1)
      id == "prevTab" -> step(-1)
      id == "closeTab" -> activeId?.let(::close)
      id.length == 4 && id.startsWith("tab") -> _tabs.getOrNull(id[3].digitToInt() - 1)?.let { front(it.id) }
      else -> return false
    }
    return true
  }

  // Over a restart of the app

  @Serializable
  data class Saved(val host: Long, val kind: String, val title: String, val tmux: String? = null, val screen: Boolean = false, val path: String? = null, val active: Boolean = false)

  /** What is open now, for the next start. Servers that are not saved can't come back. */
  fun saved(): List<Saved> = _tabs.filter { it.host.id > 0 && it.session?.command == null }.map { t ->
    Saved(
      t.host.id, if (t.files != null) "files" else if (t.desktop != null) t.desktop.kind else if (t.session!!.telnet) "telnet" else "ssh", t.title,
      t.session?.attached?.name, t.session?.attached?.screen == true, t.files?.let { it.path ?: it.later }, t.id == activeId,
    )
  }

  /** Opens them again. Only what is looked at connects. */
  fun restore(saved: List<Saved>, hosts: Map<Long, Host>) {
    var active: String? = null
    for (s in saved) {
      val host = hosts[s.host] ?: continue
      val id = UUID.randomUUID().toString()
      _tabs += when (s.kind) {
        "files" -> Tab(id, host, s.title, null, FilesTab(host, connector, scope, cache, onDone).also { it.later = s.path ?: "" })
        "vnc", "rdp" -> Tab(id, host, s.title, null, null, DesktopSession(host, s.kind, connector, scope))
        else -> Tab(id, host, s.title, TerminalSession(id, host, connector, scope, around, restored = true, attached = s.tmux?.let { Tmux.Attached(s.screen, it) }, telnet = s.kind == "telnet"), null)
      }
      _tabs.last().let { tab ->
        val names = listOfNotNull(host.title, tab.session?.attached?.let(Tmux::titleOf))
        if (names.none { isNumbered(s.title, it) }) tab.given = null
        follow(tab)
      }
      if (s.active) active = id
    }
    if (activeId == null && active != null) front(active)
  }
}

/** [name], or [name] with a number behind it. */
internal fun isNumbered(title: String, name: String) = title == name || title.startsWith("$name (") && title.endsWith(")") && title.substring(name.length + 2, title.length - 1).toIntOrNull() != null

/** [tab] one place further among its own, or its whole group past the next one. Null when there is no place. */
internal fun <T> movedTab(tabs: List<T>, tab: T, by: Int, together: (T, T) -> Boolean, last: (T) -> Boolean): List<T>? {
  // A menu that fades out still asks for a tab that was closed.
  val at = tabs.indexOf(tab).takeIf { it >= 0 } ?: return null
  val next = tabs.getOrNull(at + by) ?: return null
  if (together(tab, next) && !last(tab) && !last(next)) return tabs.toMutableList().apply { add(at + by, removeAt(at)) }
  val own = tabs.filter { together(it, tab) }
  val rest = tabs - own.toSet()
  val edge = tabs.getOrNull(if (by > 0) tabs.indexOf(own.last()) + 1 else tabs.indexOf(own.first()) - 1) ?: return null
  val other = rest.filter { together(it, edge) }
  val place = if (by > 0) rest.indexOf(other.last()) + 1 else rest.indexOf(other.first())
  return rest.toMutableList().apply { addAll(place, own) }
}

/** The letters of every tab. A files tab has those of its server's terminal. */
fun lettersForTabs(tabs: List<Tab>): List<String> {
  val owners = tabs.map { tab -> if (tab.files == null) tab else tabs.find { it.files == null && it.isOf(tab.host) } ?: tab }
  val shown = owners.distinct()
  val letters = lettersFor(shown.map { it.title })
  return owners.map { letters[shown.indexOf(it)] }
}

/** Two letters for every title, or a letter and a number where two would look the same. */
fun lettersFor(titles: List<String>): List<String> {
  val short = titles.map { title ->
    val letters = title.filter { it.isLetterOrDigit() }.ifEmpty { "?" }
    letters.take(1).uppercase() + letters.drop(1).take(1).lowercase()
  }
  val twins = short.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
  val next = HashMap<Char, Int>()
  return short.map { s -> if (s in twins) "${s[0]}${next.merge(s[0], 1, Int::plus)}" else s }
}
