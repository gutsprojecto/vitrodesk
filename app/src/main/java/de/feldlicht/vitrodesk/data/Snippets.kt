package de.feldlicht.vitrodesk.data

import android.content.ContentValues
import android.database.Cursor
import net.zetetic.database.sqlcipher.SQLiteDatabase
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/** A command or a text to keep. [isNote] is only put in, never run. */
data class Snippet(
  val id: Long = 0,
  val syncId: String = "",
  val name: String = "",
  val content: String = "",
  val description: String? = null,
  val folder: String? = null,
  val isNote: Boolean = false,
  val order: Long = 0,
  /** Servers it was run on together, for the next time. */
  val hosts: List<Long> = emptyList(),
) {
  /** What it asks for before it can be sent, by its key: "INPUT_1" to its label. */
  val inputs: Map<String, String?> get() = buildMap {
    for (m in INPUT.findAll(content)) putIfAbsent("INPUT_${m.groupValues[1].ifEmpty { m.groupValues[3] }}", m.groupValues[2].trim().ifEmpty { null })
  }

  /** The text for one server. What was put in is never read again, so it stays as it was typed. */
  fun textFor(host: Host?, values: Map<String, String> = emptyMap()): String = PLACE.replace(content) { m ->
    val g = m.groupValues
    val name = g[1].ifEmpty { g[2] }
    if (name.isNotEmpty()) when (name) {
      "HOST" -> host?.address
      "USER" -> host?.username
      "PORT" -> host?.port?.toString()
      else -> host?.title
    } ?: m.value
    else values["INPUT_${g[3].ifEmpty { g[5] }}"] ?: m.value
  }

  private companion object {
    const val INPUTS = "\\$\\{INPUT_(\\d+)(?::([^}$]+))?\\}|\\\$INPUT_(\\d+)(?![a-zA-Z0-9_])"
    val INPUT = Regex(INPUTS)
    val PLACE = Regex("\\$\\{(HOST|USER|PORT|NAME)\\}|\\$(HOST|USER|PORT|NAME)(?![a-zA-Z0-9_])|$INPUTS")
  }
}

class Snippets(private val db: Database) {
  suspend fun all(): List<Snippet> = db.read { d ->
    d.rows("SELECT * FROM snippets") { it.toSnippet() }.sortedWith(compareBy<Snippet> { it.order }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
  }

  private fun Cursor.toSnippet() = Snippet(
    number("id")!!, text("sync_id").orEmpty(), text("name").orEmpty(), text("content").orEmpty(), text("description"), text("folder")?.ifBlank { null }, flag("is_note"), number("order") ?: 0,
    jsonArray(text("host_filter")).mapNotNull { it.asLong() },
  )

  /** An [Snippet.id] of 0 adds it. */
  suspend fun save(snippet: Snippet) = db.write { d -> put(d, snippet) }

  private fun put(d: SQLiteDatabase, s: Snippet) {
    val folder = s.folder?.trim()?.ifEmpty { null }
    val values = ContentValues().apply {
      put("name", s.name.trim()); put("content", s.content); put("description", s.description?.trim()?.ifEmpty { null }); put("folder", folder)
      put("is_note", if (s.isNote) 1 else 0); put("`order`", s.order); put("updated_at", Hosts.now())
      put("host_filter", if (s.hosts.isEmpty()) null else JsonArray(s.hosts.map(::JsonPrimitive)).toString())
    }
    if (s.id > 0) d.update("snippets", SQLiteDatabase.CONFLICT_ABORT, values, "id = ?", arrayOf(s.id.toString()))
    else { values.put("sync_id", UUID.randomUUID().toString()); d.insertOrThrow("snippets", null, values) }
    // The old app shows folders from a list of their own.
    if (folder != null && d.rows("SELECT id FROM snippet_folders WHERE name = ?", folder) { it.number("id") }.isEmpty()) {
      d.execSQL("INSERT INTO snippet_folders (sync_id, name) VALUES (?, ?)", arrayOf<Any?>(UUID.randomUUID().toString(), folder))
    }
  }

  suspend fun remove(id: Long) = db.write { d -> d.delete("snippets", "id = ?", arrayOf(id.toString())) }

  /** The form Termix reads, too. */
  suspend fun export(): String = all().let { list ->
    buildJsonObject {
      put("snippets", buildJsonArray { for (s in list) add(buildJsonObject {
        put("name", s.name); put("content", s.content); put("description", s.description); put("folder", s.folder); put("order", s.order); put("hostFilter", JsonNull); put("isNote", s.isNote)
      }) })
      put("folders", buildJsonArray { for (f in list.mapNotNull { it.folder }.distinct()) add(buildJsonObject { put("name", f) }) })
    }.toString()
  }

  /** Adds what is not there yet and says how many that were. Null when the file holds no snippets. */
  suspend fun import(text: String): Int? {
    val found = read(text) ?: return null
    return db.write { d ->
      val known = d.rows("SELECT name, folder FROM snippets") { it.text("name") to it.text("folder")?.ifBlank { null } }.toMutableSet()
      found.count { s -> known.add(s.name to s.folder).also { if (it) put(d, s) } }
    }
  }

  companion object {
    internal fun read(text: String): List<Snippet>? {
      val list = jsonArray(text).ifEmpty { null } ?: jsonObject(text)["snippets"] as? JsonArray ?: return null
      return list.filterIsInstance<JsonObject>().mapNotNull { o ->
        val name = o["name"].asText()?.trim()?.ifEmpty { null } ?: return@mapNotNull null
        val content = o["content"].asText()?.trim()?.ifEmpty { null } ?: return@mapNotNull null
        Snippet(name = name, content = content, description = o["description"].asText(), folder = o["folder"].asText()?.trim()?.ifEmpty { null }, isNote = o["isNote"].asFlag(), order = o["order"].asLong() ?: 0)
      }
    }
  }
}

/** The commands that were run, by server. */
class History(private val db: Database) {
  suspend fun of(host: Host): List<String> = if (host.id <= 0) emptyList() else
    db.read { d -> d.rows("SELECT command FROM command_history WHERE host_sync_id = ? ORDER BY used_at DESC, id DESC LIMIT $LIMIT", host.syncId) { it.text("command").orEmpty() } }

  suspend fun add(host: Host, command: String) {
    if (host.id <= 0) return
    db.write(quiet = true) { d ->
      val now = java.time.Instant.now().toString()
      d.execSQL("INSERT INTO command_history (host_sync_id, command, used_at) VALUES (?, ?, ?) ON CONFLICT(host_sync_id, command) DO UPDATE SET used_at = excluded.used_at", arrayOf<Any?>(host.syncId, command.trim(), now))
      d.execSQL("DELETE FROM command_history WHERE host_sync_id = ?1 AND id NOT IN (SELECT id FROM command_history WHERE host_sync_id = ?1 ORDER BY used_at DESC, id DESC LIMIT $LIMIT)", arrayOf<Any?>(host.syncId))
    }
  }

  suspend fun remove(host: Host, command: String) = db.write(quiet = true) { d -> d.execSQL("DELETE FROM command_history WHERE host_sync_id = ? AND command = ?", arrayOf<Any?>(host.syncId, command)) }
  suspend fun clear() = db.write(quiet = true) { d -> d.execSQL("DELETE FROM command_history") }

  private companion object { const val LIMIT = 500 }
}
