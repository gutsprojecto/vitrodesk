package de.feldlicht.vitrodesk.screens

import de.feldlicht.vitrodesk.VitroDeskApp
import de.feldlicht.vitrodesk.Tab
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.data.KeyAction
import de.feldlicht.vitrodesk.data.KeyDef
import de.feldlicht.vitrodesk.data.KeyGroup
import de.feldlicht.vitrodesk.data.KeyLayout
import de.feldlicht.vitrodesk.data.KeyRow
import de.feldlicht.vitrodesk.data.Keys
import de.feldlicht.vitrodesk.data.Settings
import de.feldlicht.vitrodesk.data.Step
import de.feldlicht.vitrodesk.data.moved
import de.feldlicht.vitrodesk.ui.Button
import de.feldlicht.vitrodesk.ui.Card
import de.feldlicht.vitrodesk.ui.Field
import de.feldlicht.vitrodesk.ui.FloatingWindow
import de.feldlicht.vitrodesk.ui.IconButton
import de.feldlicht.vitrodesk.ui.Icons
import de.feldlicht.vitrodesk.ui.Kind
import de.feldlicht.vitrodesk.ui.Line
import de.feldlicht.vitrodesk.ui.MenuRow
import de.feldlicht.vitrodesk.ui.Place
import de.feldlicht.vitrodesk.ui.Segments
import de.feldlicht.vitrodesk.ui.Size
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.Type
import de.feldlicht.vitrodesk.ui.WindowButtons
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.look
import de.feldlicht.vitrodesk.ui.panel
import de.feldlicht.vitrodesk.ui.press
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/** Keys for parts of the app that are gone stay out of sight. */
private fun works(key: KeyDef) = (key.action as? KeyAction.Command)?.let { it.id in Keys.COMMANDS } ?: true

/**
 * The row under the terminal. It keeps its height whatever it shows: the first key leads to the
 * next row, and a long press puts the other signs of a key in its place.
 */
@Composable
internal fun KeyRowBar(stage: Stage, app: VitroDeskApp, visible: Boolean) {
  val choices = app.settings.now
  val height = when (choices.keySize) { Step.SMALL -> 38.dp; Step.NORMAL -> Size.touch; Step.LARGE -> 54.dp }
  Box(Modifier.padding(top = Space.s2).height(height).fillMaxWidth(), Alignment.Center) {
    // Kept while another page is in front.
    var at by rememberSaveable { mutableIntStateOf(0) }
    if (!visible) return@Box
    val rows = choices.keys.rows.filter { row -> row.groups.any { g -> g.keys.any(::works) } }
    var others by remember { mutableStateOf<List<KeyDef>?>(null) }
    val row = rows.getOrNull(at.coerceAtMost(rows.lastIndex)) ?: return@Box
    val groups = others?.let { listOf(it) } ?: row.groups.map { it.keys.filter(::works) }.filter { it.isNotEmpty() }
    key(row.id, others) {
      Row(Modifier.panel(height / 2).padding(horizontal = Space.s2).horizontalScroll(rememberScrollState()).height(height), Arrangement.spacedBy(Space.s1), Alignment.CenterVertically) {
        val size = height - 8.dp
        if (others != null) KeyCap("×", size, dim = true) { others = null }
        else if (rows.size > 1) KeyCap(row.label, size, dim = true, spoken = stringResource(R.string.keys_next_row)) { at = (at + 1) % rows.size }
        groups.forEachIndexed { g, keys ->
          if (g > 0 || others != null || rows.size > 1) Box(Modifier.padding(horizontal = Space.s1).height(16.dp).width(Size.line).background(look.line))
          for (k in keys) {
            KeyCap(
              k.label, size, lit = stage.isHeld(k), repeats = Keys.repeats(k), vibrate = choices.vibrate,
              onHold = if (k.variants.isEmpty()) null else ({ others = listOf(k.copy(variants = emptyList())) + k.variants }),
            ) { stage.press(k, choices.keys.tmuxPrefix, app.sessions.active); others = null }
          }
        }
      }
    }
  }
}

