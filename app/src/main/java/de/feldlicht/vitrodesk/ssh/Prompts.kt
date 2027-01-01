package de.feldlicht.vitrodesk.ssh

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** A question a login waits on. Nothing goes on until it is answered. */
sealed interface Prompt {
  val host: String

  data class NewKey(
    override val host: String,
    val keyType: String,
    val fingerprint: String,
    /** What was trusted before, when it is another one now. */
    val old: String?,
  ) : Prompt

  data class Questions(
    override val host: String,
    val title: String,
    val text: String,
    val fields: List<Field>,
  ) : Prompt

  data class Field(val label: String, val shown: Boolean)
}

/** Questions of all logins, one at a time on screen. */
class Prompts {
  class Waiting(val prompt: Prompt, internal val answer: CompletableDeferred<List<String>?>) {
    /** Null says no. A key is trusted with an empty list. */
    fun reply(values: List<String>?) { answer.complete(values) }
  }

  private val _waiting = MutableStateFlow<List<Waiting>>(emptyList())
  val waiting: StateFlow<List<Waiting>> = _waiting

  suspend fun ask(prompt: Prompt): List<String>? {
    val entry = Waiting(prompt, CompletableDeferred())
    _waiting.update { it + entry }
    try {
      return withTimeoutOrNull(TIMEOUT_MS) { entry.answer.await() }
    } finally {
      _waiting.update { it - entry }
    }
  }

  private companion object {
    const val TIMEOUT_MS = 5 * 60 * 1000L
  }
}
