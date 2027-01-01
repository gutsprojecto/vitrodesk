package de.feldlicht.vitrodesk

import de.feldlicht.vitrodesk.screens.Viewport
import de.feldlicht.vitrodesk.ssh.KeySyms
import de.feldlicht.vitrodesk.tools.Docker
import de.feldlicht.vitrodesk.tools.Metrics
import de.feldlicht.vitrodesk.tools.Services
import de.feldlicht.vitrodesk.tools.wakePacket
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolsTest {
  @Test fun containers() {
    val sep = "|~|"
    val c = Docker.parse(listOf("ab12", "web", "nginx:1", "running", "Up 2 hours (unhealthy)", "0.0.0.0:80->80/tcp, [::]:80->80/tcp, 443/tcp", "site", "/srv/site", "/srv/site/compose.yml").joinToString(sep) + "\nbroken\n" + listOf("cd", "Alt", "x", "exited", "Exited", "", "", "<no value>", "").joinToString(sep))
    assertEquals(listOf("Alt", "web"), c.map { it.name })
    assertTrue(c[1].unhealthy && c[1].running)
    assertEquals("80→80", c[1].ports)
    assertNull(c[0].project); assertNull(c[0].folder)
    assertEquals("sudo docker compose -p 'site' --project-directory '/srv/site' -f '/srv/site/compose.yml' up -d", Docker.compose(Docker.Found("docker", true), c[1], "up -d"))
  }

  @Test fun units() {
    val u = Services.systemd("ssh.service loaded active running OpenBSD Secure Shell\n● bad.service loaded failed failed Broken thing\ngone.service not-found inactive dead x\n", "ssh.service enabled enabled\nold.service disabled enabled\ngetty@.service enabled enabled\n")
    assertEquals(listOf("bad.service", "old.service", "ssh.service"), u.map { it.name })
    assertTrue(u[0].failed && u[2].running)
    assertEquals("enabled", u[2].enabled); assertEquals("OpenBSD Secure Shell", u[2].description)
    val o = Services.openRc(" sshd   [  started  ]\n crond [ crashed 0 ]\n", " sshd | default\n ntpd |\n")
    assertEquals(listOf("ntpd", "sshd"), o.filter { it.name != "crond" }.map { it.name })
    assertEquals("enabled", o.last().enabled)
  }

  @Test fun samples() {
    fun out(busy: Int, up: String, rx: Int, ticks: Int) =
      "cpu  $busy 0 0 1000 0 0 0 0\ncpu0 1 0 0 1 0 0 0 0\ncpu1 1 0 0 1 0 0 0 0\n@@\nMemTotal: 1000 kB\nMemAvailable: 250 kB\nSwapTotal: 100 kB\nSwapFree: 40 kB\n@@\n0.1 0.2 0.3 1/2 3\n$up 5\n@@\n  lo: 9 0 0 0 0 0 0 0 9\n  eth0: $rx 0 0 0 0 0 0 0 50\nveth1: 99999 0 0 0 0 0 0 0 1\n@@\n7\t$ticks\t100\t55\tmy prog\n@@\n"
    val m = Metrics(null)
    assertNull(m.read(out(1000, "100.0", 0, 10), 0).cpu)
    val s = m.read(out(1100, "102.0", 2048, 60).replace("1000 0 0 0 0", "1100 0 0 0 0"), 1)
    assertEquals(50f, s.cpu!!, .01f); assertEquals(75f, s.mem, .01f); assertEquals(60, s.swapUsedKb)
    assertEquals(1024f, s.down!!, .01f); assertEquals(0f, s.up!!, .01f)
    assertEquals(50f, s.processes.single().cpu, .01f); assertEquals("my prog", s.processes.single().name)
    assertEquals(2, s.cores)
    assertEquals(listOf("/", "/mnt/my disk"), Metrics.disks("/dev/sda1 ext4 100 50 50 50% /\ntmpfs tmpfs 1 1 1 1% /run\n/dev/sdb ext4 200 10 190 5% /mnt/my disk\n").map { it.mount })
  }

  @Test fun wake() {
    val p = wakePacket(byteArrayOf(1, 2, 3, 4, 5, 6))
    assertEquals(102, p.size); assertEquals((-1).toByte(), p[5]); assertEquals(6.toByte(), p[101])
  }

  @Test fun desktopZoomsUnderTheFingers() {
    val v = Viewport(IntSize(1000, 500), IntSize(2000, 500)).kept()
    assertEquals(.5f, v.scale, 0f); assertEquals(0f, v.x, 0f); assertEquals(-250f, v.y, 0f)
    val at = Offset(800f, 250f)
    val z = v.zoomed(3f, at, at)
    assertEquals(v.there(at).x, z.there(at).x, .5f)
    assertEquals(v, z.zoomed(.01f, at, at))
    assertEquals(0f, z.moved(Offset(99999f, 0f)).x, 0f)
  }

  @Test fun keysHaveNames() {
    assertEquals(0xff51, KeySyms.of("DPAD_LEFT", 0)); assertEquals(0xffc1, KeySyms.of("F4", 0)); assertEquals('A'.code, KeySyms.of("A", 'A'.code))
    assertEquals(0x010020ac, KeySyms.of('€'.code)); assertNull(KeySyms.of("UNKNOWN", 0))
  }
}
