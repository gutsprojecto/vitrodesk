package de.feldlicht.vitrodesk.data

/** What was typed to connect right away: user@host:port and friends. */
data class Target(val user: String?, val address: String, val port: Int?) {
  companion object {
    private val NAME = Regex("[A-Za-z0-9]([A-Za-z0-9._-]*[A-Za-z0-9])?")
    private val IPV6 = Regex("[0-9A-Fa-f:.]{2,}")
    private val BRACKET = Regex("""\[([^\]]+)](?::(\d+))?""")
    private val WITH_PORT = Regex("""([^:]+):(\d+)""")

    /** Takes `host`, `host:port`, `user@host:port`, `[::1]:22` and `ssh://` before it. Null when there is no usable address. */
    fun parse(typed: String): Target? {
      val text = typed.trim().replace(Regex("^ssh://", RegexOption.IGNORE_CASE), "").trimEnd('/')
      if (text.isEmpty() || text.any { it.isWhitespace() }) return null
      val user = if ('@' in text) text.substringBeforeLast('@').ifEmpty { return null } else null
      val rest = text.substringAfterLast('@')
      val parts = BRACKET.matchEntire(rest) ?: WITH_PORT.matchEntire(rest)
      val address = parts?.groupValues?.get(1) ?: rest
      val digits = parts?.groupValues?.get(2).orEmpty()
      val port = if (digits.isEmpty()) null else digits.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
      if (!(if (':' in address) IPV6 else NAME).matches(address)) return null
      return Target(user, address, port)
    }
  }
}

/**
 * A link like `ssh://user@host:port` or `vnc://host` from another app. Anyone can send one, so only
 * these three parts are read. A password in it is dropped.
 */
data class SessionLink(val kind: String, val target: Target) {
  val port: Int get() = target.port ?: USUAL_PORTS.getValue(kind)

  /** As the question shows it. */
  val text: String get() = (target.user?.let { "$it@" } ?: "") + (if (':' in target.address) "[${target.address}]" else target.address) + ":$port"

  /** The saved server that is meant: the same address and port and, when the link has one, user. */
  fun find(hosts: List<Host>): Host? = hosts.find { h ->
    (if (kind == "ssh") h.type == "ssh" && h.withSsh else h.type == kind || kind in h.more) && h.address.trim('[', ']').equals(target.address, ignoreCase = true) && h.portFor(kind) == port &&
      (target.user == null || (if (kind == "ssh") h.username else h.loginFor(kind).first) == target.user)
  }

  companion object {
    private val FORM = Regex("(ssh|vnc|telnet)://([^/?#]+).*", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    fun parse(link: String): SessionLink? {
      if (link.length > 2000 || link.any { it.isISOControl() }) return null
      val (kind, rest) = FORM.matchEntire(link)?.destructured ?: return null
      if (rest.count { it == '@' } > 1) return null
      // Behind ":" is a password, behind ";" are options.
      val user = if ('@' in rest) decoded(rest.substringBefore('@').split(':', ';')[0]) ?: return null else ""
      if (user.startsWith("-") || user.any { it.isWhitespace() || it.isISOControl() }) return null
      val target = Target.parse(rest.substringAfter('@')) ?: return null
      return SessionLink(kind.lowercase(), target.copy(user = user.ifEmpty { null }))
    }

    private fun decoded(text: String): String? = runCatching { java.net.URLDecoder.decode(text.replace("+", "%2B"), "UTF-8") }.getOrNull()
  }
}
