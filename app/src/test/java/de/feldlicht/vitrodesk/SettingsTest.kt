package de.feldlicht.vitrodesk

import de.feldlicht.vitrodesk.data.Choices
import de.feldlicht.vitrodesk.data.KeyAction
import de.feldlicht.vitrodesk.data.Keys
import de.feldlicht.vitrodesk.data.Mode
import de.feldlicht.vitrodesk.data.Settings
import de.feldlicht.vitrodesk.data.Step
import de.feldlicht.vitrodesk.data.moved
import de.feldlicht.vitrodesk.ui.Design
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsTest {
  @Test fun choicesComeBackAsTheyWere() {
    val now = Choices(mode = Mode.LIGHT, design = "catppuccin", accent = "#2da44e", textSize = Step.LARGE, fontSize = 17f, keyRow = false, keys = Keys.standard.copy(tmuxPrefix = "a"))
    assertEquals(now, Settings.JSON.decodeFromString<Choices>(Settings.JSON.encodeToString(now)))
  }

  @Test fun whatIsGoneFallsBack() {
    val now = Settings.JSON.decodeFromString<Choices>("""{"mode":"DUSK","gone":1,"fontSize":15.0}""")
    assertEquals(Choices(fontSize = 15f), now)
    assertEquals(Design.VITRODESK, Design.of("cobalt2"))
  }

  @Test fun everyDesignHasItsColors() {
    val apps = Json.parseToJsonElement(File("src/main/assets/themes/app.json").readText()).jsonObject
    val terminals = Json.parseToJsonElement(File("src/main/assets/themes/terminal.json").readText()).jsonObject
    assertEquals(apps.keys, Design.entries.flatMap { listOfNotNull(it.dark, it.light) }.toSet())
    for (design in Design.entries) assertTrue(design.id, apps[design.dark]!!.jsonObject["terminal"]!!.toString().trim('"') in terminals)
  }

  @Test fun keysSendTheRightCodes() {
    assertEquals("\u0003", Keys.control("c"))
    assertEquals("\u001b", Keys.control("["))
    assertEquals("\u0002%", Keys.tmux(KeyAction.Tmux(text = "%"), "b"))
    assertEquals("\u0001\u001b[D", Keys.tmux(KeyAction.Tmux(key = "ArrowLeft"), "a"))
    assertEquals(Keys.all.size, Keys.all.map { it.id }.toSet().size)
    assertEquals(listOf(2, 1, 3), listOf(1, 2, 3).moved(0, 1))
    assertEquals(listOf(1, 2), listOf(1, 2).moved(1, 1))
  }
}
