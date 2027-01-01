package de.feldlicht.vitrodesk

import de.feldlicht.vitrodesk.files.copyName
import de.feldlicht.vitrodesk.files.crumbs
import de.feldlicht.vitrodesk.files.joinRemote
import de.feldlicht.vitrodesk.files.normalizeRemote
import de.feldlicht.vitrodesk.files.readable
import de.feldlicht.vitrodesk.files.remoteName
import de.feldlicht.vitrodesk.files.remoteParent
import de.feldlicht.vitrodesk.files.shellQuote
import de.feldlicht.vitrodesk.files.validName
import de.feldlicht.vitrodesk.screens.modeText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PathsTest {
  @Test fun joins() {
    assertEquals("/a", joinRemote("/", "a"))
    assertEquals("/a/b", joinRemote("/a/", "/b"))
  }

  @Test fun parentAndName() {
    assertEquals("/", remoteParent("/a"))
    assertEquals("/", remoteParent("/"))
    assertEquals("/a", remoteParent("/a/b/"))
    assertEquals("b", remoteName("/a/b/"))
    assertEquals("/", remoteName("/"))
  }

  @Test fun quotesForTheShell() = assertEquals("'it'\\''s; rm'", shellQuote("it's; rm"))
  // A lone backslash before a quote would open it again in fish.
  @Test fun quotesBackslashesForFish() = assertEquals("""'x'\\''\''; cmd #'""", shellQuote("""x\'; cmd #"""))

  @Test fun copiesKeepTheirEnding() {
    assertEquals("a_copy_5.txt", copyName("a.txt", 5))
    assertEquals(".bashrc_copy_5", copyName(".bashrc", 5))
  }

  @Test fun resolvesDots() = assertEquals("/b", normalizeRemote("/a/.././b/../../b"))

  @Test fun crumbsLeadSomewhere() = assertEquals(listOf("/" to "/", "a" to "/a", "b" to "/a/b"), crumbs("/a/b"))

  @Test fun namesStayInTheirFolder() {
    assertTrue(validName("a b.txt"))
    for (bad in listOf("", " ", ".", "..", "a/b", "a\u0000")) assertFalse(bad, validName(bad))
  }

  @Test fun onlyRealTextIsEdited() {
    assertEquals("ä\r\n", readable("ä\r\n".toByteArray()))
    assertNull(readable(byteArrayOf(1, 0, 2)))
    assertNull(readable(byteArrayOf(0xe4.toByte())))
  }

  @Test fun modes() = assertEquals("rwxr-x---", modeText(488))
}
