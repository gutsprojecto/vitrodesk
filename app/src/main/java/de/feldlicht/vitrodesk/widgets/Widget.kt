package de.feldlicht.vitrodesk.widgets

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.core.graphics.toColorInt
import de.feldlicht.vitrodesk.Asked
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.data.Settings
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** A server as the widget and the tile know it: they have to work while the data is locked. */
@Serializable
data class Shown(val id: Long, val name: String, val line: String = "", val color: String? = null, val pinned: Boolean = false)

object Outside {
  private const val TILE = "termix.system.tile.host"
  private const val LIST = "servers"
  private fun prefs(context: Context) = context.getSharedPreferences("termix_widgets", Context.MODE_PRIVATE)

  fun servers(context: Context): List<Shown> = runCatching { Settings.JSON.decodeFromString<List<Shown>>(prefs(context).getString(LIST, null) ?: "[]") }.getOrDefault(emptyList())

  /** The pinned servers, or all as long as none is pinned. */
  fun forWidget(all: List<Shown>): List<Shown> = all.filter { it.pinned }.ifEmpty { all }

  fun publish(context: Context, hosts: List<Host>, addresses: Boolean) {
    val text = Settings.JSON.encodeToString(hosts.map { Shown(it.id, it.title, if (addresses) it.subtitle else "", it.color, it.pinned) })
    if (text == prefs(context).getString(LIST, null)) return
    prefs(context).edit().putString(LIST, text).apply()
    val manager = AppWidgetManager.getInstance(context) ?: return
    QuickConnectWidgetProvider.draw(context, manager, manager.getAppWidgetIds(ComponentName(context, QuickConnectWidgetProvider::class.java)))
    HostTileService.refresh(context)
  }

  fun tile(context: Context): Shown? = prefs(context).getInt(TILE, 0).toLong().let { id -> servers(context).find { it.id == id } }
  fun setTile(context: Context, id: Long) {
    prefs(context).edit().putInt(TILE, id.toInt()).apply()
    HostTileService.refresh(context)
  }

  fun open(context: Context, id: Long? = null): Intent =
    Intent(Asked.OPEN).setClassName(context, Asked.DOOR).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).also { if (id != null) it.putExtra(Asked.HOST, id) }
}

/** The servers on the home screen. The class keeps its name, or widgets that are placed would go. */
class QuickConnectWidgetProvider : AppWidgetProvider() {
  override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = draw(context, manager, ids)

  companion object {
    @Suppress("DEPRECATION") // The way without a service needs Android 12.
    fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
      if (ids.isEmpty()) return
      val views = RemoteViews(context.packageName, R.layout.widget)
      views.setRemoteAdapter(R.id.widget_grid, Intent(context, HostCollectionService::class.java))
      views.setEmptyView(R.id.widget_grid, R.id.widget_empty)
      // Every row adds its own server, so this one has to be open for changes. It can only start this app.
      val changeable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
      views.setPendingIntentTemplate(R.id.widget_grid, PendingIntent.getActivity(context, 1, Outside.open(context), PendingIntent.FLAG_UPDATE_CURRENT or changeable))
      views.setOnClickPendingIntent(R.id.widget_empty, PendingIntent.getActivity(context, 2, Outside.open(context), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
      manager.updateAppWidget(ids, views)
      manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_grid)
    }
  }
}

/** Fills the rows of the widget. */
class HostCollectionService : RemoteViewsService() {
  override fun onGetViewFactory(intent: Intent) = object : RemoteViewsFactory {
    private var servers = emptyList<Shown>()
    override fun onCreate() {}
    override fun onDestroy() {}
    override fun onDataSetChanged() { servers = Outside.forWidget(Outside.servers(this@HostCollectionService)) }
    override fun getCount() = servers.size
    override fun getItemId(position: Int) = servers.getOrNull(position)?.id ?: 0
    override fun hasStableIds() = true
    override fun getViewTypeCount() = 1
    override fun getLoadingView() = null
    override fun getViewAt(position: Int): RemoteViews? {
      val server = servers.getOrNull(position) ?: return null
      return RemoteViews(packageName, R.layout.widget_row).apply {
        setTextViewText(R.id.widget_name, server.name)
        setTextViewText(R.id.widget_line, server.line)
        setViewVisibility(R.id.widget_line, if (server.line.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE)
        setInt(R.id.widget_dot, "setColorFilter", server.color?.let { runCatching { it.toColorInt() }.getOrNull() } ?: Color.GRAY)
        setOnClickFillInIntent(R.id.widget_row, Intent().putExtra(Asked.HOST, server.id))
      }
    }
  }
}
