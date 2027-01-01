package de.feldlicht.vitrodesk.ssh

import de.feldlicht.vitrodesk.files.shellQuote

/**
 * tmux on the server, and GNU screen where there is none. Questions go over a channel of their
 * own; the attach is typed into the shell, so the program gets the terminal.
 */
object Tmux {
  private const val SEP = "|~|"
  /** Where tmux lives on servers whose plain PATH misses it. */
  private const val PATH = "PATH=/opt/homebrew/bin:/usr/local/bin:/opt/bin:/usr/pkg/bin:\"\$PATH\""

  /** Tells tmux that the terminal waits until a screen is drawn in full. Before version 3.2 it does not know it. */
  private const val SYNC = "-T sync"
  private const val TELLS = "vitrodesk:sync"
  fun tells(list: String) = list.lineSequence().any { it.trim() == TELLS }

  data class Session(val name: String, val windows: Int, val attached: Int, /** Seconds since 1970. */ val activity: Long)
  data class Window(val session: String, val index: Int, val name: String, val active: Boolean)

  /** What a tab is attached to. Kept over a lost line and a restart of the app. */
  data class Attached(val screen: Boolean, val name: String)

  private fun format(vararg fields: String) = shellQuote(fields.joinToString(SEP) { "#{$it}" })

  /** Ends with 127 where there is no tmux. Before the sessions stands whether it can be told of [SYNC]. */
  val LIST = "$PATH; export PATH; if command -v tmux >/dev/null 2>&1; then tmux $SYNC -V >/dev/null 2>&1 && echo $TELLS; tmux list-sessions -F ${format("session_name", "session_windows", "session_attached", "session_activity")} 2>/dev/null; exit 0; else exit 127; fi"
  val WINDOWS = "$PATH; export PATH; tmux list-windows -a -F ${format("session_name", "window_index", "window_name", "window_active")} 2>/dev/null"
  const val SCREENS = "$PATH; export PATH; if command -v screen >/dev/null 2>&1; then screen -ls 2>/dev/null; exit 0; else exit 127; fi"

  private fun rows(text: String) = text.lines().map { it.split(SEP) }.filter { it.size >= 4 && it[0].isNotEmpty() }

  fun sessions(text: String): List<Session> = rows(text).map { Session(it[0], it[1].toIntOrNull() ?: 0, it[2].toIntOrNull() ?: 0, it[3].trim().toLongOrNull() ?: 0) }
  fun windows(text: String): List<Window> = rows(text).map { Window(it[0], it[1].toIntOrNull() ?: 0, it[2], it[3].trim() == "1") }

  private val SCREEN = Regex("^\\s+(\\d+)\\.(\\S+)\\s.*\\((attached|detached|multi, attached|multi, detached)\\)", RegexOption.IGNORE_CASE)

  /** "pid.name" of each screen, and whether someone is in it. */
  fun screens(text: String): List<Pair<String, Boolean>> = text.lines().mapNotNull { line ->
    SCREEN.find(line)?.groupValues?.let { "${it[1]}.${it[2]}" to it[3].endsWith("attached", ignoreCase = true).and(!it[3].endsWith("detached", ignoreCase = true)) }
  }

  fun newName(host: String, now: Long = System.currentTimeMillis()): String =
    "vitrodesk-${host.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }.take(12).ifEmpty { "host" }}-${now.toString(36).takeLast(4)}"

  private val OWN = Regex("vitrodesk-[A-Za-z0-9_-]{1,12}-[0-9a-z]{1,4}")

  /** What a tab in it is called. Null for a name made by [newName], which says nothing. */
  fun titleOf(to: Attached): String? = (if (to.screen) to.name.substringAfter('.') else to.name).takeUnless { it.isBlank() || OWN.matches(it) }

  /**
   * The line for the shell. With exec the tab ends when tmux is left. The space keeps it out of the history
   * of most shells: called up again in tmux and run, it would end the shell there.
   */
  fun attach(to: Attached, create: Boolean, tells: Boolean = false): String = " $PATH exec " + when {
    to.screen && create -> "screen -S ${shellQuote(to.name)}"
    // Takes it over from a connection that is dead.
    to.screen -> "screen -d -r ${shellQuote(to.name)}"
    create -> "tmux ${if (tells) "$SYNC " else ""}new-session -s ${shellQuote(to.name)}"
    else -> "tmux ${if (tells) "$SYNC " else ""}attach-session -t ${shellQuote("=${to.name}")}"
  }

  /** For the window list: the server does it, so no key has to be the right prefix. */
  fun select(window: Window) = "$PATH; export PATH; tmux select-window -t ${shellQuote("=${window.session}:${window.index}")}"
  fun newWindow(session: String) = "$PATH; export PATH; tmux new-window -t ${shellQuote("=$session:")}"
}
