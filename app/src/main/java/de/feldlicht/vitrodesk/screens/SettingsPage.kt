package de.feldlicht.vitrodesk.screens

import androidx.compose.ui.platform.LocalWindowInfo
import android.os.PowerManager
import android.content.Intent
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.VitroDeskApp
import de.feldlicht.vitrodesk.data.AppIcon
import de.feldlicht.vitrodesk.data.Choices
import de.feldlicht.vitrodesk.data.Mode
import de.feldlicht.vitrodesk.data.Settings
import de.feldlicht.vitrodesk.data.Step
import de.feldlicht.vitrodesk.ui.Button
import de.feldlicht.vitrodesk.ui.Card
import de.feldlicht.vitrodesk.ui.Design
import de.feldlicht.vitrodesk.ui.Field
import de.feldlicht.vitrodesk.ui.FloatingWindow
import de.feldlicht.vitrodesk.ui.IconButton
import de.feldlicht.vitrodesk.ui.Icons
import de.feldlicht.vitrodesk.ui.Kind
import de.feldlicht.vitrodesk.ui.Line
import de.feldlicht.vitrodesk.ui.LocalLooks
import de.feldlicht.vitrodesk.ui.Looks
import de.feldlicht.vitrodesk.ui.MenuRow
import de.feldlicht.vitrodesk.ui.Place
import de.feldlicht.vitrodesk.ui.Segments
import de.feldlicht.vitrodesk.ui.Size
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.Switch
import de.feldlicht.vitrodesk.ui.Type
import de.feldlicht.vitrodesk.ui.WindowButtons
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.color
import de.feldlicht.vitrodesk.ui.look
import de.feldlicht.vitrodesk.ui.press

private enum class Section(val icon: ImageVector, val label: Int) {
  LOOK(Icons.Eye, R.string.set_look),
  TERMINAL(Icons.Terminal, R.string.set_terminal),
  KEYS(Icons.Keyboard, R.string.set_keys),
  FILES(Icons.Folder, R.string.files),
  SAFETY(Icons.Shield, R.string.set_safety),
  ABOUT(Icons.File, R.string.about),
}

@Composable
fun SettingsPage(app: VitroDeskApp) = PageFrame(stringResource(R.string.page_settings)) {
  var section by rememberSaveable { mutableStateOf(Section.LOOK) }
  val settings = app.settings
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val wide = maxWidth > 720.dp
    val content: @Composable () -> Unit = {
      // Every section starts at its top again.
      key(section) {
        Column(Modifier.fillMaxSize().pageScroll(), Arrangement.spacedBy(Grid.gap)) {
          when (section) {
            Section.LOOK -> LookSection(settings)
            Section.TERMINAL -> TerminalSection(settings)
            Section.KEYS -> KeysSection(settings)
            Section.FILES -> FilesSection(settings)
            Section.SAFETY -> SafetySection(app)
            Section.ABOUT -> AboutSection()
          }
        }
      }
    }
    if (wide) {
      Row(horizontalArrangement = Arrangement.spacedBy(Grid.gap)) {
        Card(Modifier.width(220.dp)) {
          Column(Modifier.padding(Space.s1)) { for (s in Section.entries) PlaceRow(s.icon, stringResource(s.label), s == section) { section = s } }
        }
        content()
      }
    } else {
      Column(verticalArrangement = Arrangement.spacedBy(Grid.gap)) {
        Row(Modifier.fillMaxWidth()) {
          Segments(Section.entries.map { it to stringResource(it.label) }, section, scroll = true) { section = it }
        }
        content()
      }
    }
  }
}