@Composable
private fun KeyCap(
  label: String,
  size: androidx.compose.ui.unit.Dp,
  lit: Boolean = false,
  dim: Boolean = false,
  spoken: String = label,
  repeats: Boolean = false,
  vibrate: Boolean = false,
  onHold: (() -> Unit)? = null,
  onPress: () -> Unit,
) {
  val view = LocalView.current
  val scope = rememberCoroutineScope()
  val press by rememberUpdatedState { if (vibrate) view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); onPress() }
  val hold by rememberUpdatedState(onHold)
  var down by remember { mutableStateOf(false) }
  Box(
    Modifier.height(size).defaultMinSize(minWidth = size).clip(RoundedCornerShape(10.dp))
      .background(if (lit) look.accent else if (dim) Color.Transparent else look.fg.copy(alpha = if (down) .2f else .07f))
      .pointerInput(repeats) {
        awaitEachGesture {
          awaitFirstDown()
          down = true
          var done = false
          // Held arrows come again and again; other keys show what else they have.
          val held: Job = scope.launch {
            if (repeats) {
              delay(HOLD_MS)
              done = true
              while (true) { press(); delay(REPEAT_MS) }
            } else if (hold != null) {
              delay(HOLD_MS)
              done = true
              hold?.invoke()
            }
          }
          val up = waitForUpOrCancellation()
          held.cancel()
          down = false
          if (up != null && !done) press()
        }
      }
      .semantics { role = Role.Button; contentDescription = spoken; onClick { press(); true } }
      .padding(horizontal = Space.s3),
    Alignment.Center,
  ) { Words(label, color = if (lit) look.onAccent else if (dim) look.dim else look.fg, strong = dim) }
}

private const val HOLD_MS = 350L
private const val REPEAT_MS = 70L

/** Does what a key stands for. Shift is kept here, Ctrl and Alt by the terminal. */
internal fun Stage.press(key: KeyDef, prefix: String, tab: Tab?) {
  val view = active ?: return
  val shifted = shift
  when (val action = key.action) {
    is KeyAction.Modifier -> {
      if (action.name == "shift") shift = !shift else view.toggleModifier(action.name)
      return
    }
    is KeyAction.Named -> view.sendKey(action.name, shifted)
    is KeyAction.Text -> view.typeText(if (shifted) action.text.uppercase() else action.text)
    is KeyAction.Ctrl -> view.send(Keys.control(action.char).toByteArray())
    is KeyAction.Raw -> view.send(action.data.toByteArray())
    is KeyAction.Tmux -> view.send(Keys.tmux(action, prefix).toByteArray())
    is KeyAction.Command -> when (action.id) {
      "paste" -> view.context.clipText()?.let(view::paste)
      "search" -> find()
      "panel.history" -> extra = tab?.let(Extra::History)
      "panel.snippets" -> extra = tab?.let(Extra::Snippets)
      "tmux.windows" -> extra = tab?.let(Extra::Windows)
    }
  }
  shift = false
}

internal fun Stage.isHeld(key: KeyDef): Boolean = when ((key.action as? KeyAction.Modifier)?.name) {
  "ctrl" -> modifiers.first != "inactive"
  "alt" -> modifiers.second != "inactive"
  "shift" -> shift
  else -> false
}

private sealed interface Edit {
  data class Key(val row: String, val group: String, val at: Int) : Edit
  data class Add(val row: String, val group: String) : Edit
  data class Row(val row: String) : Edit
  data class Rename(val row: String) : Edit
  data object NewRow : Edit
  data object Reset : Edit
}

