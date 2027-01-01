package de.feldlicht.vitrodesk.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The keys above the keyboard: rows of groups of keys, each doing one thing.
 */
@Serializable
sealed interface KeyAction {
  /** A named key the terminal encodes, like Escape or ArrowUp. */
  @Serializable @SerialName("key") data class Named(val name: String) : KeyAction
  /** Typed as if on the keyboard, so sticky Ctrl and Alt apply. */
  @Serializable @SerialName("text") data class Text(val text: String) : KeyAction
  @Serializable @SerialName("ctrl") data class Ctrl(val char: String) : KeyAction
  /** Sent as it is. */
  @Serializable @SerialName("raw") data class Raw(val data: String) : KeyAction
  @Serializable @SerialName("modifier") data class Modifier(val name: String) : KeyAction
  /** The tmux prefix, then text or a named key. */
  @Serializable @SerialName("tmux") data class Tmux(val text: String? = null, val key: String? = null) : KeyAction
  /** Something the app does, like paste. */
  @Serializable @SerialName("command") data class Command(val id: String) : KeyAction
}

@Serializable data class KeyDef(val id: String, val label: String, val action: KeyAction, val variants: List<KeyDef> = emptyList())
@Serializable data class KeyGroup(val id: String, val label: String = "", val keys: List<KeyDef> = emptyList())
@Serializable data class KeyRow(val id: String, val label: String = "", val groups: List<KeyGroup> = emptyList())
@Serializable data class KeyLayout(val version: Int = 1, val rows: List<KeyRow> = emptyList(), val tmuxPrefix: String = "b") {
  /** Changes one row, or takes it out. */
  fun row(id: String, change: (KeyRow) -> KeyRow?) = copy(rows = rows.mapNotNull { if (it.id == id) change(it) else it })

  /** Changes one group, or takes it out. */
  fun group(row: String, id: String, change: (KeyGroup) -> KeyGroup?) =
    row(row) { r -> r.copy(groups = r.groups.mapNotNull { if (it.id == id) change(it) else it }) }
}

/** The list with the entry at [from] moved by [by], if there is room. */
fun <T> List<T>.moved(from: Int, by: Int): List<T> =
  if (from !in indices || from + by !in indices) this else toMutableList().apply { add(from + by, removeAt(from)) }

object Keys {
  val COMMANDS = setOf("paste", "search", "panel.history", "panel.snippets", "tmux.windows")

  private fun named(label: String, name: String) = KeyDef(name.replaceFirstChar(Char::lowercase), label, KeyAction.Named(name))
  private fun text(id: String, sign: String, label: String = sign) = KeyDef(id, label, KeyAction.Text(sign))
  private fun ctrl(c: Char) = KeyDef("ctrl${c.uppercase()}", "^${c.uppercase()}", KeyAction.Ctrl(c.toString()))
  private fun tmux(id: String, label: String, text: String? = null, key: String? = null) = KeyDef(id, label, KeyAction.Tmux(text, key))

  private val signs = mapOf(
    "tilde" to "~", "backtick" to "`", "exclamation" to "!", "at" to "@", "hash" to "#", "dollar" to "$", "percent" to "%",
    "caret" to "^", "ampersand" to "&", "asterisk" to "*", "minus" to "-", "underscore" to "_", "equals" to "=", "plus" to "+",
    "pipe" to "|", "backslash" to "\\", "slash" to "/", "question" to "?", "parenLeft" to "(", "parenRight" to ")",
    "bracketLeft" to "[", "bracketRight" to "]", "braceLeft" to "{", "braceRight" to "}", "angleBracketLeft" to "<",
    "angleBracketRight" to ">", "semicolon" to ";", "colon" to ":", "singleQuote" to "'", "doubleQuote" to "\"", "comma" to ",", "period" to ".",
  )

  /** Every key there is to pick from. */
  val all: List<KeyDef> = buildList {
    add(named("Esc", "Escape")); add(named("Tab", "Tab")); add(KeyDef("shiftTab", "S-Tab", KeyAction.Raw("\u001b[Z")))
    add(named("Enter", "Enter")); add(named("Bksp", "Backspace")); add(named("Del", "Delete")); add(named("Ins", "Insert"))
    for (m in listOf("Ctrl", "Alt", "Shift")) add(KeyDef(m.lowercase(), m, KeyAction.Modifier(m.lowercase())))
    add(named("←", "ArrowLeft")); add(named("↓", "ArrowDown")); add(named("↑", "ArrowUp")); add(named("→", "ArrowRight"))
    add(named("Home", "Home")); add(named("End", "End")); add(named("PgUp", "PageUp")); add(named("PgDn", "PageDown"))
    for (n in 1..12) add(named("F$n", "F$n"))
    for ((id, sign) in signs) add(text(id, sign))
    add(text("space", " ", "Space"))
    for (c in "cdzlaekuwrytnpbf") add(ctrl(c))
    add(KeyDef("altF", "M-f", KeyAction.Raw("\u001bf"))); add(KeyDef("altB", "M-b", KeyAction.Raw("\u001bb"))); add(KeyDef("altD", "M-d", KeyAction.Raw("\u001bd")))
    add(KeyDef("paste", "Paste", KeyAction.Command("paste"))); add(KeyDef("search", "Find", KeyAction.Command("search")))
    add(KeyDef("history", "Hist", KeyAction.Command("panel.history"))); add(KeyDef("snippets", "Snip", KeyAction.Command("panel.snippets"))); add(KeyDef("tmuxWindows", "Windows", KeyAction.Command("tmux.windows")))
    add(tmux("tmuxPrefix", "Prefix", "")); add(tmux("tmuxNew", "+Win", "c")); add(tmux("tmuxPrev", "◂Win", "p")); add(tmux("tmuxNext", "Win▸", "n"))
    add(tmux("tmuxRename", "Rename", ",")); add(tmux("tmuxSplitH", "Split ─", "\"")); add(tmux("tmuxSplitV", "Split │", "%"))
    add(tmux("tmuxPaneLeft", "Pane ←", key = "ArrowLeft")); add(tmux("tmuxPaneDown", "Pane ↓", key = "ArrowDown"))
    add(tmux("tmuxPaneUp", "Pane ↑", key = "ArrowUp")); add(tmux("tmuxPaneRight", "Pane →", key = "ArrowRight"))
    add(tmux("tmuxZoom", "Zoom", "z")); add(tmux("tmuxKillPane", "Kill", "x")); add(tmux("tmuxCopy", "Copy", "[")); add(tmux("tmuxPasteBuffer", "Buffer", "]"))
    add(tmux("tmuxDetach", "Detach", "d"))
  }
  private val byId = all.associateBy { it.id }

