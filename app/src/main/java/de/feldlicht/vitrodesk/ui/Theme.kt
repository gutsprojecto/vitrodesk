package de.feldlicht.vitrodesk.ui

import android.content.Context
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.data.Choices
import de.feldlicht.vitrodesk.data.Mode
import de.feldlicht.vitrodesk.data.Step
import de.feldlicht.vitrodesk.terminal.TerminalColors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/** The only steps there are between things. */
object Space {
  val s1 = 4.dp
  val s2 = 8.dp
  val s3 = 12.dp
  val s4 = 16.dp
}

object Size {
  val touch = 44.dp
  val row = 52.dp
  val icon = 16.dp
  val line = 1.dp
  val control = 12.dp
  val card = 18.dp
}

object Type {
  val small = 12.sp
  val normal = 13.sp
  val medium = 14.sp
  val title = 16.sp
  val family = FontFamily(Font(R.font.inter_regular, FontWeight.Normal), Font(R.font.inter_semibold, FontWeight.SemiBold))
}

@Immutable
class Look(
  val id: String,
  val dark: Boolean,
  val terminal: String,
  private val tokens: Map<String, Color>,
  /** The accent someone chose instead of the theme's. */
  val picked: Color? = null,
) {
  private fun token(name: String) = tokens[name] ?: Color.Magenta
  val content = token("content")
  val frame = token("frame")
  val field = token("field")
  val fg = token("fg")
  val dim = token("fg-dim")
  val selected = token("selected")
  val hover = token("hover")
  val primary = token("primary")
  val accent = token("accent")
  /** What stands on the accent: white wherever it is clear enough. */
  val onAccent = if (accent.luminance() < .3f) Color.White else Color.Black
  val link = token("link")
  val ok = token("ok")
  val warn = token("warn")
  val error = token("error")
  val line = token("line")
  val poolA = token("chart-3")
  val poolB = token("chart-5")

  fun withAccent(color: Color?) = if (color == null) this else Look(id, dark, terminal, tokens + ("accent" to color), color)

  /** Themes made for contrast get plain areas instead of glass and colors behind text. */
  val plain = id.startsWith("high-contrast")
}

/** One design. Without a light side it is dark in every mode. */
enum class Design(val id: String, val label: String?, val dark: String, val light: String?) {
  VITRODESK("vitrodesk", "VitroDesk", "dark", "light"),
  CATPPUCCIN("catppuccin", "Catppuccin", "catppuccin", "catppuccin-latte"),
  GITHUB("github", "GitHub", "github-dark", "github-light"),
  GRUVBOX("gruvbox", "Gruvbox", "gruvbox", "gruvbox-light"),
  ROSE_PINE("rose-pine", "Rosé Pine", "rose-pine", "rose-pine-dawn"),
  SOLARIZED("solarized", "Solarized", "solarized", "solarized-light"),
  CONTRAST("high-contrast", null, "high-contrast-dark", "high-contrast-light"),
  COLORBLIND("colorblind", null, "colorblind-dark", "colorblind-light"),
  BLACK("black", null, "black", null),
  DRACULA("dracula", "Dracula", "dracula", null),
  NORD("nord", "Nord", "nord", null),
  TOKYO_NIGHT("tokyo-night", "Tokyo Night", "tokyo-night", null);

  fun side(dark: Boolean) = if (dark) this.dark else light ?: this.dark

  companion object {
    fun of(id: String?) = entries.find { it.id == id } ?: VITRODESK
  }
}

/** The themes the app ships, read once. */
class Looks(context: Context) {
  private val apps: Map<String, Look> = read(context, "app").mapValues { (id, value) ->
    val theme = value.jsonObject
    Look(
      id = id,
      dark = theme["base"]!!.jsonPrimitive.content != "light",
      terminal = theme["terminal"]?.jsonPrimitive?.content ?: "termixDark",
      tokens = theme["tokens"]!!.jsonObject.mapValues { color(it.value.jsonPrimitive.content) },
    )
  }
  private val terminals: Map<String, JsonObject> =
    read(context, "terminal").mapValues { it.value.jsonObject["colors"]!!.jsonObject }

  fun app(id: String): Look = apps[id] ?: apps.getValue("dark")

