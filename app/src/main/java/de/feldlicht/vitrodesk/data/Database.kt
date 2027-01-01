package de.feldlicht.vitrodesk.data

import android.content.Context
import android.database.Cursor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File
import java.security.SecureRandom

/** The data was written by a newer VitroDesk than this one. */
class DataTooNew : Exception("The data was saved by a newer VitroDesk")

/** App Lock holds the key; it has to be opened first. */
class DataLocked : Exception("App Lock holds the key of the data")

/**
 * The one encrypted database: hosts, logins, snippets and history.
 */
class Database(private val context: Context, private val secrets: SecretStore) {
  private val lock = Any()
  private var opened: SQLiteDatabase? = null
  /** The key, as long as [AppLock] is on and was opened. It is only here then. */
  @Volatile internal var unlocked: String? = null
  private val _changes = MutableStateFlow(0)

  /** Counts up with every write, for lists that follow the data. */
  val changes: StateFlow<Int> = _changes

  suspend fun <T> read(block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) { block(open()) }

  /** A [quiet] write is not one that lists of servers have to follow. */
  suspend fun <T> write(quiet: Boolean = false, block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
    val db = open()
    db.beginTransaction()
    try {
      block(db).also { db.setTransactionSuccessful() }
    } finally {
      db.endTransaction()
      if (!quiet) _changes.update { it + 1 }
    }
  }

  private fun open(): SQLiteDatabase = synchronized(lock) {
    opened ?: openFile().also { opened = it }
  }

  private fun openFile(): SQLiteDatabase {
    System.loadLibrary("sqlcipher")
    val file = File(context.filesDir, "SQLite/$FILE")
    val key = key(file)
    file.parentFile?.mkdirs()
    // The raw key form, so SQLCipher skips its own key derivation.
    val db = SQLiteDatabase.openOrCreateDatabase(file, "x'$key'", null, null)
    try {
      db.enableWriteAheadLogging()
      // What was saved is on the disk, also when the device goes off right after.
      db.rawQuery("PRAGMA synchronous = FULL").use { it.moveToFirst() }
      db.setForeignKeyConstraintsEnabled(true)
      migrate(db)
    } catch (e: Exception) {
      db.close()
      throw e
    }
    return db
  }

  /** The key the data is open with. Opens it first when nothing did so far. */
  internal fun keyInUse(): String {
    open()
    return unlocked ?: secrets.get(KEY) ?: throw DataLocked()
  }

  /** Only a missing file may get a new key: a new one for old data would lock it away for good. */
  private fun key(file: File): String {
    // Sealed is locked, even when a plain key was left behind.
    if (secrets.has(AppLock.PIN)) return unlocked ?: throw DataLocked()
    secrets.get(KEY)?.takeIf { KEY_FORM.matches(it) }?.let { return it }
    if (file.exists()) throw DataLocked()
    val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
    return bytes.joinToString("") { "%02x".format(it) }.also { secrets.set(KEY, it) }
  }

  private fun migrate(db: SQLiteDatabase) {
    val steps = context.assets.list("db").orEmpty().sorted()
    if (db.version > steps.size) throw DataTooNew()
    for ((index, step) in steps.withIndex().drop(db.version)) {
      val sql = context.assets.open("db/$step").bufferedReader().use { it.readText() }
      db.beginTransaction()
      try {
        // No statement of these files holds a semicolon of its own.
        sql.split(';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { db.execSQL(it) }
        db.version = index + 1
        db.setTransactionSuccessful()
      } finally {
        db.endTransaction()
      }
    }
  }

  internal companion object {
    private const val FILE = "termix-local.db"
    const val KEY = "db.key.local"
    private val KEY_FORM = Regex("[0-9a-f]{64}")
  }
}

fun <T> SQLiteDatabase.rows(sql: String, vararg args: Any?, map: (Cursor) -> T): List<T> =
  rawQuery(sql, *args).use { c -> buildList { while (c.moveToNext()) add(map(c)) } }

fun Cursor.text(name: String): String? = getColumnIndexOrThrow(name).let { if (isNull(it)) null else getString(it) }
fun Cursor.number(name: String): Long? = getColumnIndexOrThrow(name).let { if (isNull(it)) null else getLong(it) }
fun Cursor.flag(name: String): Boolean = number(name) == 1L