/** A setting: its name at the left, what to choose at the right, or below where that needs room. */
@Composable
internal fun Setting(name: String, hint: String? = null, below: Boolean = false, control: @Composable () -> Unit) {
  val label: @Composable (Modifier) -> Unit = { modifier ->
    Column(modifier) {
      Words(name, lines = 2)
      if (hint != null) Words(hint, size = Type.small, color = look.dim, lines = 3)
    }
  }
  BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = Space.s4, vertical = Space.s2)) {
    if (below || maxWidth < 460.dp) Column(verticalArrangement = Arrangement.spacedBy(Space.s2)) { label(Modifier); control() }
    else Row(Modifier.defaultMinSize(minHeight = 36.dp), Arrangement.spacedBy(Space.s4), Alignment.CenterVertically) { label(Modifier.weight(1f)); control() }
  }
}

/** Without [inset] for a window that has its own edge around everything. */
@Composable
internal fun Toggle(name: String, on: Boolean, hint: String? = null, inset: Boolean = true, change: (Boolean) -> Unit) =
  Row(
    Modifier.fillMaxWidth().defaultMinSize(minHeight = Size.row).press { change(!on) }.semantics { selected = on }.padding(horizontal = if (inset) Space.s4 else 0.dp, vertical = Space.s2),
    Arrangement.spacedBy(Space.s4), Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f)) {
      Words(name, lines = 2)
      if (hint != null) Words(hint, size = Type.small, color = look.dim, lines = 3)
    }
    Switch(on)
  }

@Composable
private fun ColumnScope.LookSection(settings: Settings) {
  val now = settings.now
  Card(Modifier.fillMaxWidth(), stringResource(R.string.set_design)) {
    Setting(stringResource(R.string.set_mode)) {
      Segments(listOf(Mode.SYSTEM to stringResource(R.string.set_system), Mode.LIGHT to stringResource(R.string.set_light), Mode.DARK to stringResource(R.string.set_dark)), now.mode) {
        settings.change { copy(mode = it) }
      }
    }
    Line()
    val dark = look.dark
    FlowRow(Modifier.padding(Space.s3), Arrangement.spacedBy(Space.s2), Arrangement.spacedBy(Space.s2)) {
      for (design in Design.entries) DesignTile(design, dark, design == Design.of(now.design)) { settings.change { copy(design = design.id) } }
    }
    Line()
    Setting(stringResource(R.string.set_accent)) {
      FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s1)) {
        val own = LocalLooks.current.app(Design.of(now.design).side(look.dark)).accent
        Swatch(own, stringResource(R.string.set_accent_own), now.accent == null, dot = true) { settings.change { copy(accent = null) } }
        for (hex in ACCENTS) Swatch(color(hex), hex, now.accent == hex) { settings.change { copy(accent = hex) } }
      }
    }
    Line()
    IconSetting()
  }
  Card(Modifier.fillMaxWidth(), stringResource(R.string.set_text)) {
    Setting(stringResource(R.string.set_text_size), stringResource(R.string.set_text_size_hint)) { Steps(now.textSize) { settings.change { copy(textSize = it) } } }
    Line()
    Setting(stringResource(R.string.set_language)) {
      Segments(listOf(null to stringResource(R.string.set_system), "de" to "Deutsch", "en" to "English"), now.language) { settings.change { copy(language = it) } }
    }
    Line()
    Toggle(stringResource(R.string.set_widget), now.widgetAddresses, stringResource(R.string.set_widget_hint)) { settings.change { copy(widgetAddresses = it) } }
  }
}

/** The icon of the app in the launcher. */
@Composable
private fun IconSetting() {
  val context = LocalContext.current
  var chosen by remember { mutableStateOf(AppIcon.now(context)) }
  Setting(stringResource(R.string.set_icon), stringResource(R.string.set_icon_hint)) {
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s2)) {
      for (one in AppIcon.entries) {
        val picture = remember(one) { context.getDrawable(one.icon)!!.toBitmap(144, 144).asImageBitmap() }
        val shape = RoundedCornerShape(Size.control)
        Column(
          Modifier.width(76.dp).clip(shape).border(2.dp, if (one == chosen) look.accent else Color.Transparent, shape)
            .press { if (one != chosen) { AppIcon.choose(context, one); chosen = one } }.semantics { selected = one == chosen }.padding(Space.s2),
          Arrangement.spacedBy(Space.s1), Alignment.CenterHorizontally,
        ) {
          Image(picture, null, Modifier.size(48.dp))
          Words(stringResource(one.label), size = Type.small, color = if (one == chosen) look.fg else look.dim)
        }
      }
    }
  }
}

