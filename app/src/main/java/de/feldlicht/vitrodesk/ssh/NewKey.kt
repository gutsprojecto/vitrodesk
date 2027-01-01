package de.feldlicht.vitrodesk.ssh

import android.util.Base64
import uniffi.termix_ssh_core.convertKeyToOpenssh
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec

/** Makes private keys. The engine turns the raw ones into the text OpenSSH uses. */
object NewKey {
  /** What stands before the 32 random bytes of an Ed25519 key in PKCS #8 (RFC 8410). */
  private val ED25519 = byteArrayOf(0x30, 0x2e, 0x02, 0x01, 0x00, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x04, 0x22, 0x04, 0x20)

  fun ed25519(): String = openssh(ED25519 + ByteArray(32).also { SecureRandom().nextBytes(it) })

  /** For servers too old for Ed25519. */
  fun ecdsa(): String = openssh(KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().private.encoded)

  private fun openssh(pkcs8: ByteArray): String =
    convertKeyToOpenssh("-----BEGIN PRIVATE KEY-----\n${Base64.encodeToString(pkcs8, Base64.DEFAULT).trim()}\n-----END PRIVATE KEY-----\n", null, null)
}
