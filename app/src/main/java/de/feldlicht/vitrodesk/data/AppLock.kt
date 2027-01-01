package de.feldlicht.vitrodesk.data

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import javax.crypto.Cipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import uniffi.termix_ssh_core.Sealed
import uniffi.termix_ssh_core.SshException
import uniffi.termix_ssh_core.openWith
import uniffi.termix_ssh_core.sealWith

/**
 * The PIN in front of the app. While it is on, the key of the data is nowhere in the clear: it is
 * sealed with the PIN and a secret of this device, and a second time behind a fingerprint.
 *
 * What is connected stays connected while the app is locked. Only the screen is closed then.
 */
class AppLock(private val secrets: SecretStore, private val database: Database, private val delay: () -> Long) {
  var on by mutableStateOf(secrets.has(PIN) || secrets.has(OLD_PIN))
    private set
  var locked by mutableStateOf(on)
    private set
  /** The data has been open since the app started. */
  var opened by mutableStateOf(!on)
    private set
  var finger by mutableStateOf(secrets.has(FINGER))
    private set
  /** After too many wrong PINs, when the next one counts, on the clock that only runs forward. */
  var waitUntil by mutableLongStateOf(fails().second)
    private set
  private var leftAt: Long? = null

  // When it closes

  fun left() {
    if (!on) return
    leftAt = leftAt ?: SystemClock.elapsedRealtime()
    if (delay() == 0L) locked = true
  }

  fun back() {
    leftAt?.let { if (on && SystemClock.elapsedRealtime() - it >= delay()) locked = true }
    leftAt = null
  }

  private fun open(key: String) {
    database.unlocked = key
    // Left there when the app was ended while the lock was being switched on.
    if (secrets.has(PIN)) secrets.remove(Database.KEY)
    opened = true
    locked = false
    leftAt = null
  }

  // PIN

  /** False for a wrong PIN. Throws when the sealed key itself can't be read. */
  suspend fun unlock(pin: String): Boolean = withContext(Dispatchers.Default) { keyFor(pin) }?.also(::open) != null

  suspend fun check(pin: String): Boolean = withContext(Dispatchers.Default) { keyFor(pin) } != null

  private fun keyFor(pin: String): String? {
    if (SystemClock.elapsedRealtime() < waitUntil) return null
    val key = if (secrets.has(PIN)) unseal(secrets.get(PIN)!!, pin)
    // An app from before the sealed key: it only compared the PIN.
    else if (secrets.get(OLD_PIN) == pin) database.keyInUse().also { store(pin, it) } else null
    count(wrong = key == null)
    return key
  }

  /** Switches the lock on, or gives it another PIN. */
  suspend fun setPin(pin: String) = withContext(Dispatchers.Default) {
    val key = database.keyInUse()
    store(pin, key)
    database.unlocked = key
    opened = true
    on = true
    locked = false
  }

  private fun store(pin: String, key: String) {
    val sealed = seal(pin, key)
    // Only what opens again may take the place of the plain key.
    if (unseal(sealed, pin) != key) throw GeneralSecurityException("The sealed key does not open")
    secrets.set(PIN, sealed)
    secrets.remove(Database.KEY)
    secrets.remove(OLD_PIN)
    count(wrong = false)
  }

  /** The one who asks has shown the PIN already. */
  suspend fun switchOff() = withContext(Dispatchers.Default) {
    val key = database.keyInUse()
    secrets.set(Database.KEY, key)
    if (secrets.get(Database.KEY) != key) throw GeneralSecurityException("The key was not kept")
    for (name in listOf(PIN, FINGER, PEPPER, FAILS, OLD_PIN)) secrets.remove(name)
    database.unlocked = null
    waitUntil = 0
    finger = false
    on = false
    locked = false
  }

  private fun words(pin: String, create: Boolean): ByteArray {
    val pepper = secrets.get(PEPPER)?.let { Base64.getDecoder().decode(it) }
      ?: if (create) ByteArray(32).also { SecureRandom().nextBytes(it); secrets.set(PEPPER, Base64.getEncoder().encodeToString(it)) }
      else throw GeneralSecurityException("The secret of this device is gone")
    return passphraseBytes(pin) + 0 + pepper
  }

  private fun seal(pin: String, key: String): String {
    val sealed = sealWith(words(pin, create = true), key.toByteArray(), SCRYPT_N)
    val text = Base64.getEncoder()
    return buildJsonObject {
      put("v", 1); put("salt", text.encodeToString(sealed.salt)); put("nonce", text.encodeToString(sealed.nonce)); put("box", text.encodeToString(sealed.data))
    }.toString()
  }

  private fun unseal(saved: String, pin: String): String? {
    val box = jsonObject(saved)
    fun bytes(name: String) = box[name].asText()?.let { Base64.getDecoder().decode(it) } ?: throw GeneralSecurityException("The sealed key is damaged")
    return try {
      openWith(words(pin, create = false), Sealed(bytes("salt"), bytes("nonce"), bytes("box"), SCRYPT_N, 8u, 1u)).decodeToString()
    } catch (_: SshException.BadPassphrase) {
      null
    }
  }

  // Wrong PINs are counted over a restart, so ending the app gains nothing.

  private fun fails(): Pair<Int, Long> = runCatching { jsonObject(secrets.get(FAILS)) }.getOrDefault(jsonObject(null)).let { f ->
    // That clock starts again with the device, and then the whole wait does, too.
    val fails = f["fails"].asLong()?.toInt() ?: 0
    fails to (f["until"].asLong() ?: 0L).coerceAtMost(SystemClock.elapsedRealtime() + waitAfter(fails))
  }

  private fun count(wrong: Boolean) {
    if (!wrong) { secrets.remove(FAILS); waitUntil = 0; return }
    val fails = fails().first + 1
    waitAfter(fails).let { if (it > 0) waitUntil = SystemClock.elapsedRealtime() + it }
    secrets.set(FAILS, buildJsonObject { put("fails", JsonPrimitive(fails)); put("until", waitUntil) }.toString())
  }

  // Fingerprint. The cipher does nothing before the system has seen the finger.

  fun cipherToOpen(): Cipher? = try {
    secrets.cipherToRead(FINGER)
  } catch (_: GeneralSecurityException) {
    // Another finger was added since: the PIN opens it, and the settings can switch this on again.
    forgetFinger()
    null
  }

  fun openWithFinger(cipher: Cipher) = open(secrets.read(FINGER, cipher))

  fun cipherToKeep(): Cipher = secrets.cipherToWrite()

  fun keepFinger(cipher: Cipher) {
    secrets.write(FINGER, cipher, database.keyInUse())
    finger = true
  }

  fun forgetFinger() { secrets.remove(FINGER); finger = false }

  companion object {
    const val PIN = "vault.pin"
    private const val PEPPER = "vault.pepper"
    private const val FAILS = "vault.fails"
    private const val FINGER = "vault.bio"
    private const val OLD_PIN = "appLockPin"
    private const val TRIES = 5

    /** Nothing for the first tries, then 30 seconds, and twice as long after each further one, up to 15 minutes. */
    internal fun waitAfter(fails: Int): Long = if (fails < TRIES) 0 else (30_000L shl (fails - TRIES).coerceAtMost(5)).coerceAtMost(900_000)

    private val SCRYPT_N = 1u shl 14
    val DELAYS = listOf(0L, 15_000L, 60_000L, 300_000L)
    const val SHORTEST = 4
  }
}

/** The same letters give the same bytes, however the keyboard put them together. */
internal fun passphraseBytes(text: String): ByteArray = Normalizer.normalize(text, Normalizer.Form.NFKC).toByteArray()
