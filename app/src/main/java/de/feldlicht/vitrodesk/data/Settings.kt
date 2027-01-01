package de.feldlicht.vitrodesk.data

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class Mode { SYSTEM, LIGHT, DARK }
enum class Step { SMALL, NORMAL, LARGE }

/** Everything there is to choose, with what it is before anyone does. */
@Serializable
data class Choices(
  /** "de", "en", or null for that of the device. */
  val language: String? = null,
  val mode: Mode = Mode.SYSTEM,
  val design: String = "vitrodesk",
  /** Null is the design's own. */
  val accent: String? = null,
  val textSize: Step = Step.NORMAL,
  val widgetAddresses: Boolean = true,
  /** A design, [CUSTOM], or null for that of the app. */
  val terminalDesign: String? = null,
  val customColors: Map<String, String> = emptyMap(),
  val font: String = "CaskaydiaCove NFM",
  val fontSize: Float = FONT_SIZE,
  val lineHeight: Float = 1f,
  val cursor: String = "block",
  val cursorBlinks: Boolean = true,
  val bell: String = "none",
  val clickLinks: Boolean = true,
  val programsCopy: Boolean = true,
  val history: Boolean = true,
  val suggest: Boolean = false,
  val doubleTapTab: Boolean = false,
  val screenOn: Boolean = false,
  val background: Boolean = true,
  val vibrate: Boolean = true,
  val keySize: Step = Step.NORMAL,
  val keyRow: Boolean = true,
  val keys: KeyLayout = Keys.standard,
  val hiddenFiles: Boolean = true,
  val askTrash: Boolean = true,
  val wrapLines: Boolean = false,
  /** Folders of servers that show only their name. */
  val closedFolders: Set<String> = emptySet(),
  /** How much of the room the left of two tabs has. */
  val splitShare: Float = .5f,
  /** How long the app may be away before App Lock closes it, in milliseconds. */
  val lockAfter: Long = 15_000,
  /** Nothing of the app is seen in the list of open apps. */
  val hidePreview: Boolean = false,
  /** The server the tools looked at last. */
  val toolHost: Long? = null,
) {
  companion object {
    const val CUSTOM = "custom"
    const val FONT_SIZE = 14f
    val FONT_SIZES = 6f..40f
    val HEX = Regex("#[0-9a-fA-F]{6}")
  }
}

/** The choices of this device. Read by the screens as they are, so a change shows at once. */
class Settings(private val context: Context) {
  private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

  var now by mutableStateOf(load())
    private set

  fun change(with: Choices.() -> Choices) {
    val next = now.with()
    if (next == now) return
    now = next
    save(next)
  }

  private fun save(choices: Choices) = prefs.edit().putString(KEY, JSON.encodeToString(choices)).apply()

  private fun load(): Choices {
    prefs.getString(KEY, null)?.let { saved ->
      // One bad value must not cost all the others.
      return runCatching { JSON.decodeFromString<Choices>(saved) }.getOrElse { Log.w(TAG, "Settings are not readable", it); Choices() }
    }
    return Choices()
  }

  internal companion object {
    const val TAG = "VitroDesk"
    const val KEY = "choices"
    val JSON = Json { ignoreUnknownKeys = true; coerceInputValues = true }
  }
}