@Composable
private fun Steps(value: Step, change: (Step) -> Unit) =
  Segments(listOf(Step.SMALL to stringResource(R.string.set_small), Step.NORMAL to stringResource(R.string.set_normal), Step.LARGE to stringResource(R.string.set_large)), value, onPick = change)

@Composable
private fun designName(design: Design) = design.label ?: stringResource(
  when (design) {
    Design.CONTRAST -> R.string.design_contrast
    Design.COLORBLIND -> R.string.design_colorblind
    else -> R.string.design_black
  },
)

/** A small picture of the design in the mode that is on. */
@Composable
private fun DesignTile(design: Design, dark: Boolean, chosen: Boolean, onClick: () -> Unit) {
  val shown = LocalLooks.current.app(design.side(dark))
  val shape = RoundedCornerShape(Size.control)
  Column(
    Modifier.width(132.dp).clip(shape).background(shown.content).border(if (chosen) 2.dp else Size.line, if (chosen) look.accent else look.fg.copy(alpha = .16f), shape)
      .press(onClick = onClick).semantics { selected = chosen }.padding(Space.s3),
    Arrangement.spacedBy(Space.s2),
  ) {
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s1)) {
      for (c in listOf(shown.accent, shown.ok, shown.warn, shown.error, shown.dim)) Box(Modifier.size(12.dp).clip(CircleShape).background(c))
    }
    Words(designName(design), color = shown.fg, strong = chosen)
    Words(stringResource(if (design.light == null) R.string.set_only_dark else R.string.set_both_sides), size = Type.small, color = shown.dim)
  }
}

@Composable
internal fun Swatch(color: Color, name: String, chosen: Boolean, dot: Boolean = false, onClick: () -> Unit) =
  Box(Modifier.size(36.dp).clip(CircleShape).press(name, onClick = onClick).semantics { selected = chosen }.border(2.dp, if (chosen) look.fg else Color.Transparent, CircleShape), Alignment.Center) {
    // The design's own is a ring, every other a full circle.
    Box(if (dot) Modifier.size(24.dp).border(6.dp, color, CircleShape) else Modifier.size(24.dp).clip(CircleShape).background(color))
  }

