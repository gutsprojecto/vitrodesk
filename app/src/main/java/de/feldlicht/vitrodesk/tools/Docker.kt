package de.feldlicht.vitrodesk.tools

import de.feldlicht.vitrodesk.files.shellQuote

data class Container(
  val id: String, val name: String, val image: String, val state: String, val status: String, val ports: String,
  /** The compose project it belongs to, where that lives and what its files are called. */
  val project: String?, val folder: String?, val files: String?,
) {
  val running get() = state == "running"
  val unhealthy get() = "(unhealthy)" in status
}

/** Docker, or podman where that is what there is. */
object Docker {
  /** The program and whether it needs root. */
  data class Found(val program: String, val root: Boolean)
  class Missing : Exception()

  private val ID = Regex("[a-zA-Z0-9][a-zA-Z0-9_.-]*")
  private const val SEP = "|~|"
  private val FORMAT = listOf(".ID", ".Names", ".Image", ".State", ".Status", ".Ports", label("project"), label("project.working_dir"), label("project.config_files")).joinToString(SEP) { "{{$it}}" }
  private fun label(name: String) = ".Label \"com.docker.compose.$name\""

  suspend fun find(remote: Remote): Found {
    val seen = remote.raw("for p in docker podman; do command -v \$p >/dev/null 2>&1 && { e=\$(\$p ps -q 2>&1 >/dev/null) && echo \"\$p ok\" || { echo \"\$p no\"; printf '%s\\n' \"\$e\" >&2; }; exit 0; }; done; echo none")
    val (program, works) = seen.out.trim().split(' ').let { it[0] to (it.getOrNull(1) == "ok") }
    if (program == "none" || program.isEmpty()) throw Missing()
    if (!works && !seen.err.contains("permission denied", ignoreCase = true)) throw ScriptFailed(seen.err.trim())
    return Found(program, root = !works)
  }

  suspend fun list(remote: Remote, found: Found): List<Container> = parse(remote.run("${found.program} ps -a --format ${shellQuote(FORMAT)}", found.root))

  fun parse(text: String): List<Container> = text.lines().map { line -> line.filterNot(Char::isISOControl).split(SEP) }.filter { it.size == 9 && it[0].isNotBlank() }.map { f ->
    val (id, name, image, state, status) = f
    fun part(i: Int) = f[i].trim().takeIf { it.isNotEmpty() && it != "<no value>" }
    Container(id, name.substringBefore(','), image, state.lowercase(), status, ports(f[5]), part(6), part(7), part(8))
  }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

  /** "0.0.0.0:80->80/tcp, [::]:80->80/tcp" says the same twice. */
  internal fun ports(text: String): String = text.split(", ").filter { "->" in it }.map { it.substringBefore("->").substringAfterLast(':') + "→" + it.substringAfter("->").removeSuffix("/tcp") }.distinct().joinToString(", ")

  /** CPU and memory of those that run, by name. */
  suspend fun stats(remote: Remote, found: Found): Map<String, Pair<String, String>> =
    remote.run("${found.program} stats --no-stream --format ${shellQuote("{{.Name}}$SEP{{.CPUPerc}}$SEP{{.MemUsage}}")}", found.root).lines().map { it.split(SEP) }.filter { it.size == 3 }
      .associate { it[0].trim() to (it[1].trim() to it[2].substringBefore(" / ").trim()) }

  suspend fun act(remote: Remote, found: Found, action: String, c: Container) {
    require(ID.matches(c.id) && action in setOf("start", "stop", "restart", "pause", "unpause", "rm -f"))
    remote.run("${found.program} $action ${c.id}", found.root, seconds = 90)
  }

  // These run in a terminal, where they can be read, searched and stopped.

  private fun Found.typed() = if (root) "sudo $program" else program
  fun logs(found: Found, c: Container) = "${found.typed()} logs -f --tail 500 ${shellQuote(c.name)}"
  fun console(found: Found, c: Container) = "${found.typed()} exec -it ${shellQuote(c.name)} sh -c 'command -v bash >/dev/null && exec bash || exec sh'"

  /** compose for a project, with the files it was started from. */
  fun compose(found: Found, c: Container, what: String): String {
    val files = c.files.orEmpty().split(',').filter { it.startsWith("/") }.joinToString("") { " -f ${shellQuote(it)}" }
    return "${found.typed()} compose -p ${shellQuote(c.project.orEmpty())}${if (c.folder != null) " --project-directory ${shellQuote(c.folder)}" else ""}$files $what"
  }
}
