package de.feldlicht.vitrodesk.ssh

/**
 * Follows what is typed on the current line from the bytes sent to the server. It can't see what
 * the shell itself makes of them, so it is a best guess.
 */
class TypedLine(private val onSubmit: (String) -> Unit) {
  private enum class Escape { NONE, ESC, CSI, SS3 }

  var line = ""
    private set
  /** Null-safe text of the last line that was sent off; tells the bare "Password:" of sudo apart. */
  var last = ""
    private set
  private var escape = Escape.NONE

  fun reset() { line = ""; escape = Escape.NONE }

  /** [hidden] while the program waits for a password: the line is dropped then. */
  fun track(data: ByteArray, hidden: Boolean) {
    for (c in data.decodeToString()) {
      val code = c.code
      when {
        code == 27 -> escape = Escape.ESC
        escape != Escape.NONE -> escape = when (escape) {
          Escape.ESC -> if (c == '[') Escape.CSI else if (c == 'O') Escape.SS3 else Escape.NONE
          Escape.CSI -> if (code in 0x40..0x7e) Escape.NONE else Escape.CSI
          else -> Escape.NONE
        }
        code == 13 || code == 10 -> {
          val typed = line
          line = ""
          if (typed.isNotBlank() && !hidden) { last = typed.trim(); onSubmit(typed) }
        }
        code == 8 || code == 127 -> line = line.dropLast(1)
        // Ctrl-C, Ctrl-D and Ctrl-U drop the line.
        code == 3 || code == 4 || code == 21 -> line = ""
        code >= 32 -> line += c
      }
    }
  }
}

/** Commands that go on where the typed line ends, in the order of [history]. */
fun suggestions(history: List<String>, line: String, limit: Int = 3): List<String> {
  val typed = line.trimStart()
  return if (typed.length < 2) emptyList() else history.asSequence().filter { it.length > typed.length && it.startsWith(typed) }.take(limit).toList()
}

/** Whether a line on screen asks for a password, and which one. */
object PasswordLine {
  private val ASKS = Regex("(?:\\[sudo][^\\n\\r]*:\\s*$|sudo:[^\\n\\r]*password[^\\n\\r]*required|password for [^\\n\\r]*:\\s*$|password:\\s*$|passwor[dt][^\\n\\r]{0,40}:\\s*$|kennwort[^\\n\\r]{0,40}:\\s*$)", RegexOption.IGNORE_CASE)
  private val SUDO = Regex("\\[sudo\\b|sudo:|Sorry, try again", RegexOption.IGNORE_CASE)
  private val SUDO_COMMAND = Regex("(?:^|[\\s;&|(])sudo(?:\\s|$)")

  /** sudo-rs shows a star for each typed letter, so the line no longer ends in the question. */
  private val STARS = Regex("\\*+\\s*$")

  fun asks(line: String): Boolean = ASKS.containsMatchIn(line.replace(STARS, ""))

  /** Secrets no saved password is right for: of a key, or a code that counts once. */
  private val OTHER = Regex("(?:passphrase|passcode|\\bpin\\b|\\botp\\b|token|(?:verification|one-time|authentication|security) (?:code|password))[^\\n\\r]{0,120}:\\s*$", RegexOption.IGNORE_CASE)

  /** What is typed here must not be remembered. */
  fun hides(line: String): Boolean = asks(line) || OTHER.containsMatchIn(line.replace(STARS, ""))

  /** macOS and BSD only print "Password:", so what was run before tells whether sudo asks. */
  fun isSudo(line: String, lastCommand: String): Boolean =
    SUDO.containsMatchIn(line) || (Regex("^\\s*password:\\s*$", RegexOption.IGNORE_CASE).containsMatchIn(line.replace(STARS, "")) && SUDO_COMMAND.containsMatchIn(lastCommand))
}
