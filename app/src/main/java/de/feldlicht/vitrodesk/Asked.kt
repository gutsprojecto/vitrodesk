package de.feldlicht.vitrodesk

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.service.quicksettings.TileService
import androidx.core.content.IntentCompat
import de.feldlicht.vitrodesk.data.SessionLink

/** What the app was started for from outside. It waits until App Lock is open. */
sealed interface Asked {
  /** The widget or the tile: one of the saved servers. */
  data class Server(val id: Long) : Asked
  data class Link(val link: SessionLink) : Asked
  data class Files(val files: List<Uri>) : Asked
  data class Text(val text: String) : Asked
  /** Which server the tile opens. */
  data object Tile : Asked

  companion object {
    const val OPEN = "de.feldlicht.vitrodesk.OPEN"
    const val HOST = "host"
    const val DOOR = "de.feldlicht.vitrodesk.OpenServer"

    fun of(intent: Intent): Asked? = when (intent.action) {
      // Only through the door that is closed for other apps.
      OPEN -> intent.getLongExtra(HOST, 0).takeIf { it > 0 && intent.component?.className == DOOR }?.let(::Server)
      TileService.ACTION_QS_TILE_PREFERENCES -> Tile
      Intent.ACTION_VIEW -> intent.dataString?.let(SessionLink::parse)?.let(::Link)
      Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
        val files = (
          if (intent.action == Intent.ACTION_SEND) listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
          else IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
          // Only what the other app really hands over: a path could point into this app's own files.
          ).filter { it.scheme == ContentResolver.SCHEME_CONTENT }
        if (files.isNotEmpty()) Files(files) else intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotEmpty() }?.let(::Text)
      }
      else -> null
    }
  }
}
