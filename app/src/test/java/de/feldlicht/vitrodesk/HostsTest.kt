package de.feldlicht.vitrodesk

import de.feldlicht.vitrodesk.data.HostDefaults
import de.feldlicht.vitrodesk.data.HostDraft
import de.feldlicht.vitrodesk.data.Target
import de.feldlicht.vitrodesk.data.folderPath
import de.feldlicht.vitrodesk.data.jsonObject
import de.feldlicht.vitrodesk.data.movedFolder
import de.feldlicht.vitrodesk.ssh.loginFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostsTest {
  @Test fun readsWhatIsTyped() {
    assertEquals(Target(null, "box", null), Target.parse(" box "))
    assertEquals(Target("me", "10.0.0.1", 2222), Target.parse("ssh://me@10.0.0.1:2222/"))
    assertEquals(Target("me", "::1", 22), Target.parse("me@[::1]:22"))
    assertEquals(Target(null, "fe80::1", null), Target.parse("fe80::1"))
    for (bad in listOf("", "a b", "@box", "box:0", "box:70000", "me@", "-box", "box:99999999999")) assertNull(bad, Target.parse(bad))
  }

  @Test fun foldersMoveWithAllBelow() {
    assertEquals("new", movedFolder("old", "old", "new"))
    assertEquals("new / a", movedFolder("old / a", "old", "new"))
    assertEquals("a", movedFolder("old / a", "old", ""))
    assertNull(movedFolder("older", "old", "new"))
    assertEquals(listOf("a", "a / b"), folderPath("a / b"))
    assertEquals(emptyList<String>(), folderPath(""))
  }

  @Test fun theNearestDefaultWins() =
    assertEquals(HostDefaults("me", 2222, 3), HostDefaults(username = "me").orElse(HostDefaults("root", 2222, 3)))

  @Test fun theFormGivesBackWhatItGot() {
    val draft = HostDraft(
      name = "n", address = "h", port = 2200, username = "u", password = "p", jumps = listOf(4, 2), oldAlgorithms = true, keepalive = 15,
      environment = "A=1\nB=x=y\n=no", knock = "7000, 8000/UDP", proxyAddress = "proxy", proxyUser = "pu", proxyPassword = "pp",
    )
    val host = draft.toHost(null)
    assertTrue(host.id < 0)
    val config = loginFor(host, null).config
    assertEquals(2200.toUShort(), config.port)
    assertEquals("p", config.password)
    assertTrue(config.allowLegacyAlgorithms)
    assertEquals(15u, config.keepaliveIntervalSecs)
    assertEquals(listOf(7000 to false, 8000 to true), config.portKnock.map { it.port.toInt() to it.udp })
    assertEquals("proxy", config.proxies.single().host)
    assertEquals(listOf("A" to "1", "B" to "x=y"), loginFor(host, null).env.map { it.name to it.value })
    val again = HostDraft.of(host)
    assertEquals("A=1\nB=x=y", again.environment)
    assertEquals("7000, 8000/udp", again.knock)
    assertEquals(listOf(4L, 2L), again.jumps)
    assertEquals("proxy", again.proxyAddress)
  }

  @Test fun optionsTheFormDoesNotKnowStay() {
    val known = HostDraft(address = "h").toHost(null).copy(options = jsonObject("""{"agentForwarding":true,"keepaliveInterval":60}"""))
    val options = HostDraft.of(known).copy(keepalive = 10).toHost(known).options
    assertEquals("true", options["agentForwarding"].toString())
    assertEquals("10", options["keepaliveInterval"].toString())
  }

  @Test fun anEmptyPasswordAsks() = assertEquals("none", HostDraft(address = "h").toHost(null).authType)

  @Test fun knocksAreChecked() {
    assertTrue(HostDraft(knock = "1, 2/udp 3/tcp").knockValid)
    assertFalse(HostDraft(knock = "1, x").knockValid)
    assertFalse(HostDraft(knock = "70000").knockValid)
  }
}