@Composable
private fun ColumnScope.TerminalSection(settings: Settings) {
  val now = settings.now
  var ownColors by remember { mutableStateOf(false) }
  Card(Modifier.fillMaxWidth(), stringResource(R.string.set_letters)) {
    Sample(now)
    Setting(stringResource(R.string.set_font)) {
      Segments(listOf("CaskaydiaCove NFM" to "Caskaydia Cove", "JetBrainsMono NFM" to "JetBrains Mono", "monospace" to stringResource(R.string.set_font_system)), now.font) {
        settings.change { copy(font = it) }
      }
    }
    Line()
    Setting(stringResource(R.string.set_font_size), stringResource(R.string.set_font_size_hint)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        val change = { by: Float -> settings.change { copy(fontSize = (fontSize + by).coerceIn(Choices.FONT_SIZES)) } }
        IconButton(Icons.Minus, stringResource(R.string.set_smaller)) { change(-1f) }
        Box(Modifier.width(36.dp), Alignment.Center) { Words("%.0f".format(now.fontSize), strong = true) }
        IconButton(Icons.Plus, stringResource(R.string.set_bigger)) { change(1f) }
      }
    }
    Line()
    Setting(stringResource(R.string.set_line_height)) {
      Segments(listOf(1f to stringResource(R.string.set_tight), 1.1f to stringResource(R.string.set_normal), 1.25f to stringResource(R.string.set_loose)), now.lineHeight) { settings.change { copy(lineHeight = it) } }
    }
  }
  Card(Modifier.fillMaxWidth(), stringResource(R.string.set_colors)) {
    Words(stringResource(R.string.set_colors_hint), Modifier.padding(start = Space.s4, end = Space.s4, top = Space.s3), size = Type.small, color = look.dim, lines = 3)
    FlowRow(Modifier.padding(Space.s3), Arrangement.spacedBy(Space.s2), Arrangement.spacedBy(Space.s2)) {
      Pick(stringResource(R.string.set_as_app), now.terminalDesign == null) { settings.change { copy(terminalDesign = null) } }
      for (design in Design.entries) Pick(designName(design), now.terminalDesign == design.id) { settings.change { copy(terminalDesign = design.id) } }
      Pick(stringResource(R.string.set_own), now.terminalDesign == Choices.CUSTOM) { ownColors = true }
    }
  }
  Card(Modifier.fillMaxWidth(), stringResource(R.string.set_cursor)) {
    Setting(stringResource(R.string.set_shape)) {
      Segments(listOf("block" to stringResource(R.string.set_block), "bar" to stringResource(R.string.set_bar), "underline" to stringResource(R.string.set_underline)), now.cursor) { settings.change { copy(cursor = it) } }
    }
    Line()
    Toggle(stringResource(R.string.set_blink), now.cursorBlinks) { settings.change { copy(cursorBlinks = it) } }
  }
  Card(Modifier.fillMaxWidth(), stringResource(R.string.set_behavior)) {
    Setting(stringResource(R.string.set_bell)) {
      Segments(
        listOf("none" to stringResource(R.string.set_off), "sound" to stringResource(R.string.set_sound), "visual" to stringResource(R.string.set_flash), "both" to stringResource(R.string.set_both)), now.bell,
      ) { settings.change { copy(bell = it) } }
    }
    Line()
    Toggle(stringResource(R.string.set_click_links), now.clickLinks, stringResource(R.string.set_click_links_hint)) { settings.change { copy(clickLinks = it) } }
    Line()
    Toggle(stringResource(R.string.set_programs_copy), now.programsCopy, stringResource(R.string.set_programs_copy_hint)) { settings.change { copy(programsCopy = it) } }
    Line()
    Toggle(stringResource(R.string.set_history), now.history, stringResource(R.string.set_history_hint)) { settings.change { copy(history = it) } }
    Line()
    Toggle(stringResource(R.string.set_suggest), now.suggest, stringResource(R.string.set_suggest_hint)) { settings.change { copy(suggest = it) } }
    Line()
    Toggle(stringResource(R.string.set_double_tap), now.doubleTapTab) { settings.change { copy(doubleTapTab = it) } }
    Line()
    Toggle(stringResource(R.string.set_screen_on), now.screenOn, stringResource(R.string.set_screen_on_hint)) { settings.change { copy(screenOn = it) } }
    Line()
    Toggle(stringResource(R.string.set_background), now.background, stringResource(R.string.set_background_hint)) { settings.change { copy(background = it) } }
    if (now.background) StaysAwake()
  }
  if (ownColors) ColorsWindow(settings) { ownColors = false }
}

