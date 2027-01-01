package de.feldlicht.vitrodesk

import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import de.feldlicht.vitrodesk.screens.LockPage
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import de.feldlicht.vitrodesk.data.Mode
import de.feldlicht.vitrodesk.screens.App
import de.feldlicht.vitrodesk.terminal.Shortcuts
import de.feldlicht.vitrodesk.ui.VitroDeskTheme

class MainActivity : ComponentActivity() {
  private val app get() = application as VitroDeskApp

  override fun onCreate(savedInstanceState: Bundle?) {
    installSplashScreen()
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT, ::isDark),
      navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT, ::isDark),
    )
    // From the list of recent apps the last wish comes again; it was fulfilled then.
    if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) Asked.of(intent)?.let { app.asked = it }
    setContent {
      val lock = app.lock
      LaunchedEffect(lock.opened) { if (lock.opened) app.restoreTabs() }
      LaunchedEffect(app.settings.now.hidePreview) { hidePreview(app.settings.now.hidePreview) }
      VitroDeskTheme(app.looks, app.settings.now) {
        // Below the lock everything stays as it was left, but nobody can read or press it.
        if (lock.opened) Box(if (lock.locked) Modifier.clearAndSetSemantics { } else Modifier) { App(app) }
        if (lock.locked) LockPage(lock)
      }
    }
  }

  /** The signs of the system bars follow the design of the app; Android asks again after each turn of the tablet. */
  private fun isDark(resources: Resources) = when (app.settings.now.mode) {
    Mode.SYSTEM -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    Mode.LIGHT -> false
    Mode.DARK -> true
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    Asked.of(intent)?.let { app.asked = it }
  }

  override fun onStart() {
    super.onStart()
    app.lock.back()
    app.seenAgain()
  }

  override fun onStop() {
    if (!isChangingConfigurations) app.lock.left()
    super.onStop()
  }

  private fun hidePreview(hide: Boolean) {
    if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!hide)
    // Before Android 13 this keeps screenshots from being taken, too.
    else if (hide) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
  }

  /** Shortcuts for the tabs work on every page, not only with the terminal in front. */
  @SuppressLint("RestrictedApi") // Only the androidx class marks it; it is a public method of Activity.
  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    val id = if (app.lock.locked) null else Shortcuts.idFor(event)
    if (id != null && (app.sessions.shortcut(id) || app.shortcut(id))) return true
    return super.dispatchKeyEvent(event)
  }
}
