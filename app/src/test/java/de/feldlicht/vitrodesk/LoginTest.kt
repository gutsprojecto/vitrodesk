package de.feldlicht.vitrodesk

import de.feldlicht.vitrodesk.data.Credential
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.data.jsonArray
import de.feldlicht.vitrodesk.data.jsonObject
import de.feldlicht.vitrodesk.data.parseTags
import de.feldlicht.vitrodesk.ssh.CannotLogin
import de.feldlicht.vitrodesk.ssh.loginFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginTest {
  private val host = Host(
    id = 1, syncId = "s", type = "ssh", name = null, address = "h", port = 22, username = "", folder = null, tags = emptyList(),
    pinned = false, sortOrder = null, authType = "password", password = "secret", key = null, keyPassword = null, credentialId = null,
    overrideCredentialUsername = false, forceKeyboardInteractive = false, sshPort = null, jumpHostIds = emptyList(),
    options = jsonObject(null), proxy = null, knocks = jsonArray(null), hostKey = null, notes = null, plugins = jsonObject(null), protocolAuth = jsonObject(null),
  )
  private val saved = Credential(7, "c", "root", "pw", "KEY", "phrase", null)

  @Test fun aLinkedLoginFillsTheSecrets() {
    val login = loginFor(host.copy(authType = "credential", credentialId = 7), saved)
    assertEquals("root", login.config.username)
    assertEquals("KEY", login.config.privateKey)
    assertEquals("phrase", login.config.passphrase)
    assertEquals("key", login.authType)
  }

  @Test fun theServersOwnNameWins() =
    assertEquals("me", loginFor(host.copy(username = "me", authType = "credential", credentialId = 7), saved).config.username)

  @Test fun aMissingLoginIsSaid() {
    assertThrows(CannotLogin::class.java) { loginFor(host.copy(authType = "credential", password = null, credentialId = 7), null) }
  }

  @Test fun withoutALoginNoSecretIsSent() = assertNull(loginFor(host.copy(authType = "none"), null).config.password)

  @Test fun keepaliveKeepsItsLimits() {
    fun of(json: String) = loginFor(host.copy(options = jsonObject(json)), null).config.keepaliveIntervalSecs
    assertEquals(30u, of("{}"))
    assertEquals(0u, of("""{"keepaliveInterval":0}"""))
    assertEquals(5u, of("""{"keepaliveInterval":"2"}"""))
  }

  @Test fun environmentComesAlong() {
    val env = loginFor(host.copy(options = jsonObject("""{"environmentVariables":[{"key":" A ","value":"1"},{"key":""}]}""")), null).env
    assertEquals(listOf("A" to "1"), env.map { it.name to it.value })
  }

  @Test fun brokenJsonIsEmpty() {
    assertTrue(jsonObject("{oops").isEmpty())
    assertEquals(listOf("a", "b"), parseTags("a, b"))
    assertEquals(listOf("x"), parseTags("""["x"]"""))
  }
}