/** Says so while Android may still end sessions to save power, and leads to where that is changed. */
@Composable
private fun StaysAwake() {
  val context = LocalContext.current
  // Changed in the system's settings: looked at again when the window is back.
  val seen = LocalWindowInfo.current.isWindowFocused
  val free = remember(seen) { context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }
  if (free) return
  Line()
  Setting(stringResource(R.string.set_battery), stringResource(R.string.set_battery_hint)) {
    Button(stringResource(R.string.open)) { runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
  }
}

/** Some lines as the terminal shows them. */
@Composable
private fun Sample(now: Choices) {
  val colors = LocalLooks.current.terminal(look, now)
  val assets = LocalContext.current.assets
  val family = remember(now.font) {
    when (now.font) {
      "CaskaydiaCove NFM" -> FontFamily(Font("fonts/CaskaydiaCoveNerdFontMono-Regular.ttf", assets))
      "JetBrainsMono NFM" -> FontFamily(Font("fonts/JetBrainsMonoNerdFontMono-Regular.ttf", assets))
      else -> FontFamily.Monospace
    }
  }
  val inks = colors.palette!!.map { it?.let(::color) ?: color(colors.foreground!!) }
  Box(Modifier.padding(Space.s3).fillMaxWidth().clip(RoundedCornerShape(Size.control)).background(color(colors.background!!)).padding(Space.s3)) {
    BasicText(
      buildAnnotatedString {
        withStyle(SpanStyle(inks[2])) { append("pi@server") }
        append(":")
        withStyle(SpanStyle(inks[4])) { append("~/web") }
        append("$ git status\n")
        withStyle(SpanStyle(inks[1])) { append("modified: ") }
        append("index.html  ")
        withStyle(SpanStyle(inks[3])) { append("0O 1lI ") }
        withStyle(SpanStyle(inks[5])) { append("-> != ") }
        withStyle(SpanStyle(inks[6])) { append("{ }") }
      },
      style = TextStyle(color = color(colors.foreground!!), fontFamily = family, fontSize = now.fontSize.sp, lineHeight = (now.fontSize * 1.2f * now.lineHeight).sp),
    )
  }
}

@Composable
internal fun Pick(text: String, chosen: Boolean, onClick: () -> Unit) =
  Box(
    Modifier.height(36.dp).clip(CircleShape).background(if (chosen) look.accent else look.fg.copy(alpha = .08f)).press(onClick = onClick).semantics { selected = chosen }.padding(horizontal = Space.s4),
    Alignment.Center,
  ) { Words(text, color = if (chosen) look.onAccent else look.fg, strong = chosen) }

/** Own colors, filled with those that are on now. */
@Composable
private fun ColorsWindow(settings: Settings, onClose: () -> Unit) {
  val looks = LocalLooks.current
  val look = look
  var typed by remember {
    val start = looks.terminal(look, settings.now)
    mutableStateOf(
      buildMap {
        put("background", start.background!!); put("foreground", start.foreground!!); put("cursor", start.cursor!!)
        put("selectionBackground", start.selectionBackground ?: start.palette!![8]!!)
        Looks.PALETTE.forEachIndexed { i, name -> put(name, start.palette!![i] ?: start.foreground!!) }
      },
    )
  }
  val valid = typed.values.all(Choices.HEX::matches)
  FloatingWindow(stringResource(R.string.set_own_title), onClose, Place.CENTER, 560.dp) {
    FlowRow(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s2), Arrangement.spacedBy(Space.s2)) {
      val names = stringArrayResource(R.array.color_names)
      typed.entries.forEachIndexed { i, (name, value) ->
        Row(Modifier.width(168.dp), Arrangement.spacedBy(Space.s2), Alignment.CenterVertically) {
          Box(Modifier.size(28.dp).clip(CircleShape).background(if (Choices.HEX.matches(value)) color(value) else Color.Transparent).border(Size.line, look.fg.copy(alpha = .3f), CircleShape))
          Column(Modifier.weight(1f)) {
            Words(names[i], size = Type.small, color = look.dim)
            Field(value, { typed = typed + (name to it.trim()) }, "#rrggbb", Modifier.fillMaxWidth())
          }
        }
      }
    }
    WindowButtons {
      Button(stringResource(R.string.cancel), onClick = onClose)
      Button(stringResource(R.string.save), kind = Kind.PRIMARY, enabled = valid) {
        settings.change { copy(terminalDesign = Choices.CUSTOM, customColors = typed) }
        onClose()
      }
    }
  }
}

