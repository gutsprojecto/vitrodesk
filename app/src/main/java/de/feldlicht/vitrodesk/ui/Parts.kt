package de.feldlicht.vitrodesk.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.paint
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp

@Composable
fun Words(
  text: String,
  modifier: Modifier = Modifier,
  size: TextUnit = Type.normal,
  color: Color = look.fg,
  strong: Boolean = false,
  lines: Int = 1,
) = BasicText(
  text,
  modifier,
  style = TextStyle(color = color, fontSize = size, fontFamily = Type.family, fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal),
  maxLines = lines,
  overflow = TextOverflow.Ellipsis,
)

@Composable
fun Glyph(icon: ImageVector, modifier: Modifier = Modifier, color: Color = look.fg, size: Dp = Size.icon) =
  Box(modifier.size(size).paint(rememberVectorPainter(icon), colorFilter = ColorFilter.tint(color)))

/** A press, with the light a mouse over it brings. */
@Composable
fun Modifier.press(label: String? = null, enabled: Boolean = true, onClick: () -> Unit): Modifier {
  val source = remember { MutableInteractionSource() }
  val hovered by source.collectIsHoveredAsState()
  return this
    .hoverable(source, enabled)
    .background(if (hovered && enabled) look.fg.copy(alpha = .08f) else Color.Transparent)
    .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
    .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)
}

/** The other mouse button. Touch has its long press for this. */
fun Modifier.onRightClick(onClick: () -> Unit): Modifier = pointerInput(onClick) {
  awaitPointerEventScope {
    while (true) {
      val event = awaitPointerEvent(PointerEventPass.Initial)
      if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
        event.changes.forEach { it.consume() }
        onClick()
      }
    }
  }
}

@Composable
fun IconButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, color: Color = look.dim, onClick: () -> Unit) =
  Box(modifier.size(Size.touch).clip(RoundedCornerShape(Size.control)).press(label, onClick = onClick), Alignment.Center) { Glyph(icon, color = color) }

enum class Kind { NORMAL, PRIMARY, DANGER }

@Composable
fun Button(text: String, modifier: Modifier = Modifier, kind: Kind = Kind.NORMAL, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
  val look = look
  val back = when (kind) {
    Kind.PRIMARY -> look.accent.copy(alpha = if (enabled) 1f else .35f)
    Kind.DANGER -> look.error.copy(alpha = .22f)
    Kind.NORMAL -> look.fg.copy(alpha = .09f)
  }
  val ink = when (kind) {
    Kind.PRIMARY -> look.onAccent
    Kind.DANGER -> look.error
    Kind.NORMAL -> look.fg
  }.copy(alpha = if (enabled) 1f else .4f)
  Row(
    modifier.height(Size.touch).clip(RoundedCornerShape(Size.control)).background(back).press(enabled = enabled, onClick = onClick).padding(horizontal = Space.s4),
    Arrangement.spacedBy(Space.s2, Alignment.CenterHorizontally),
    Alignment.CenterVertically,
  ) {
    if (icon != null) Glyph(icon, color = ink)
    Words(text, color = ink, strong = kind != Kind.NORMAL)
  }
}

/** A glass card with its name on top, the same on every page. */
@Composable
fun Card(modifier: Modifier = Modifier, title: String? = null, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) =
  Column(modifier.glass(Size.card)) {
    if (title != null) {
      Row(Modifier.fillMaxWidth().height(Size.touch).padding(start = Space.s4, end = Space.s1), verticalAlignment = Alignment.CenterVertically) {
        Words(title, Modifier.weight(1f), strong = true)
        actions()
      }
      Line()
    }
    content()
  }

