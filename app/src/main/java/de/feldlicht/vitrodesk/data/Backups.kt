package de.feldlicht.vitrodesk.data

import android.database.Cursor
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import net.zetetic.database.sqlcipher.SQLiteDatabase
import uniffi.termix_ssh_core.Sealed
import uniffi.termix_ssh_core.SshException
import uniffi.termix_ssh_core.openWith
import uniffi.termix_ssh_core.sealWith

class BadBackup(val reason: Reason) : Exception(reason.name) {
  enum class Reason { NOT_ONE, NEWER, PASSPHRASE }
}

/** All data in one file that only its passphrase opens. */
class Backups(private val db: Database) {
  suspend fun create(passphrase: String): String {
    val (version, dump) = db.read { d ->
      d.version to JsonObject(tables(d).associateWith { table -> JsonArray(d.rows("SELECT * FROM ${quoted(table)}") { it.row() }) })
    }
    val sealed = withContext(Dispatchers.Default) { sealWith(passphraseBytes(passphrase), dump.toString().toByteArray(), SCRYPT_N) }
    val text = Base64.getEncoder()
    return buildJsonObject {
      put("format", FORMAT)
      put("version", 1)
      put("schemaVersion", version)
      put("createdAt", Instant.now().toString())
      put("kdf", buildJsonObject { put("name", "scrypt"); put("N", sealed.n.toLong()); put("r", sealed.r.toLong()); put("p", sealed.p.toLong()); put("salt", text.encodeToString(sealed.salt)) })
      put("cipher", CIPHER)
      put("nonce", text.encodeToString(sealed.nonce))
      put("data", text.encodeToString(sealed.data))
    }.toString()
  }

  /** What is in a backup, by table. Throws [BadBackup]. */
  suspend fun open(text: String, passphrase: String): JsonObject {
    val file = check(text)
    if ((file["schemaVersion"].asLong() ?: 0) > db.read { it.version }) throw BadBackup(BadBackup.Reason.NEWER)
    val kdf = file["kdf"] as? JsonObject ?: throw BadBackup(BadBackup.Reason.NOT_ONE)
    return withContext(Dispatchers.Default) {
      try {
        fun bytes(value: JsonElement?) = Base64.getDecoder().decode(value.asText().orEmpty())
        fun number(name: String) = kdf[name].asLong()!!.toUInt()
        val plain = openWith(passphraseBytes(passphrase), Sealed(bytes(kdf["salt"]), bytes(file["nonce"]), bytes(file["data"]), number("N"), number("r"), number("p")))
        jsonObject(plain.decodeToString()).also { if (it.isEmpty()) throw BadBackup(BadBackup.Reason.NOT_ONE) }
      } catch (_: SshException.BadPassphrase) {
        throw BadBackup(BadBackup.Reason.PASSPHRASE)
      } catch (e: BadBackup) {
        throw e
      } catch (_: Exception) {
        throw BadBackup(BadBackup.Reason.NOT_ONE)
      }
    }
  }

  /** Puts the backup in the place of all that is there: everything or, when something fails, nothing. */
  suspend fun restore(dump: JsonObject) = db.write { d ->
    clear(d)
    for (table in tables(d)) {
      val columns = d.rows("PRAGMA table_info(${quoted(table)})") { it.text("name")!! }.toSet()
      for (row in (dump[table] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
        val known = row.filterKeys { it in columns }
        if (known.isEmpty()) continue
        d.execSQL("INSERT INTO ${quoted(table)} (${known.keys.joinToString(transform = ::quoted)}) VALUES (${known.keys.joinToString { "?" }})", known.values.map(::value).toTypedArray())
      }
    }
  }

  /** Servers, logins, snippets, history: all of it. */
  suspend fun erase() = db.write { d -> clear(d) }

  private fun clear(d: SQLiteDatabase) {
    // Rows that point at each other are checked at the end, when all are there.
    d.rawQuery("PRAGMA defer_foreign_keys = ON").use { it.moveToFirst() }
    for (table in tables(d)) d.execSQL("DELETE FROM ${quoted(table)}")
  }

  companion object {
    private const val FORMAT = "vitrodesk-backup"
    /** What backups were called before 0.9.2, also those of Termix. They can still be restored. */
    private const val OLD_FORMAT = "termix-backup"
    private const val CIPHER = "xchacha20poly1305"
    private val SCRYPT_N = 1u shl 15
    const val ENDING = "vitrodeskbackup"
    const val SHORTEST = 8

    /** The outside of a backup file. Throws when it is something else. */
    internal fun check(text: String): JsonObject = jsonObject(text).also {
      if (it["format"].asText() !in setOf(FORMAT, OLD_FORMAT) || it["version"].asLong() != 1L || it["cipher"].asText() != CIPHER || (it["kdf"] as? JsonObject)?.get("name").asText() != "scrypt") throw BadBackup(BadBackup.Reason.NOT_ONE)
    }

    private fun quoted(name: String) = "\"" + name.replace("\"", "\"\"") + "\""

    private fun tables(d: SQLiteDatabase): List<String> =
      d.rows("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata'") { it.text("name")!! }

    private fun Cursor.row() = JsonObject(
      (0 until columnCount).associate { i ->
        getColumnName(i) to when (getType(i)) {
          Cursor.FIELD_TYPE_NULL -> JsonNull
          Cursor.FIELD_TYPE_INTEGER -> JsonPrimitive(getLong(i))
          Cursor.FIELD_TYPE_FLOAT -> JsonPrimitive(getDouble(i))
          else -> JsonPrimitive(getString(i))
        }
      },
    )

    internal fun value(e: JsonElement): Any? = (e as? JsonPrimitive)?.let { p ->
      if (p.isString) p.contentOrNull else p.longOrNull ?: p.doubleOrNull ?: p.booleanOrNull?.let { if (it) 1L else 0L }
    }
  }
}