/** The rows as they are, every key a press away from being moved or taken out. */
@Composable
internal fun KeyRowsEditor(settings: Settings) {
  val layout = settings.now.keys
  val change = { next: KeyLayout -> settings.change { copy(keys = next) } }
  var edit by remember { mutableStateOf<Edit?>(null) }
  val close = { edit = null }

  Card(
    Modifier.fillMaxWidth(), stringResource(R.string.keys_edit),
    actions = {
      IconButton(Icons.Undo, stringResource(R.string.keys_reset)) { edit = Edit.Reset }
      IconButton(Icons.Plus, stringResource(R.string.keys_new_row)) { edit = Edit.NewRow }
    },
  ) {
    Setting(stringResource(R.string.keys_prefix), stringResource(R.string.keys_prefix_hint)) {
      Segments(listOf("b" to "Ctrl + B", "a" to "Ctrl + A", " " to "Ctrl + Space").let { known -> if (known.any { it.first == layout.tmuxPrefix }) known else known + (layout.tmuxPrefix to "Ctrl + ${layout.tmuxPrefix.uppercase()}") }, layout.tmuxPrefix) {
        change(layout.copy(tmuxPrefix = it))
      }
    }
    for (row in layout.rows) key(row.id) {
      Line()
      Row(Modifier.fillMaxWidth().padding(start = Space.s4, end = Space.s1), Arrangement.spacedBy(Space.s2), Alignment.CenterVertically) {
        Words(row.label, Modifier.width(56.dp), color = look.dim, strong = true)
        FlowRow(Modifier.weight(1f).padding(vertical = Space.s2), Arrangement.spacedBy(Space.s3), Arrangement.spacedBy(Space.s1)) {
          for (group in row.groups) FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s1), verticalArrangement = Arrangement.spacedBy(Space.s1)) {
            group.keys.forEachIndexed { i, k -> if (works(k)) Cap(k.label) { edit = Edit.Key(row.id, group.id, i) } }
            Cap("+", faint = true, spoken = stringResource(R.string.keys_add)) { edit = Edit.Add(row.id, group.id) }
          }
        }
        IconButton(Icons.More, stringResource(R.string.more)) { edit = Edit.Row(row.id) }
      }
    }
  }

  when (val e = edit) {
    null -> {}
    is Edit.Key -> {
      val key = layout.rows.find { it.id == e.row }?.groups?.find { it.id == e.group }?.keys?.getOrNull(e.at) ?: return
      val move = { by: Int -> change(layout.group(e.row, e.group) { it.copy(keys = it.keys.moved(e.at, by)) }); edit = e.copy(at = e.at + by) }
      val size = layout.rows.first { it.id == e.row }.groups.first { it.id == e.group }.keys.size
      FloatingWindow(key.label, close, width = 240.dp) {
        if (e.at > 0) MenuRow(Icons.ArrowLeft, stringResource(R.string.keys_left)) { move(-1) }
        if (e.at < size - 1) MenuRow(Icons.ChevronRight, stringResource(R.string.keys_right)) { move(1) }
        MenuRow(Icons.Trash, stringResource(R.string.keys_remove), danger = true) {
          edit = null
          // A group without keys is of no use.
          change(layout.group(e.row, e.group) { g -> g.copy(keys = g.keys.filterIndexed { i, _ -> i != e.at }).takeIf { it.keys.isNotEmpty() } })
        }
      }
    }
    is Edit.Add -> PickKey(close) { key ->
      edit = null
      change(layout.group(e.row, e.group) { it.copy(keys = it.keys + key) })
    }
    is Edit.Row -> {
      val at = layout.rows.indexOfFirst { it.id == e.row }
      if (at < 0) return
      FloatingWindow(layout.rows[at].label, close, width = 260.dp) {
        MenuRow(Icons.Pencil, stringResource(R.string.files_rename)) { edit = Edit.Rename(e.row) }
        MenuRow(Icons.Plus, stringResource(R.string.keys_new_group)) {
          val group = KeyGroup(UUID.randomUUID().toString())
          change(layout.row(e.row) { it.copy(groups = it.groups + group) })
          edit = Edit.Add(e.row, group.id)
        }
        if (at > 0) MenuRow(Icons.ChevronUp, stringResource(R.string.keys_up)) { change(layout.copy(rows = layout.rows.moved(at, -1))) }
        if (at < layout.rows.lastIndex) MenuRow(Icons.ChevronDown, stringResource(R.string.keys_down)) { change(layout.copy(rows = layout.rows.moved(at, 1))) }
        if (layout.rows.size > 1) MenuRow(Icons.Trash, stringResource(R.string.delete), danger = true) { edit = null; change(layout.row(e.row) { null }) }
      }
    }
    is Edit.Rename -> NameWindow(stringResource(R.string.files_rename), layout.rows.find { it.id == e.row }?.label.orEmpty(), stringResource(R.string.save), close, valid = { it.isNotBlank() }) { name ->
      edit = null
      change(layout.row(e.row) { it.copy(label = name.trim()) })
    }
    Edit.NewRow -> NameWindow(stringResource(R.string.keys_new_row), "", stringResource(R.string.files_create), close, valid = { it.isNotBlank() }) { name ->
      edit = null
      change(layout.copy(rows = layout.rows + KeyRow(UUID.randomUUID().toString(), name.trim(), listOf(KeyGroup(UUID.randomUUID().toString())))))
    }
    Edit.Reset -> FloatingWindow(stringResource(R.string.keys_reset), close) {
      Words(stringResource(R.string.keys_reset_text), Modifier.padding(Space.s4), color = look.dim, lines = 4)
      WindowButtons {
        Button(stringResource(R.string.cancel), onClick = close)
        Button(stringResource(R.string.keys_reset), kind = Kind.DANGER) { edit = null; change(Keys.standard) }
      }
    }
  }
}