/** A few choices side by side, one of them on. */
@Composable
fun <T> Segments(options: List<Pair<T, String>>, value: T, /** For more than fit: they can be pushed along. */ scroll: Boolean = false, onPick: (T) -> Unit) =
  Row((if (scroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier).clip(RoundedCornerShape(Size.control)).background(look.fg.copy(alpha = .07f)).padding(3.dp), Arrangement.spacedBy(2.dp)) {
    for ((option, name) in options) {
      val on = option == value
      Box(
        (if (scroll) Modifier else Modifier.weight(1f, fill = false)).height(34.dp).clip(RoundedCornerShape(Size.control - 3.dp)).background(if (on) look.fg.copy(alpha = .16f) else Color.Transparent)
          .press { onPick(option) }.semantics { selected = on }.padding(horizontal = Space.s3),
        Alignment.Center,
      ) {
        // Bold letters are wider. Their room is always there, so nothing moves.
        Words(name, Modifier.alpha(0f).clearAndSetSemantics { }, strong = true)
        Words(name, color = if (on) look.fg else look.dim, strong = on)
      }
    }
  }

/** Only the picture of a switch: the whole row around it is what gets pressed. */
@Composable
fun Switch(on: Boolean) =
  Box(Modifier.size(width = 40.dp, height = 24.dp).clip(RoundedCornerShape(12.dp)).background(if (on) look.accent else look.fg.copy(alpha = .18f)).padding(3.dp), if (on) Alignment.CenterEnd else Alignment.CenterStart) {
    Box(Modifier.size(18.dp).clip(RoundedCornerShape(9.dp)).background(if (on) look.onAccent else look.fg.copy(alpha = .8f)))
  }

@Composable
fun Line(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(Size.line).background(look.fg.copy(alpha = .08f)))

@Composable
fun Field(
  value: String,
  onChange: (String) -> Unit,
  hint: String,
  modifier: Modifier = Modifier,
  icon: ImageVector? = null,
  secret: Boolean = false,
  numbers: Boolean = false,
  lines: Int = 1,
  onDone: (() -> Unit)? = null,
) {
  val look = look
  val shape = RoundedCornerShape(Size.control)
  val focus = remember { FocusRequester() }
  LocalFirstField.current?.let { window -> remember { if (window.field == null) window.field = focus } }
  // Only the one that is typed into shows what is selected.
  var active by remember { mutableStateOf(false) }
  // Starts all selected, so typing replaces a name that is already there.
  var typed by remember { mutableStateOf(TextFieldValue(value, TextRange(0, value.length))) }
  BasicTextField(
    (if (typed.text == value) typed else TextFieldValue(value, TextRange(value.length))).let { if (active) it else it.copy(selection = TextRange(it.text.length)) },
    {
      // A field that is not active yet reports only the selection it was shown with.
      if (active || it.text != value) typed = it
      if (it.text != value) onChange(it.text)
    },
    modifier.focusRequester(focus).onFocusChanged { active = it.isFocused }.defaultMinSize(minHeight = Size.touch),
    textStyle = TextStyle(color = look.fg, fontSize = Type.normal, fontFamily = Type.family),
    singleLine = lines == 1,
    maxLines = lines,
    cursorBrush = SolidColor(look.accent),
    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
    keyboardOptions = KeyboardOptions(
      autoCorrectEnabled = false,
      keyboardType = if (secret) KeyboardType.Password else if (numbers) KeyboardType.Number else KeyboardType.Text,
      imeAction = if (onDone != null) ImeAction.Done else ImeAction.Next,
    ),
    keyboardActions = if (onDone != null) KeyboardActions(onDone = { onDone() }) else KeyboardActions.Default,
    decorationBox = { inner ->
      Row(
        Modifier.clip(shape).background(look.field.copy(alpha = .55f)).border(Size.line, look.fg.copy(alpha = .12f), shape)
          .defaultMinSize(minHeight = Size.touch).padding(horizontal = Space.s3, vertical = Space.s2),
        Arrangement.spacedBy(Space.s2),
        Alignment.CenterVertically,
      ) {
        if (icon != null) Glyph(icon, color = look.dim)
        Box(Modifier.weight(1f)) {
          if (value.isEmpty()) Words(hint, color = look.dim)
          inner()
        }
      }
    },
  )
}
