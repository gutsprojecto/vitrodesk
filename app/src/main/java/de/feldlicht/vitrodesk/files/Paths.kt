package de.feldlicht.vitrodesk.files

/** Joins remote path parts with single slashes. */
fun joinRemote(dir: String, name: String): String =
  if (dir.isEmpty() || dir == "/") "/" + name.trimStart('/') else dir.trimEnd('/') + "/" + name.trimStart('/')

fun remoteParent(path: String): String = path.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }

fun remoteName(path: String): String = path.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }

/** Quotes a value for a POSIX shell, and for fish, where a backslash counts inside of quotes too. */
fun shellQuote(value: String): String = "'" + value.replace(Regex("[\\\\']")) { "'\\${it.value}'" } + "'"

/** A name that is not taken, for a copy next to the original. */
fun copyName(name: String, now: Long = System.currentTimeMillis()): String {
  val dot = name.lastIndexOf('.')
  return if (dot <= 0) "${name}_copy_$now" else "${name.take(dot)}_copy_$now${name.drop(dot)}"
}

/** Resolves "." and ".." without asking the server. */
fun normalizeRemote(path: String): String {
  val parts = ArrayList<String>()
  for (part in path.split('/')) when (part) {
    "", "." -> {}
    ".." -> parts.removeLastOrNull()
    else -> parts += part
  }
  return "/" + parts.joinToString("/")
}

/** The parts of an absolute path from the root: what is shown, and where it leads. */
fun crumbs(path: String): List<Pair<String, String>> = buildList {
  add("/" to "/")
  var at = ""
  for (part in path.split('/').filter { it.isNotEmpty() }) {
    at += "/$part"
    add(part to at)
  }
}

/** A name typed for a new file or folder. */
fun validName(name: String) = name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\u0000' !in name