@Composable
private fun Cap(label: String, faint: Boolean = false, spoken: String = label, onClick: () -> Unit) =
  Box(
    Modifier.height(34.dp).defaultMinSize(minWidth = 34.dp).clip(RoundedCornerShape(10.dp)).background(look.fg.copy(alpha = if (faint) .03f else .09f)).press(spoken, onClick = onClick).padding(horizontal = Space.s2),
    Alignment.Center,
  ) { Words(label, color = if (faint) look.dim else look.fg) }

private enum class Own { TEXT, RUN, CTRL }

/** Every key there is, and own ones: a text, a command that runs, or Ctrl with a letter. */
@Composable
private fun PickKey(onClose: () -> Unit, onPick: (KeyDef) -> Unit) {
  var own by remember { mutableStateOf(Own.TEXT) }
  var value by remember { mutableStateOf("") }
  var label by remember { mutableStateOf("") }
  FloatingWindow(stringResource(R.string.keys_add), onClose, Place.CENTER, 560.dp) {
    FlowRow(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s1), Arrangement.spacedBy(Space.s1)) {
      for (k in Keys.all) Cap(k.label) { onPick(Keys.key(k.id)) }
    }
    Line()
    Column(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s2)) {
      Words(stringResource(R.string.keys_own), size = Type.medium, strong = true)
      Segments(listOf(Own.TEXT to stringResource(R.string.keys_text), Own.RUN to stringResource(R.string.keys_run), Own.CTRL to stringResource(R.string.keys_ctrl)), own) { own = it }
      Field(value, { value = it }, stringResource(when (own) { Own.TEXT -> R.string.keys_text; Own.RUN -> R.string.keys_run; Own.CTRL -> R.string.keys_letter }), Modifier.fillMaxWidth())
      Field(label, { label = it }, stringResource(R.string.keys_label), Modifier.fillMaxWidth())
    }
    WindowButtons {
      Button(stringResource(R.string.cancel), onClick = onClose)
      Button(stringResource(R.string.keys_add), kind = Kind.PRIMARY, enabled = value.isNotEmpty() && (own != Own.CTRL || value.isNotBlank())) {
        val letter = value.trim().take(1).lowercase()
        val action = when (own) {
          Own.TEXT -> KeyAction.Text(value)
          Own.RUN -> KeyAction.Raw(value + "\r")
          Own.CTRL -> KeyAction.Ctrl(letter)
        }
        onPick(KeyDef(UUID.randomUUID().toString(), label.trim().ifEmpty { if (own == Own.CTRL) "^${letter.uppercase()}" else value.take(8) }, action))
      }
    }
  }
}