@Composable
private fun ColumnScope.KeysSection(settings: Settings) {
  val now = settings.now
  Card(Modifier.fillMaxWidth(), stringResource(R.string.tool_key_row)) {
    Toggle(stringResource(R.string.set_key_row), now.keyRow) { settings.change { copy(keyRow = it) } }
    Line()
    Setting(stringResource(R.string.set_key_size)) { Steps(now.keySize) { settings.change { copy(keySize = it) } } }
    Line()
    Toggle(stringResource(R.string.set_vibrate), now.vibrate, stringResource(R.string.set_vibrate_hint)) { settings.change { copy(vibrate = it) } }
  }
  KeyRowsEditor(settings)
  Card(Modifier.fillMaxWidth(), stringResource(R.string.set_shortcuts)) {
    for ((keys, what) in SHORTCUTS) {
      Row(Modifier.fillMaxWidth().padding(horizontal = Space.s4, vertical = Space.s2), Arrangement.spacedBy(Space.s4)) {
        Words(stringResource(what), Modifier.weight(1f), lines = 2)
        Words(keys, color = look.dim)
      }
    }
  }
}

private val SHORTCUTS = listOf(
  "Ctrl + Tab" to R.string.short_next, "Ctrl + Shift + Tab" to R.string.short_previous, "Ctrl + Shift + 1 … 9" to R.string.short_number,
  "Ctrl + Shift + P" to R.string.short_palette, "Ctrl + Shift + F" to R.string.short_find, "Ctrl + Shift + T" to R.string.short_new, "Ctrl + Shift + W" to R.string.short_close, "Ctrl + Plus / Minus" to R.string.short_font, "Ctrl + 0" to R.string.short_font_reset,
)

@Composable
private fun ColumnScope.FilesSection(settings: Settings) {
  val now = settings.now
  Card(Modifier.fillMaxWidth(), stringResource(R.string.files)) {
    Toggle(stringResource(R.string.files_hidden_show), now.hiddenFiles, stringResource(R.string.set_hidden_hint)) { settings.change { copy(hiddenFiles = it) } }
    Line()
    Toggle(stringResource(R.string.set_ask_trash), now.askTrash, stringResource(R.string.set_ask_trash_hint)) { settings.change { copy(askTrash = it) } }
    Line()
    Toggle(stringResource(R.string.set_wrap), now.wrapLines) { settings.change { copy(wrapLines = it) } }
  }
}

@Composable
private fun ColumnScope.AboutSection() {
  val links = LocalUriHandler.current
  val scope = rememberCoroutineScope()
  var log by remember { mutableStateOf<String?>(null) }
  val context = LocalContext.current
  val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
  Card(Modifier.fillMaxWidth(), stringResource(R.string.about)) {
    Setting("VitroDesk") { Words("$version · Android ${Build.VERSION.RELEASE}", color = look.dim) }
    Line()
    Column(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s2)) {
      Words(stringResource(R.string.about_by), lines = 2)
      Words(stringResource(R.string.about_thanks), lines = 6)
    }
    Line()
    MenuRow(Icons.Link, "github.com/Termix-SSH/Mobile") { links.openUri("https://github.com/Termix-SSH/Mobile") }
    Line()
    MenuRow(Icons.Log, stringResource(R.string.about_log)) { scope.launch { log = withContext(Dispatchers.IO) { ownLog() } } }
  }
  log?.let { TextWindow(stringResource(R.string.about_log), it) { log = null } }
}

/** What this app has written to the log of the device since it started. */
private fun ownLog(): String = runCatching {
  ProcessBuilder("logcat", "-d", "-v", "time", "-t", "300", "--pid=${android.os.Process.myPid()}", "*:W").redirectErrorStream(true).start().inputStream.bufferedReader().readText().trim()
}.getOrElse { "$it" }.ifEmpty { "-" }

private val ACCENTS = listOf("#3574f0", "#6d5bd0", "#a855f7", "#db4c8f", "#e5484d", "#f59145", "#d4a72c", "#2da44e", "#14a3a3")