  /**
   * In a light theme the terminal stays a dark window: what runs in it is mostly made for a dark
   * background.
   */
  fun terminal(look: Look, choices: Choices): TerminalColors {
    val night = when (choices.terminalDesign) {
      null, Choices.CUSTOM -> night(look)
      else -> app(Design.of(choices.terminalDesign).dark)
    }
    val standard = colors(night)
    if (choices.terminalDesign != Choices.CUSTOM) return standard
    val own = choices.customColors
    return TerminalColors(
      foreground = own["foreground"] ?: standard.foreground,
      background = own["background"] ?: standard.background,
      cursor = own["cursor"] ?: own["foreground"] ?: standard.cursor,
      cursorAccent = own["cursorAccent"] ?: own["background"] ?: standard.cursorAccent,
      selectionBackground = own["selectionBackground"] ?: standard.selectionBackground,
      selectionForeground = own["selectionForeground"] ?: standard.selectionForeground,
      palette = PALETTE.mapIndexed { i, name -> own[name] ?: standard.palette!![i] },
    )
  }

  private fun colors(night: Look): TerminalColors {
    val colors = terminals[night.terminal] ?: terminals.getValue("termixDark")
    fun named(name: String) = colors[name]?.jsonPrimitive?.content
    val background = hex(night.content)
    val foreground = hex(night.fg)
    return TerminalColors(
      foreground = foreground,
      background = background,
      cursor = foreground,
      cursorAccent = background,
      selectionBackground = named("selectionBackground") ?: named("brightBlack"),
      selectionForeground = named("selectionForeground"),
      palette = PALETTE.map { named(it) },
    )
  }

  /** The look of what lies over the terminal. */
  fun night(look: Look): Look =
    if (look.dark) look else app(Design.entries.first { it.light == look.id }.dark).withAccent(look.picked)

  private fun read(context: Context, name: String): JsonObject =
    Json.parseToJsonElement(context.assets.open("themes/$name.json").bufferedReader().use { it.readText() }).jsonObject

  companion object {
    /** The sixteen colors in their order, by the names they are saved under. */
    val PALETTE = listOf("black", "red", "green", "yellow", "blue", "magenta", "cyan", "white").let { base ->
      base + base.map { "bright" + it.replaceFirstChar(Char::uppercase) }
    }
  }
}

/** "#rrggbb", or "#rrggbbaa" as in CSS. */
internal fun color(hex: String): Color {
  val digits = hex.removePrefix("#")
  val value = digits.toLong(16)
  return if (digits.length == 8) Color((value and 0xff shl 24) or (value shr 8)) else Color(value or 0xff000000)
}

internal fun hex(color: Color): String =
  "#%02x%02x%02x".format((color.red * 255 + .5f).toInt(), (color.green * 255 + .5f).toInt(), (color.blue * 255 + .5f).toInt())

val LocalLook = staticCompositionLocalOf<Look> { error("No look") }
val LocalLooks = staticCompositionLocalOf<Looks> { error("No looks") }

val look: Look @Composable get() = LocalLook.current

@Composable
fun VitroDeskTheme(looks: Looks, choices: Choices, content: @Composable () -> Unit) {
  val dark = when (choices.mode) {
    Mode.SYSTEM -> isSystemInDarkTheme()
    Mode.LIGHT -> false
    Mode.DARK -> true
  }
  val look = remember(looks, choices.design, choices.accent, dark) { looks.app(Design.of(choices.design).side(dark)).withAccent(choices.accent?.let(::color)) }
  val density = LocalDensity.current
  val scale = when (choices.textSize) { Step.SMALL -> .9f; Step.NORMAL -> 1f; Step.LARGE -> 1.15f }
  val context = LocalContext.current
  val configuration = LocalConfiguration.current
  // The activity stays inside, for all that looks for it.
  val speaking = remember(context, configuration, choices.language) { context.speaking(choices.language, configuration) }
  CompositionLocalProvider(
    LocalLooks provides looks,
    LocalLook provides look,
    LocalDensity provides Density(density.density, density.fontScale * scale),
    LocalContext provides speaking,
    LocalConfiguration provides speaking.resources.configuration,
    content = content,
  )
}

/** This context with its texts in [language]; null is that of the device. */
fun Context.speaking(language: String?, base: Configuration = resources.configuration): Context {
  if (language == null) return this
  val next = Configuration(base).apply { setLocale(Locale.forLanguageTag(language)) }
  return ContextThemeWrapper(this, 0).apply { applyOverrideConfiguration(next) }
}

/** What floats over the terminal is dark like it, in light themes too. */
@Composable
fun Night(content: @Composable () -> Unit) =
  CompositionLocalProvider(LocalLook provides LocalLooks.current.night(LocalLook.current), content = content)
