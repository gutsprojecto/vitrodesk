package de.feldlicht.vitrodesk

import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.data.HostDraft
import de.feldlicht.vitrodesk.data.Secrets
import de.feldlicht.vitrodesk.data.Snippet
import de.feldlicht.vitrodesk.data.Tunnel
import de.feldlicht.vitrodesk.data.jsonObject
import de.feldlicht.vitrodesk.data.macBytes
import de.feldlicht.vitrodesk.ssh.PasswordLine
import de.feldlicht.vitrodesk.ssh.Tmux
import de.feldlicht.vitrodesk.ssh.TypedLine
import de.feldlicht.vitrodesk.ssh.suggestions
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalPartsTest {
  @Test fun typedLineFollowsTheKeys() {
    val sent = ArrayList<String>()
    val line = TypedLine(sent::add)
    fun type(s: String, hidden: Boolean = false) = line.track(s.toByteArray(), hidden)
    type("lss\u007f -la\u001b[D\r")
    type("wrong\u0003"); type("ok\r")
    type("geheim\r", hidden = true)
    assertEquals(listOf("ls -la", "ok"), sent.map { it.trim() })
    assertEquals("ok", line.last)
  }

  @Test fun suggestionsGoOnWithTheLine() {
    val history = listOf("docker ps", "docker logs x", "ls", "docker ps")
    assertEquals(listOf("docker ps", "docker logs x"), suggestions(history.distinct(), "dock"))
    assertEquals(emptyList<String>(), suggestions(history, "d"))
    assertEquals(emptyList<String>(), suggestions(history, "ls"))
  }

  @Test fun passwordsAreAskedFor() {
    for (l in listOf("[sudo] password for pi: ", "[sudo] Passwort für pi:", "Password:", "root@x's password: ", "[sudo] password for pi: ***")) assertTrue(l, PasswordLine.asks(l))
    for (l in listOf("pi@host:~$ ", "password: changed for user", "")) assertFalse(l, PasswordLine.asks(l))
    assertTrue(PasswordLine.isSudo("[sudo] password for pi:", ""))
    assertTrue(PasswordLine.isSudo("Password:", "sudo ls"))
    assertFalse(PasswordLine.isSudo("Password:", "su"))
    assertFalse(PasswordLine.isSudo("root@x's password:", "ssh x"))
    // Nothing of these is remembered, and no saved password is offered.
    for (l in listOf("Enter passphrase for key '/home/pi/.ssh/id_ed25519': ", "Enter PIN for 'token': ", "Verification code: ")) { assertTrue(l, PasswordLine.hides(l)); assertFalse(l, PasswordLine.asks(l)) }
    for (l in listOf("pi@host:~$ ", "~/spinner: ", "pi@tokens:~$ ")) assertFalse(l, PasswordLine.hides(l))
  }

  @Test fun secretsStayOut() {
    assertTrue(Secrets.mayKeep("ls -la"))
    for (l in listOf("mysql -psecret123", "export TOKEN=abcdef123456", "curl -u me:pass123 http://x")) assertFalse(l, Secrets.mayKeep(l))
  }

  @Test fun tmuxIsRead() {
    val s = Tmux.sessions("main|~|3|~|1|~|1700000000\n\nx y|~|1|~|0|~|5\n")
    assertEquals(listOf("main", "x y"), s.map { it.name })
    assertEquals(1, s[0].attached)
    assertEquals(listOf("vim"), Tmux.windows("main|~|0|~|vim|~|1").map { it.name })
    assertEquals(listOf("12.a" to false, "13.b" to true), Tmux.screens("There are screens on:\n\t12.a\t(01/01/26)\t(Detached)\n\t13.b\t(Attached)\n2 Sockets"))
    assertTrue(Tmux.attach(Tmux.Attached(false, "it's"), false).contains("'=it'\\''s'"))
    assertTrue(Tmux.tells("vitrodesk:sync\nmain|~|3|~|1|~|1700000000\n"))
    assertFalse(Tmux.tells("main|~|3|~|1|~|1700000000\n"))
    assertEquals(1, Tmux.sessions("vitrodesk:sync\nmain|~|3|~|1|~|1700000000\n").size)
    assertTrue(" tmux attach-session " in Tmux.attach(Tmux.Attached(false, "a"), false))
    assertTrue(" tmux -T sync new-session " in Tmux.attach(Tmux.Attached(false, "a"), true, tells = true))
    assertTrue(Tmux.LIST.startsWith("PATH=/opt") && "\"\$PATH\"" in Tmux.LIST)
    assertTrue(Regex("vitrodesk-Mein[a-zA-Z0-9]*-[0-9a-z]{4}").matches(Tmux.newName("Mein Server!")))
  }

  @Test fun snippetsAreFilledOnce() {
    val h = HostDraft(name = "Web", address = "10.0.0.1", username = "pi").toHost(null)
    val s = Snippet(content = "ssh \$USER@\${HOST} \$HOSTNAME \${INPUT_1:Wohin}")
    assertEquals(mapOf("INPUT_1" to "Wohin"), s.inputs)
    assertEquals("ssh pi@10.0.0.1 \$HOSTNAME \$USER", s.textFor(h, mapOf("INPUT_1" to "\$USER")))
  }

  @Test fun waysInAreKept() {
    val before = host("""{"tunnels":{"enableTunnel":true,"x":1},"remote-desktop":{"enableVnc":true,"vncPort":5901,"other":2}}""", """{"vnc":{"username":"u","password":"p","fields":{"a":1}},"rdp":{"password":"r"}}""")
    assertEquals(listOf("vnc"), before.more)
    assertEquals(5901, before.portFor("vnc"))
    val draft = HostDraft.of(before)
    assertTrue(draft.vnc.on && draft.vnc.user == "u" && draft.ssh)
    val after = draft.copy(mac = "aa:bb:cc:dd:ee:ff").toHost(before)
    assertEquals("p", after.loginFor("vnc").second)
    assertEquals("r", after.loginFor("rdp").second)
    assertEquals("aa:bb:cc:dd:ee:ff", after.mac)
    assertTrue("x" in after.plugin("tunnels") && "other" in after.plugin("remote-desktop"))
    assertEquals("vnc", draft.copy(ssh = false).toHost(before).kind)
  }

  @Test fun tunnelsKeepWhatIsNotShown() {
    val t = Tunnel.of(jsonObject("""{"mode":"remote","sourcePort":3000,"endpointPort":80,"endpointHost":"z","maxRetries":9}"""))!!
    assertEquals(Tunnel.Mode.REMOTE, t.mode)
    val json = t.copy(port = 3001).json()
    assertEquals("9", json["maxRetries"].toString())
    assertEquals("\"z\"", json["endpointHost"].toString())
    assertEquals(3001, Tunnel.of(json)!!.port)
  }

  @Test fun macAddresses() {
    assertArrayEquals(byteArrayOf(-86, -69, -52, 0, 1, 2), macBytes("aa:BB-cc.00 0102"))
    assertNull(macBytes("aa:bb")); assertNull(macBytes("zz:bb:cc:dd:ee:ff"))
  }

  @Test fun tabsMove() {
    data class T(val id: String, val host: Int, val files: Boolean = false)
    val a = T("a", 1); val b = T("b", 1); val f = T("f", 1, true); val c = T("c", 2); val d = T("d", 3)
    val all = listOf(a, b, f, c, d)
    fun move(t: T, by: Int) = movedTab(all, t, by, { x, y -> x.host == y.host }) { it.files }?.joinToString("") { it.id }
    assertEquals("bafcd", move(a, 1))
    assertNull(move(a, -1))
    assertEquals("cabfd", move(b, 1))
    assertEquals("cabfd", move(c, -1))
    assertEquals("abfdc", move(c, 1))
    assertNull(move(d, 1))
    // One that was closed while its menu is still there.
    val gone = T("x", 1)
    assertNull(move(gone, 1)); assertNull(move(gone, -1))
  }

  private fun host(plugins: String, auth: String): Host = HostDraft(address = "x", username = "u").toHost(null).copy(plugins = jsonObject(plugins), protocolAuth = jsonObject(auth))
}
