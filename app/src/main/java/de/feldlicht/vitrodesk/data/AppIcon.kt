package de.feldlicht.vitrodesk.data

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import de.feldlicht.vitrodesk.MainActivity
import de.feldlicht.vitrodesk.R

/** The icons to choose from. Each is a way in of its own in the manifest, and Android remembers which is on. */
enum class AppIcon(private val entry: String, val icon: Int, val label: Int) {
  ICE("IconIce", R.mipmap.ic_launcher, R.string.icon_ice),
  WHITE("IconWhite", R.mipmap.ic_launcher_white, R.string.set_light),
  DARK("IconDark", R.mipmap.ic_launcher_dark, R.string.set_dark);

  private fun of(context: Context) = ComponentName(context.packageName, "${MainActivity::class.java.name.substringBeforeLast('.')}.$entry")

  private fun isOn(context: Context) = when (context.packageManager.getComponentEnabledSetting(of(context))) {
    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> this == ICE
    PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
    else -> false
  }

  companion object {
    fun now(context: Context) = entries.find { it.isOn(context) } ?: ICE

    fun choose(context: Context, icon: AppIcon) {
      // The new one first: without any, launchers take the app for removed.
      for (one in entries.sortedByDescending { it == icon }) {
        val state = if (one == icon) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        context.packageManager.setComponentEnabledSetting(one.of(context), state, PackageManager.DONT_KILL_APP)
      }
    }
  }
}
