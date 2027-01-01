package de.feldlicht.vitrodesk

import de.feldlicht.vitrodesk.data.AppLock
import de.feldlicht.vitrodesk.data.BadBackup
import de.feldlicht.vitrodesk.data.Backups
import de.feldlicht.vitrodesk.files.Done
import de.feldlicht.vitrodesk.files.Transfer
import de.feldlicht.vitrodesk.data.HostDraft
import de.feldlicht.vitrodesk.data.HostFiles
import de.feldlicht.vitrodesk.data.SessionLink
import de.feldlicht.vitrodesk.data.asText
import de.feldlicht.vitrodesk.data.jsonObject
import de.feldlicht.vitrodesk.data.passphraseBytes
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** What comes in from other apps and files, and what goes out. */
class OutsideTest {
  private fun text(link: String) = SessionLink.parse(link)?.let { "${it.kind} ${it.text}" }

  @Test fun `links say only who and where`() {
    assertEquals("ssh root@10.0.0.5:22", text("ssh://root@10.0.0.5"))
    assertEquals("ssh root@host.lan:2222", text("SSH://root:geheim@host.lan:2222/path?x=1"))
    assertEquals("vnc 10.0.0.5:5901", text("vnc://10.0.0.5:5901"))
    assertEquals("telnet box:23", text("telnet://box"))
    assertEquals("ssh a+b@[fe80::1]:22", text("ssh://a+b@[fe80::1]"))
    assertEquals("ssh me@x:22", text("ssh://me;fingerprint=abc@x"))
  }

  @Test fun `links that are odd are refused`() {
    for (bad in listOf("http://a", "ssh:", "ssh://", "ssh://-oProxyCommand=x@h", "ssh://a%20b@h", "ssh://-h", "ssh://a@b@c", "ssh://h:0", "ssh://h:99999", "ssh://a%0Ab@h", "ssh://h\nx", "ssh://a%zz@h", "rdp://h")) assertNull(bad, SessionLink.parse(bad))
  }

  @Test fun `a link finds the saved server only when all fits`() {
    val host = HostDraft(address = "box.lan", username = "root", port = 2222).toHost(null)
    assertEquals(host, SessionLink.parse("ssh://root@BOX.lan:2222")!!.find(listOf(host)))
    assertEquals(host, SessionLink.parse("ssh://box.lan:2222")!!.find(listOf(host)))
    assertNull(SessionLink.parse("ssh://box.lan")!!.find(listOf(host)))
    assertNull(SessionLink.parse("ssh://eve@box.lan:2222")!!.find(listOf(host)))
    assertNull(SessionLink.parse("vnc://box.lan:2222")!!.find(listOf(host)))
  }

  @Test fun `reads an ssh config`() {
    val file = HostFiles.read(
      """
      # mine
      Host *
        User nobody
      Host web "db one"
        HostName 10.0.0.2
        Port=2200
        Port 1
        User root
        IdentityFile ~/.ssh/id
        ProxyJump jump,me@other:22
      Host jump
      Match host x
        User lost
      """.trimIndent(),
    )!!
    assertEquals(listOf("web", "db one", "jump"), file.rows.map { it["name"].asText() })
    val web = file.rows[0]
    assertEquals("10.0.0.2 2200 root", "${web["ip"].asText()} ${web["port"].asText()} ${web["username"].asText()}")
    assertEquals("[3]", web["jumpHosts"].toString())
    assertEquals("IdentityFile ~/.ssh/id\nProxyJump other", web["notes"].asText())
    assertEquals("jump", file.rows[2]["ip"].asText())
    assertNull(HostFiles.read("just some words"))
  }

  @Test fun `reads a host file and leaves out what is no server`() {
    val file = HostFiles.read("""{"hosts":[{"id":7,"ip":"a","port":22,"username":"u"},{"ip":"b","port":0,"username":"u"},{"ip":"c","port":22},{"ip":"d","port":5900,"connectionType":"vnc"},{"ip":"e","port":22,"authType":"magic","username":"u"}]}""")!!
    assertEquals(listOf("a", "d"), file.rows.map { it["ip"].asText() })
    assertEquals(3, file.refused)
    assertEquals("7", file.rows[0]["exportId"].asText())
    assertNotNull(HostFiles.read("""[{"ip":"a","port":"22","username":"u"}]"""))
    assertNull(HostFiles.read("{}"))
  }

