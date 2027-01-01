package de.feldlicht.vitrodesk.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.feldlicht.vitrodesk.R
import de.feldlicht.vitrodesk.ssh.Connector
import de.feldlicht.vitrodesk.ssh.Prompt
import de.feldlicht.vitrodesk.ssh.Prompts
import de.feldlicht.vitrodesk.ui.Button
import de.feldlicht.vitrodesk.ui.Field
import de.feldlicht.vitrodesk.ui.FloatingWindow
import de.feldlicht.vitrodesk.ui.Kind
import de.feldlicht.vitrodesk.ui.Place
import de.feldlicht.vitrodesk.ui.Space
import de.feldlicht.vitrodesk.ui.Type
import de.feldlicht.vitrodesk.ui.WindowButtons
import de.feldlicht.vitrodesk.ui.Words
import de.feldlicht.vitrodesk.ui.look

/** A question of a login. It came by itself, so it stands in the middle, and only a button answers it. */
@Composable
fun PromptWindow(waiting: Prompts.Waiting) = key(waiting) {
  when (val prompt = waiting.prompt) {
    is Prompt.NewKey -> FloatingWindow(
      stringResource(if (prompt.old == null) R.string.key_new else R.string.key_changed), {}, Place.CENTER, 460.dp, closable = false,
    ) {
      Column(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s3)) {
        Words(stringResource(if (prompt.old == null) R.string.key_new_text else R.string.key_changed_text, prompt.host), color = if (prompt.old == null) look.fg else look.error, lines = 6)
        Words("${prompt.keyType}\n${prompt.fingerprint}", size = Type.small, color = look.dim, lines = 4)
        if (prompt.old != null) Words(stringResource(R.string.key_before, prompt.old), size = Type.small, color = look.dim, lines = 3)
      }
      WindowButtons {
        Button(stringResource(R.string.cancel)) { waiting.reply(null) }
        Button(stringResource(R.string.key_trust), kind = if (prompt.old == null) Kind.PRIMARY else Kind.DANGER) { waiting.reply(emptyList()) }
      }
    }
    is Prompt.Questions -> {
      val answers = remember { mutableStateListOf(*Array(prompt.fields.size) { "" }) }
      val send = { waiting.reply(answers.toList()) }
      val title = when (prompt.title) {
        Connector.TITLE_PASSPHRASE, Connector.TITLE_WRONG_PASSPHRASE -> stringResource(R.string.passphrase_title)
        Connector.TITLE_PASSWORD, Connector.TITLE_WRONG_PASSWORD -> stringResource(R.string.login_title)
        else -> prompt.title.ifBlank { stringResource(R.string.login_title) }
      }
      FloatingWindow(title, {}, Place.CENTER, 400.dp, closable = false) {
        Column(Modifier.padding(Space.s4), Arrangement.spacedBy(Space.s2)) {
          Words(prompt.host, color = look.dim)
          if (prompt.title == Connector.TITLE_WRONG_PASSPHRASE) Words(stringResource(R.string.passphrase_wrong), color = look.error)
          if (prompt.title == Connector.TITLE_WRONG_PASSWORD) Words(stringResource(R.string.password_wrong), color = look.error)
          if (prompt.text.isNotBlank()) Words(prompt.text.trim(), lines = 12)
          prompt.fields.forEachIndexed { i, field ->
            Field(
              answers[i], { answers[i] = it }, field.label.trim().ifEmpty { stringResource(if (prompt.title.startsWith(Connector.TITLE_PASSWORD)) R.string.host_password else R.string.passphrase_title) }, Modifier.fillMaxWidth(),
              secret = !field.shown, onDone = if (i == prompt.fields.lastIndex) send else null,
            )
          }
        }
        WindowButtons {
          Button(stringResource(R.string.cancel)) { waiting.reply(null) }
          Button(stringResource(R.string.login_send), kind = Kind.PRIMARY, onClick = send)
        }
      }
    }
  }
}
