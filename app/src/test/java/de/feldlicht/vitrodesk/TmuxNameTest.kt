package de.feldlicht.vitrodesk

import de.feldlicht.vitrodesk.ssh.Tmux
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TmuxNameTest {
  @Test
  fun aTabIsCalledLikeItsSession() {
    assertEquals("Website", Tmux.titleOf(Tmux.Attached(false, "Website")))
    assertEquals("work", Tmux.titleOf(Tmux.Attached(true, "4711.work")))
    assertNull(Tmux.titleOf(Tmux.Attached(false, Tmux.newName("My server"))))
    assertNull(Tmux.titleOf(Tmux.Attached(false, Tmux.newName("192.168.1.2"))))
  }

  @Test
  fun aNumberBehindANameIsStillThatName() {
    assertTrue(isNumbered("web", "web"))
    assertTrue(isNumbered("web (2)", "web"))
    assertFalse(isNumbered("web (old)", "web"))
    assertFalse(isNumbered("webs", "web"))
  }
}
