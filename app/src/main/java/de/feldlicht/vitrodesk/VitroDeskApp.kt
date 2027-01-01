package de.feldlicht.vitrodesk

import de.feldlicht.vitrodesk.files.Done
import android.util.Log
import de.feldlicht.vitrodesk.tools.Reach
import de.feldlicht.vitrodesk.data.AppLock
import de.feldlicht.vitrodesk.data.Backups
import de.feldlicht.vitrodesk.data.HostFiles
import de.feldlicht.vitrodesk.files.FilesTab
import de.feldlicht.vitrodesk.widgets.Outside
import kotlinx.coroutines.flow.combine
import android.widget.Toast
import androidx.compose.runtime.mutableStateOf
import de.feldlicht.vitrodesk.data.History
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.data.Snippets
import de.feldlicht.vitrodesk.screens.Stage
import de.feldlicht.vitrodesk.ssh.Around
import de.feldlicht.vitrodesk.tools.Tunnels
import de.feldlicht.vitrodesk.tools.sendWake
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import de.feldlicht.vitrodesk.data.Choices
import de.feldlicht.vitrodesk.data.Database
import de.feldlicht.vitrodesk.data.Hosts
import de.feldlicht.vitrodesk.data.SecretStore
import de.feldlicht.vitrodesk.data.Settings
import de.feldlicht.vitrodesk.ssh.Connector
import de.feldlicht.vitrodesk.ssh.Prompts
import de.feldlicht.vitrodesk.ui.Looks
import de.feldlicht.vitrodesk.ui.speaking
import de.feldlicht.vitrodesk.service.SessionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Holds what outlives every screen. */
class VitroDeskApp : Application() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val secrets by lazy { SecretStore(this) }
  val database by lazy { Database(this, secrets) }
  val lock by lazy { AppLock(secrets, database) { settings.now.lockAfter } }
  val backups by lazy { Backups(database) }
  val hostFiles by lazy { HostFiles(database, hosts) }
  /** What another app wants. It waits for the lock to be open. */
  var asked by mutableStateOf<Asked?>(null)
  val hosts by lazy { Hosts(database) }
  val snippets by lazy { Snippets(database) }
  val history by lazy { History(database) }
  val prompts = Prompts()
  val stage = Stage()
  /** Files that just arrived, until it was told. */
  var done by mutableStateOf<Done?>(null)
  /** The window that finds everything by its name. */
  var palette by mutableStateOf(false)
  val connector by lazy { Connector(hosts, prompts) }
  val sessions by lazy {
    Sessions(connector, scope, cacheDir, Around(snippets, history, { settings.now }, { id, value -> speaking(settings.now.language).getString(id, value) }) { hosts.pref(it, "passwordFill") == "always" }) { done = it }
  }
  val tunnels by lazy { Tunnels(connector, scope) }
  val reach = Reach()
  val looks by lazy { Looks(this) }
  val settings by lazy { Settings(this) }

  /** For what has to be finished after its screen is gone. */
  fun later(what: suspend () -> Unit) { scope.launch { what() } }

  /** Closes all that is open, before the data is exchanged. */
  suspend fun endAll() { sessions.closeAll(); tunnels.stopAll() }

  /** Counts the presses of the shortcut for a new tab. */
  var newTabAsked by mutableIntStateOf(0)
    private set

  /** Shortcuts that are not about the open tabs. */
  fun shortcut(id: String): Boolean {
    when (id) {
      "newTab" -> newTabAsked++
      "palette" -> palette = !palette
      "find" -> { if (sessions.active?.session == null) return false; stage.finding = true }
      else -> return fontShortcut(id)
    }
    return true
  }

  /** Sends the packet that switches a sleeping computer on. */
  fun wake(host: Host) {
    scope.launch {
      val sent = runCatching { sendWake(host) }.getOrDefault(false)
      val texts = speaking(settings.now.language)
      Toast.makeText(this@VitroDeskApp, texts.getString(if (sent) R.string.wake_sent else R.string.wake_failed, host.title), Toast.LENGTH_SHORT).show()
    }
  }

  /** What the notification tells about. */
  private data class Open(val tabs: List<String>, val tunnels: List<String>, val wanted: Boolean, val language: String?, val front: Int)

  /** How often the app came to the front without its service, which Android may have ended. */
  private var fronts by mutableIntStateOf(0)
  fun seenAgain() { if (!SessionService.running) fronts++ }

  // The tabs of the last time

  private var restored = false

  /** Brings back what was open, once, and from then on keeps what is. */
  fun restoreTabs() {
    if (restored) return
    restored = true
    val prefs = getSharedPreferences("tabs", MODE_PRIVATE)
    scope.launch {
      runCatching {
        val saved = Settings.JSON.decodeFromString<List<Sessions.Saved>>(prefs.getString("open", null) ?: "[]")
        val all = hosts.all()
        if (saved.isNotEmpty()) sessions.restore(saved, all.associateBy { it.id })
        for (h in all) for (t in h.tunnels) if (t.autoStart) tunnels.start(h, t)
      }
      snapshotFlow { sessions.saved() }.distinctUntilChanged().collect { prefs.edit().putString("open", Settings.JSON.encodeToString(it)).apply() }
    }
  }

  /** Makes the letters of the terminal bigger or smaller, while one is in front. */
  private fun fontShortcut(id: String): Boolean {
    if (sessions.active?.session == null) return false
    val size = when (id) {
      "fontBigger" -> settings.now.fontSize + 1
      "fontSmaller" -> settings.now.fontSize - 1
      "fontReset" -> Choices.FONT_SIZE
      else -> return false
    }
    settings.change { copy(fontSize = size.coerceIn(Choices.FONT_SIZES)) }
    return true
  }

  override fun onCreate() {
    super.onCreate()
    // Left behind when the app was ended in the middle of a transfer.
    scope.launch(Dispatchers.IO) { cacheDir.listFiles { f -> f.name.startsWith("transfer-") || f.name == FilesTab.OPENED }?.forEach { it.deleteRecursively() } }
    SessionService.onDisconnectAll = { scope.launch { sessions.closeAll(); tunnels.stopAll() } }
    scope.launch { snapshotFlow { lock.locked }.collect(stage::hold) }
    scope.launch { snapshotFlow { sessions.tabs.map { it.id }.toSet() }.collect(stage::keepOnly) }
    scope.launch {
      // The widget and the tile show the servers, too.
      combine(database.changes, snapshotFlow { lock.opened to settings.now.widgetAddresses }) { _, (open, addresses) -> open to addresses }.collect { (open, addresses) ->
        if (open) runCatching { hosts.all().let { all -> sessions.known = all.associateBy { it.id }; Outside.publish(this@VitroDeskApp, all, addresses) } }.onFailure { Log.w("VitroDesk", "The servers are not readable", it) }
      }
    }
    // As long as something is open, the service keeps the app running.
    scope.launch {
      snapshotFlow { Open(sessions.tabs.map { it.title }, tunnels.live.map { "${it.host.title}: ${it.tunnel.port}" }, settings.now.background, settings.now.language, fronts) }.distinctUntilChanged().collect { (tabs, forwards, wanted, language) ->
        val texts = speaking(language)
        val titles = tabs + forwards
        if (titles.isEmpty() || !wanted) SessionService.stop(this@VitroDeskApp)
        else SessionService.start(
          this@VitroDeskApp,
          SessionService.Content(
            listOf(R.plurals.service_open to tabs.size, R.plurals.service_tunnels to forwards.size).filter { it.second > 0 }
              .joinToString(", ") { (text, n) -> texts.resources.getQuantityString(text, n, n) },
            titles, texts.getString(R.string.service_close_all), texts.getString(R.string.page_sessions),
          ),
        )
      }
    }
  }
}
