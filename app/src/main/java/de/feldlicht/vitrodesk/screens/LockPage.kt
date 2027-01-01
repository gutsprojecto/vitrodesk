package de.feldlicht.vitrodesk.screens

import android.app.Activity
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.annotation.RequiresApi
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.data.AppLock
import de.feldlicht.vitrodesk.ui.Backdrop
import de.feldlicht.vitrodesk.ui.Button
import de.feldlicht.vitrodesk.ui.Field
import de.feldlicht.vitrodesk.ui.FirstField
import de.feldlicht.vitrodesk.ui.Glyph
import de.feldlicht.vitrodesk.ui.Icons
import de.feldlicht.vitrodesk.ui.Kind
import de.feldlicht.vitrodesk.ui.LocalFirstField
import de.feldlicht.vitrodesk.ui.Size
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.Type
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.look
import de.feldlicht.vitrodesk.ui.panel
import javax.crypto.Cipher
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/** Lies over all of the app until the PIN is right. What was open stays below as it was. */
@Composable
fun LockPage(lock: AppLock) {
  val activity = LocalContext.current.findActivity()!!
  val scope = rememberCoroutineScope()
  val first = remember { FirstField() }
  var pin by remember { mutableStateOf("") }
  var wrong by remember { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<Throwable?>(null) }
  val wait = secondsLeft(lock)
  val title = stringResource(R.string.lock_open)
  val usePin = stringResource(R.string.lock_use_pin)
  fun open() {
    if (busy || pin.isEmpty() || wait > 0) return
    busy = true
    scope.launch {
      try { wrong = !lock.unlock(pin) } catch (e: Exception) { error = e }
      pin = ""
      busy = false
    }
  }
  fun touch() {
    scope.launch {
      try { lock.cipherToOpen()?.let { askFinger(activity, title, usePin, it) }?.let(lock::openWithFinger) } catch (e: Exception) { error = e }
    }
  }
  val finger = lock.finger && canUseFinger(activity)
  // Android gives the focus back to what had it when the window returns: the PIN comes after that.
  val seen = LocalWindowInfo.current.isWindowFocused
  LaunchedEffect(seen) {
    if (!seen) return@LaunchedEffect
    withFrameNanos { }
    first.field?.requestFocus()
  }
  LaunchedEffect(Unit) { if (finger) touch() }
  BackHandler { activity.moveTaskToBack(true) }
  Box(
    Modifier.fillMaxSize().focusProperties { onExit = { cancelFocusChange() } }.focusGroup()
      // No press gets through to what lies below.
      .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Final).changes.forEach { it.consume() } } },
  ) {
    Backdrop {
      Box(Modifier.fillMaxSize().safeDrawingPadding(), Alignment.Center) {
        Column(Modifier.widthIn(max = 320.dp).fillMaxWidth().panel(Size.card).padding(Space.s4), Arrangement.spacedBy(Space.s3)) {
          Row(horizontalArrangement = Arrangement.spacedBy(Space.s3), verticalAlignment = Alignment.CenterVertically) {
            Glyph(Icons.Lock, color = look.accent)
            Words("VitroDesk", size = Type.medium, strong = true)
          }
          CompositionLocalProvider(LocalFirstField provides first) {
            Field(pin, { pin = it }, stringResource(R.string.lock_pin), Modifier.fillMaxWidth(), secret = true, numbers = true, onDone = ::open)
          }
          when {
            error != null -> Words(explain(error!!), color = look.error, lines = 6)
            wait > 0 -> Words(stringResource(R.string.lock_wait, wait), color = look.error, lines = 3)
            wrong -> Words(stringResource(R.string.lock_wrong), color = look.error)
          }
          Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.s2, Alignment.End)) {
            if (finger) Button(stringResource(R.string.lock_finger)) { touch() }
            Button(stringResource(R.string.lock_unlock), kind = Kind.PRIMARY, enabled = pin.isNotEmpty() && !busy && wait == 0L, onClick = ::open)
          }
        }
      }
    }
  }
}

/** Seconds until another PIN counts. */
@Composable
internal fun secondsLeft(lock: AppLock): Long {
  fun left() = (lock.waitUntil - android.os.SystemClock.elapsedRealtime() + 999).coerceAtLeast(0) / 1000
  var now by remember { mutableLongStateOf(left()) }
  LaunchedEffect(lock.waitUntil) { do { now = left(); delay(500) } while (now > 0) }
  return now
}

internal fun canUseFinger(context: Context): Boolean =
  Build.VERSION.SDK_INT >= 30 && context.getSystemService(BiometricManager::class.java)?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

/** Shows the window of the system. Gives the cipher back once it may be used, or null. */
@RequiresApi(30)
internal suspend fun askFinger(activity: Activity, title: String, other: String, cipher: Cipher): Cipher? = suspendCancellableCoroutine { answer ->
  val stop = CancellationSignal()
  answer.invokeOnCancellation { stop.cancel() }
  fun reply(cipher: Cipher?) { if (answer.isActive) answer.resume(cipher) }
  BiometricPrompt.Builder(activity).setTitle(title).setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
    .setNegativeButton(other, activity.mainExecutor) { _, _ -> reply(null) }.build()
    .authenticate(BiometricPrompt.CryptoObject(cipher), stop, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
      override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = reply(result.cryptoObject?.cipher)
      override fun onAuthenticationError(code: Int, text: CharSequence?) = reply(null)
    })
}
