package de.feldlicht.vitrodesk.terminal

import android.content.Context
import android.graphics.Typeface

/** The fonts the app ships for the terminal, by the family name in the settings. */
object TerminalFonts {
  const val SYSTEM = "monospace"
  const val DEFAULT = "CaskaydiaCove NFM"

  private val files = mapOf(
    DEFAULT to "CaskaydiaCoveNerdFontMono",
    "JetBrainsMono NFM" to "JetBrainsMonoNerdFontMono",
  )

  private val loaded = HashMap<String, Typeface>()

  /** A style without a file of its own is made from the nearest one. */
  @Synchronized
  fun load(context: Context, family: String, style: Int): Typeface {
    val file = files[family] ?: return Typeface.create(Typeface.MONOSPACE, style)
    return loaded.getOrPut("$file/$style") {
      val bold = style and Typeface.BOLD != 0
      val italic = style and Typeface.ITALIC != 0
      val exact = when {
        bold && italic -> "BoldItalic"
        bold -> "Bold"
        italic -> "Italic"
        else -> "Regular"
      }
      asset(context, "$file-$exact")
        ?: asset(context, if (bold) "$file-Bold" else "$file-Regular")?.let { Typeface.create(it, style) }
        ?: Typeface.create(Typeface.MONOSPACE, style)
    }
  }

  private fun asset(context: Context, name: String): Typeface? = try {
    Typeface.createFromAsset(context.assets, "fonts/$name.ttf")
  } catch (_: RuntimeException) {
    null
  }
}