  /** What a long press on a key offers. Keys that repeat while held have none. */
  private val variants = mapOf(
    "minus" to listOf("underscore", "equals", "plus"), "pipe" to listOf("backslash", "ampersand"), "slash" to listOf("backslash", "question"),
    "tilde" to listOf("backtick", "caret"), "tab" to listOf("shiftTab"), "escape" to listOf("ctrlC", "ctrlD", "ctrlZ"), "dollar" to listOf("hash", "percent", "at"),
  )

  fun key(id: String): KeyDef = byId.getValue(id).let { key -> variants[id]?.let { more -> key.copy(variants = more.map(byId::getValue)) } ?: key }

  private fun group(id: String, vararg keys: String) = KeyGroup(id, keys = keys.map(::key))

  val standard = KeyLayout(
    rows = listOf(
      KeyRow("main", "Main", listOf(
        group("mods", "escape", "tab", "ctrl", "alt"), group("arrows", "arrowLeft", "arrowDown", "arrowUp", "arrowRight"),
        group("symbols", "pipe", "tilde", "slash", "minus", "dollar"), group("actions", "paste", "history", "snippets", "search"),
      )),
      KeyRow("nav", "Nav", listOf(
        group("move", "home", "end", "pageUp", "pageDown", "insert", "delete"), KeyGroup("fn", keys = (1..12).map { key("f$it") }),
      )),
      KeyRow("symbols", "{ }", listOf(
        group("brackets", "parenLeft", "parenRight", "bracketLeft", "bracketRight", "braceLeft", "braceRight", "angleBracketLeft", "angleBracketRight"),
        group("punct", "backtick", "singleQuote", "doubleQuote", "semicolon", "colon", "exclamation", "at", "hash", "ampersand", "asterisk", "equals", "plus", "backslash"),
      )),
      KeyRow("ctrl", "Ctrl", listOf(group("control", "ctrlC", "ctrlD", "ctrlZ", "ctrlL", "ctrlR", "ctrlA", "ctrlE", "ctrlW", "ctrlU", "ctrlK"))),
      KeyRow("tmux", "tmux", listOf(
        group("tmuxWindows", "tmuxPrefix", "tmuxWindows", "tmuxNew", "tmuxPrev", "tmuxNext", "tmuxRename"),
        group("tmuxPanes", "tmuxSplitH", "tmuxSplitV", "tmuxPaneLeft", "tmuxPaneDown", "tmuxPaneUp", "tmuxPaneRight", "tmuxZoom", "tmuxKillPane"),
        group("tmuxCopy", "tmuxCopy", "tmuxPasteBuffer", "tmuxDetach"),
      )),
    ),
  )

  /** Ctrl with a letter or sign, as the code a terminal sends for it. */
  fun control(char: String): String {
    val c = char.lowercase().firstOrNull() ?: return ""
    return when (c) {
      in 'a'..'z' -> (c.code - 96).toChar().toString()
      '@', ' ' -> "\u0000"
      '[' -> "\u001b"
      '\\' -> "\u001c"
      ']' -> "\u001d"
      '^' -> "\u001e"
      '_' -> "\u001f"
      '?' -> "\u007f"
      else -> char
    }
  }

  private val arrows = mapOf("ArrowUp" to "\u001b[A", "ArrowDown" to "\u001b[B", "ArrowRight" to "\u001b[C", "ArrowLeft" to "\u001b[D")

  /** tmux reads its own keys, so the plain codes of the arrows are always right for it. */
  fun tmux(action: KeyAction.Tmux, prefix: String): String = control(prefix) + (action.key?.let { arrows[it] } ?: action.text.orEmpty())

  /** Held down, these come again and again. */
  fun repeats(key: KeyDef) = (key.action as? KeyAction.Named)?.name.let { it != null && (it.startsWith("Arrow") || it in setOf("Backspace", "Delete", "PageUp", "PageDown")) }
}
