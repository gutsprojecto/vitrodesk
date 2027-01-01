package de.feldlicht.vitrodesk.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Small secrets, sealed with a key that never leaves the Android Keystore.
 */
class SecretStore(context: Context) {
  private val prefs = context.getSharedPreferences("SecureStore", Context.MODE_PRIVATE)

  /** Null when there is no such secret. Throws when there is one that can't be read. */
  fun get(name: String): String? {
    val raw = prefs.getString(entry(name), null) ?: return null
    val item = JSONObject(raw)
    val scheme = item.optString("scheme")
    if (scheme != "aes") throw GeneralSecurityException("Unknown scheme $scheme for $name")
    val alias = if (item.optBoolean("usesKeystoreSuffix")) ALIAS else OLD_ALIAS
    val key = keyStore().getKey(alias, null) as? SecretKey
      ?: throw GeneralSecurityException("The key for $name is gone")
    val cipher = Cipher.getInstance(CIPHER)
    cipher.init(
      Cipher.DECRYPT_MODE,
      key,
      GCMParameterSpec(item.getInt("tlen"), Base64.decode(item.getString("iv"), Base64.DEFAULT)),
    )
    return String(cipher.doFinal(Base64.decode(item.getString("ct"), Base64.DEFAULT)), Charsets.UTF_8)
  }

  fun set(name: String, value: String) {
    val cipher = Cipher.getInstance(CIPHER)
    cipher.init(Cipher.ENCRYPT_MODE, keyStore().getKey(ALIAS, null) as? SecretKey ?: newKey(ALIAS))
    save(name, cipher, value, finger = false)
  }

  private fun save(name: String, cipher: Cipher, value: String, finger: Boolean) {
    val sealed = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
    val spec = cipher.parameters.getParameterSpec(GCMParameterSpec::class.java)
    val item = JSONObject()
      .put("ct", Base64.encodeToString(sealed, Base64.NO_WRAP))
      .put("iv", Base64.encodeToString(spec.iv, Base64.NO_WRAP))
      .put("tlen", spec.tLen)
      .put("scheme", "aes")
      .put("usesKeystoreSuffix", true)
      .put("keystoreAlias", SERVICE)
      .put("requireAuthentication", finger)
    check(prefs.edit().putString(entry(name), item.toString()).commit()) { "Could not save $name" }
  }

  // Behind a fingerprint: the system lets the cipher work once it has seen the finger.

  /** Null when there is no such secret. */
  fun cipherToRead(name: String): Cipher? {
    val item = JSONObject(prefs.getString(entry(name), null) ?: return null)
    val key = keyStore().getKey(FINGER_ALIAS, null) as? SecretKey ?: throw GeneralSecurityException("The key for $name is gone")
    return Cipher.getInstance(CIPHER).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(item.getInt("tlen"), Base64.decode(item.getString("iv"), Base64.DEFAULT))) }
  }

  fun read(name: String, cipher: Cipher): String =
    String(cipher.doFinal(Base64.decode(JSONObject(prefs.getString(entry(name), null)!!).getString("ct"), Base64.DEFAULT)), Charsets.UTF_8)

  fun cipherToWrite(): Cipher {
    // Always a new key: one that is there may belong to fingers of before.
    keyStore().deleteEntry(FINGER_ALIAS)
    return Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, newKey(FINGER_ALIAS, finger = true)) }
  }

  fun write(name: String, cipher: Cipher, value: String) = save(name, cipher, value, finger = true)

  fun remove(name: String) {
    prefs.edit().remove(entry(name)).commit()
  }

  fun has(name: String) = prefs.contains(entry(name))

  private fun entry(name: String) = "$SERVICE-$name"

  private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

  private fun newKey(alias: String, finger: Boolean = false): SecretKey = KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
    init(
      KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setKeySize(256)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setUserAuthenticationRequired(finger)
        .build(),
    )
    generateKey()
  }

  private companion object {
    const val SERVICE = "key_v1"
    const val CIPHER = "AES/GCM/NoPadding"
    const val OLD_ALIAS = "$CIPHER:$SERVICE"
    const val FINGER_ALIAS = "$OLD_ALIAS:keystoreAuthenticated"
    const val ALIAS = "$OLD_ALIAS:keystoreUnauthenticated"
  }
}
