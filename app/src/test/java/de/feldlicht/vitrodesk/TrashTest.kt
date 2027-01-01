package de.feldlicht.vitrodesk

import de.feldlicht.vitrodesk.files.trashNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TrashTest {
  private val id = "41292d91-fbaf-4145-9072-67ccbfd8eb2c"
  private val root = "/home/pw/.termix-trash"
  private fun note(from: String = "/home/pw/Test A", at: String = "$root/files/$id") =
    """{"id":"$id","name":"Test A","originalPath":"$from","trashPath":"$at","isDirectory":true,"deletedAt":"2026-12-29T11:39:16.223212Z","size":4096}"""

  @Test fun readsANote() {
    val item = trashNote(note(), id, root)
    assertEquals("/home/pw/Test A", item.originalPath)
    assertEquals(true, item.isFolder)
  }

  @Test fun pathsThatDoNotFitAreRefused() {
    for (bad in listOf(note(from = "/"), note(from = "$root/files/x"), note(from = "/home/pw/a/../.termix-trash"), note(at = "/etc/passwd"), "{}", "[]", "{oops", note().replace("2026-", "x")))
      assertThrows(IllegalArgumentException::class.java) { trashNote(bad, id, root) }
  }
}
