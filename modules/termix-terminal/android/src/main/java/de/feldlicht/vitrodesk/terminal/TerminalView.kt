package de.feldlicht.vitrodesk.terminal

import android.content.Context
import android.widget.FrameLayout

/** Colors of the terminal, as "#rrggbb". Null keeps Ghostty's own. */
data class TerminalColors(
  val foreground: String? = null,
  val background: String? = null,
  val cursor: String? = null,
  val cursorAccent: String? = null,
  val selectionBackground: String? = null,
  val selectionForeground: String? = null,
  val palette: List<String?>? = null,
)

/** What a terminal tells the app. All calls come on the main thread. */
interface TerminalListener {
  /** Typed bytes, just before the shell gets them. */
  fun onInput(data: ByteArray) {}
  fun onResize(cols: Int, rows: Int) {}
  fun onBell() {}

  /** The mouse moved onto a link, or off it. */
  fun onHoverLink(over: Boolean) {}
  /** [x] and [y] are where it was clicked, in pixels inside the view. */
  fun onLink(url: String, x: Float, y: Float) {}
  /** The right mouse button was pressed: [link] is what lies under it. */
  fun onMenu(link: String?, selected: Boolean) {}
  fun onPasteRequest(id: Int, text: String) {}
  fun onFontSize(dp: Float) {}
  fun onModifiers(ctrl: String, alt: String) {}
  fun onPromptLine(line: String) {}
  fun onSearch(total: Int, index: Int) {}
}

/** The terminal as the app sees it. */
class TerminalView(context: Context) : FrameLayout(context) {
  var listener: TerminalListener? = null

  private val terminal: GhosttyTerminalView = GhosttyTerminalView(context).also { view ->
    view.onInputBytes = ::send
    view.onGridResize = { cols, rows -> listener?.onResize(cols, rows) }
    view.onBell = { listener?.onBell() }
    view.onHoverLink = { listener?.onHoverLink(it) }
    view.onLink = { url, x, y -> listener?.onLink(url, x, y) }
    view.onMenu = { link, selected -> listener?.onMenu(link, selected) }
    view.onPasteRequest = { id, text -> listener?.onPasteRequest(id, text) }
    view.onFontSizeChange = { listener?.onFontSize(it) }
    view.onModifiers = { ctrl, alt -> listener?.onModifiers(ctrl, alt) }
    view.onPromptLine = { listener?.onPromptLine(it) }
    view.onSearch = { total, index -> listener?.onSearch(total, index) }
  }

  /** Sends bytes as they are, past sticky Ctrl and Alt. */
  fun send(bytes: ByteArray) {
    // The app hears of it first: it has to know what was typed before the answer comes, to
    // tell a password from a command.
    listener?.onInput(bytes)
    terminal.shellWriter()?.write(bytes)
  }

  init { addView(terminal, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }

  fun setPipe(id: String?) = terminal.setPipe(id)
  fun setFontSize(dp: Float) = terminal.setFontSize(dp)
  fun setFontFamily(family: String?) = terminal.setFontFamily(family)
  fun setLineHeight(value: Float) = terminal.setLineHeight(value)
  fun setCursor(style: String?, blink: Boolean) = terminal.setCursor(style, blink)
  fun setScrollback(lines: Int) = terminal.setScrollback(lines)
  fun setBell(style: String?, haptics: Boolean) = terminal.setBell(style, haptics)
  fun setDoubleTapTab(on: Boolean) { terminal.doubleTapTab = on }
  fun setProgramClipboard(on: Boolean) { terminal.programClipboard = on }
  fun setMouseClickLinks(on: Boolean) { terminal.mouseClickLinks = on }
  fun setPromptWatch(on: Boolean) { terminal.promptWatch = on }

  fun setColors(colors: TerminalColors) = terminal.setTheme(
    foreground = colors.foreground,
    background = colors.background,
    cursorColor = colors.cursor,
    cursorAccent = colors.cursorAccent,
    selectionBackground = colors.selectionBackground,
    selectionForeground = colors.selectionForeground,
    palette = colors.palette?.toTypedArray(),
  )

  fun paste(text: String) = terminal.pasteText(text)
  fun copySelection() = terminal.copySelected()
  fun pasteClipboard() = terminal.pasteClipboard()
  fun selectAll() = terminal.selectEverything()
  fun search(query: String) = terminal.search(query)
  fun searchStep(forward: Boolean) = terminal.searchStep(forward)
  fun clearSearch() = terminal.clearSearch()
  fun focusTerminal() = terminal.showKeyboard()
  fun blurTerminal() = terminal.hideKeyboard()
  /** Keys go to the terminal without bringing the keyboard on screen up. */
  fun takeKeys() { keysAllowed = true; terminal.requestFocus() }
  /** While false nothing that is typed gets here, whoever asks for it. */
  var keysAllowed = true
    set(value) {
      field = value
      terminal.isFocusable = value
      terminal.isFocusableInTouchMode = value
    }
  fun toggleModifier(name: String) = terminal.toggleModifier(name)
  fun sendKey(name: String, shift: Boolean) = terminal.sendNamedKey(name, shift)
  fun typeText(text: String) = terminal.typeText(text)
  fun answerPaste(id: Int, allow: Boolean) = terminal.answerPaste(id, allow)
  fun destroy() = terminal.destroy()
}
