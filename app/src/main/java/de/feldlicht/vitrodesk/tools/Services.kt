package de.feldlicht.vitrodesk.tools

import de.feldlicht.vitrodesk.files.shellQuote

data class ServiceUnit(val name: String, val active: String, val sub: String, val description: String, val enabled: String) {
  val running get() = active == "active"
  val failed get() = active == "failed"
}

/** Services of systemd, or of OpenRC as on Alpine. */
class Services(private val remote: Remote) {
  enum class Kind { SYSTEMD, OPENRC, NONE }
  var kind = Kind.NONE
    private set

  suspend fun list(): List<ServiceUnit> {
    val out = remote.run(
      """if command -v systemctl >/dev/null 2>&1 && [ -d /run/systemd/system ]; then echo systemd
systemctl list-units --all --plain --no-legend --no-pager --full --type=service,timer 2>/dev/null
echo @@
systemctl list-unit-files --plain --no-legend --no-pager --full --type=service,timer 2>/dev/null
elif command -v rc-service >/dev/null 2>&1; then echo openrc
rc-status --servicelist 2>/dev/null
echo @@
rc-update show -v 2>/dev/null
else echo none; fi
exit 0""",
    )
    val first = out.substringBefore('\n').trim()
    val (now, files) = out.substringAfter('\n', "").let { it.substringBefore("@@\n") to it.substringAfter("@@\n", "") }
    kind = when (first) { "systemd" -> Kind.SYSTEMD; "openrc" -> Kind.OPENRC; else -> Kind.NONE }
    return when (kind) { Kind.SYSTEMD -> systemd(now, files); Kind.OPENRC -> openRc(now, files); Kind.NONE -> emptyList() }
  }

  suspend fun act(unit: ServiceUnit, action: String) {
    require(NAME.matches(unit.name) && action in ACTIONS)
    val name = shellQuote(unit.name)
    remote.run(
      if (kind == Kind.SYSTEMD) "systemctl $action -- $name 2>&1"
      else when (action) { "enable" -> "rc-update add $name default 2>&1"; "disable" -> "rc-update del $name 2>&1"; else -> "rc-service $name $action 2>&1" },
      root = true, seconds = 90,
    )
  }

  suspend fun status(unit: ServiceUnit): String {
    require(NAME.matches(unit.name))
    val name = shellQuote(unit.name)
    return remote.raw(if (kind == Kind.SYSTEMD) "systemctl status --no-pager --full -n 15 -- $name 2>&1" else "rc-service $name status 2>&1").out.trim()
  }

  private val sudo get() = if (remote.isRoot) "" else "sudo "
  /** For a terminal. Null where there is no journal. */
  fun log(unit: ServiceUnit?): String? = if (kind != Kind.SYSTEMD) null else "${sudo}journalctl -n 500 -f" + if (unit != null) " -u ${shellQuote(unit.name)}" else ""

  companion object {
    val ACTIONS = setOf("start", "stop", "restart", "enable", "disable")
    private val NAME = Regex("[A-Za-z0-9_][A-Za-z0-9:_.@\\\\-]{0,250}")
    private val SPACE = Regex("\\s+")

    internal fun systemd(now: String, files: String): List<ServiceUnit> {
      val states = files.lines().map { it.trim().split(SPACE) }.filter { it.size >= 2 && "@." !in it[0] }.associate { it[0] to it[1] }
      val found = LinkedHashMap<String, ServiceUnit>()
      for (raw in now.lines()) {
        val f = raw.trimStart('●', '*', ' ', '\t').trim().split(SPACE, 5)
        if (f.size < 4 || '.' !in f[0] || f[1] == "not-found") continue
        found[f[0]] = ServiceUnit(f[0], f[2], f[3], f.getOrElse(4) { "" }, states[f[0]].orEmpty())
      }
      for ((name, state) in states) if (name !in found && state != "alias") found[name] = ServiceUnit(name, "inactive", "dead", "", state)
      return found.values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    internal fun openRc(now: String, levels: String): List<ServiceUnit> {
      val enabled = levels.lines().mapNotNull { Regex("^\\s*(\\S+)\\s*\\|\\s*(.*)$").find(it)?.groupValues }.associate { it[1] to it[2].trim() }
      val found = now.lines().mapNotNull { Regex("^\\s*(\\S+)\\s+\\[\\s*([a-z ]+?)\\s*]").find(it)?.groupValues }.associate { it[1] to it[2] }
      return (found.keys + enabled.keys).map { name ->
        val state = found[name] ?: "stopped"
        ServiceUnit(name, when (state) { "started" -> "active"; "crashed" -> "failed"; else -> "inactive" }, state, enabled[name].orEmpty(), if (enabled[name].isNullOrEmpty()) "disabled" else "enabled")
      }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }
  }
}