  @Test fun `a file to give away holds no secret`() {
    val host = HostDraft(address = "a", username = "u", password = "geheim1", sudoPassword = "geheim2", environment = "TOKEN=geheim3", proxyAddress = "p", proxyPassword = "geheim4", vnc = HostDraft.Way(true, 5900, "", "geheim5")).toHost(null)
    val shared = HostFiles.row(host, null, secrets = false).toString()
    assertFalse(shared, "geheim" in shared)
    val full = HostFiles.row(host, null, secrets = true).toString()
    for (i in 1..5) assertTrue("geheim$i" in full)
    assertEquals("""{"a":{"port":1},"b":[{}]}""", HostFiles.scrubbed(jsonObject("""{"a":{"apiKey":"x","port":1},"b":[{"token":"y"}]}""")).toString())
  }

  @Test fun `a file without secrets takes none away`() {
    val here = HostDraft(address = "a", username = "u", password = "geheim", sudoPassword = "geheim", proxyAddress = "p", proxyPassword = "geheim", environment = "TOKEN=x", vnc = HostDraft.Way(true, 5900, "", "geheim")).toHost(null)
    val kept = HostFiles.untold(HostFiles.row(here, null, secrets = false), here)
    for (column in listOf("password", "key", "credential_id", "auth_type", "sudo_password", "socks5_password", "protocol_auth")) assertTrue(column, column in kept)
    assertFalse("name" in kept)
    val told = HostFiles.untold(HostFiles.row(here, null, secrets = true), here)
    for (column in listOf("password", "sudo_password", "socks5_password", "protocol_auth")) assertFalse(column, column in told)
    // An ssh config knows nothing of folders, colors and proxies.
    val config = HostFiles.untold(HostFiles.read("Host a\n  User u")!!.rows[0], here)
    for (column in listOf("folder", "color", "password", "use_socks5")) assertTrue(column, column in config)
    assertEquals("""{"a":{"x":1,"y":3},"b":2}""", HostFiles.merged(jsonObject("""{"a":{"x":1,"y":2},"b":2}"""), jsonObject("""{"a":{"y":3}}""")).toString())
  }

  @Test fun `waits longer after each wrong PIN`() = assertEquals(listOf(0L, 0, 30_000, 60_000, 900_000, 900_000), listOf(1, 4, 5, 6, 10, 99).map(AppLock::waitAfter))

  @Test fun `knows a backup from other files`() {
    Backups.check("""{"format":"termix-backup","version":1,"cipher":"xchacha20poly1305","kdf":{"name":"scrypt"}}""")
    Backups.check("""{"format":"vitrodesk-backup","version":1,"cipher":"xchacha20poly1305","kdf":{"name":"scrypt"}}""")
    for (bad in listOf("", "{}", """{"format":"termix-backup","version":2}""", "Host a")) assertThrows(BadBackup::class.java) { Backups.check(bad) }
  }

  @Test fun `values of a backup keep their kind`() {
    assertEquals(listOf<Any?>("5", 5L, 1.5, 1L, null), listOf(JsonPrimitive("5"), JsonPrimitive(5), JsonPrimitive(1.5), JsonPrimitive(true), JsonNull).map(Backups::value))
  }

  @Test fun `the same letters give the same key`() = assertArrayEquals(passphraseBytes("ä"), passphraseBytes("a\u0308"))

  @Test fun `one message for all files that arrived`() {
    val one = Transfer("a.txt", up = true)
    assertEquals("a.txt", Done.of(listOf(one))?.name)
    val both = Done.of(listOf(one, Transfer("b.txt", up = true)))
    assertEquals(null to 2, both?.name to both?.count)
    assertEquals(null, Done.of(emptyList()))
  }
}
