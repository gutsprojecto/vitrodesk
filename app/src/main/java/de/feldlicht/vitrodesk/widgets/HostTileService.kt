package de.feldlicht.vitrodesk.widgets

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import de.feldlicht.vitrodesk.MainActivity
import de.feldlicht.vitrodesk.R

/** The tile in the quick settings: opens one server, or asks which one it is to be. */
class HostTileService : TileService() {
  override fun onStartListening() {
    val tile = qsTile ?: return
    val server = Outside.tile(this)
    tile.label = server?.name ?: getString(R.string.tile)
    if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (server == null) getString(R.string.tile_choose) else null
    // A button, not a switch: never lit.
    tile.state = Tile.STATE_INACTIVE
    tile.updateTile()
  }

  override fun onClick() { if (isLocked) unlockAndRun(::open) else open() }

  @SuppressLint("StartActivityAndCollapseDeprecated")
  private fun open() {
    val server = Outside.tile(this)
    val intent = if (server != null) Outside.open(this, server.id)
    else Intent(this, MainActivity::class.java).setAction(ACTION_QS_TILE_PREFERENCES).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 3, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    else @Suppress("DEPRECATION") startActivityAndCollapse(intent)
  }

  companion object {
    fun refresh(context: Context) { runCatching { requestListeningState(context, ComponentName(context, HostTileService::class.java)) } }
  }
}
