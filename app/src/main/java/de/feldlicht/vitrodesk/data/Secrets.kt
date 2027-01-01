package de.feldlicht.vitrodesk.data

/**
 * Which command lines hold a password, token or key, so that they stay out of the history. The
 * rules are those of Termix. A line that only names a secret ($TOKEN, a prompt
 * like "mysql -p", a file) is fine: nothing in it is one.
 */
object Secrets {
  /** Whether a typed line may be kept. A space in front keeps it out, as in a shell. */
  fun mayKeep(line: String): Boolean = line.isNotBlank() && !line[0].isWhitespace() && line.length <= MAX_LINE && !isIn(line)

  fun isIn(line: String): Boolean = line.trim().let { isLone(it) || has(it, 0) }

  private class Word(val text: StringBuilder = StringBuilder(), val inner: MutableList<String> = ArrayList())
  private class Part(val piped: Boolean, val words: MutableList<Word> = ArrayList()) {
    val texts get() = words.map { it.text.toString() }
  }

  private fun closing(line: String, start: Int, open: Char, close: Char): Int {
    var depth = 0
    for (i in start until line.length) if (line[i] == open) depth++ else if (line[i] == close && --depth == 0) return i
    return line.length
  }

  private class Filled(val end: Int, val inner: String? = null, val keep: String? = null)

  /** Reads a `$` or backtick at [at]: where it ends, and a command inside. */
  private fun filled(line: String, at: Int): Filled? {
    if (line[at] == '`') return line.indexOf('`', at + 1).takeIf { it >= 0 }?.let { Filled(it + 1, inner = line.substring(at + 1, it)) }
    when (line.getOrNull(at + 1)) {
      '(' -> closing(line, at + 1, '(', ')').let { return Filled(minOf(it + 1, line.length), inner = line.substring(minOf(at + 2, it), it)) }
      '{' -> closing(line, at + 1, '{', '}').let {
        // ${NAME:-text} carries its text along.
        return Filled(minOf(it + 1, line.length), keep = FALLBACK.matchEntire(line.substring(minOf(at + 2, it), it))?.groupValues?.get(1))
      }
    }
    val name = VARIABLE.find(line.substring(at, minOf(line.length, at + 200)))?.value ?: return null
    val end = at + name.length
    // PowerShell: $env:NAME = 'value'
    val sets = name.startsWith("\$env:", ignoreCase = true) && Regex("^\\s*=").containsMatchIn(line.substring(end, minOf(line.length, end + 9)))
    return Filled(end, keep = if (sets) name.substring(5) else null)
  }

  /** Splits a line the way a shell would, close enough to find the values. */
  private fun read(line: String): List<Part> {
    val parts = arrayListOf(Part(false))
    var word: Word? = null
    fun add(text: String): Word = (word ?: Word().also { word = it }).also { it.text.append(text) }
    fun end() { word?.let { parts.last().words += it }; word = null }
    var i = 0
    fun fill(): Boolean {
      val f = filled(line, i) ?: return false
      add(f.keep ?: FILLED_IN)
      if (!f.inner.isNullOrEmpty()) word!!.inner += f.inner
      i = f.end
      return true
    }
    while (i < line.length) {
      val c = line[i]
      when {
        c == '\'' -> {
          val stop = line.indexOf('\'', i + 1)
          val text = line.substring(i + 1, if (stop < 0) line.length else stop)
          add(text)
          if (text.any(Char::isWhitespace)) word!!.inner += text
          i = if (stop < 0) line.length else stop + 1
        }
        c == '"' -> {
          i++
          val from = add("").text.length
          while (i < line.length && line[i] != '"') {
            if (line[i] == '\\' && i + 1 < line.length) { add(line[i + 1].toString()); i += 2 }
            else if (!((line[i] == '$' || line[i] == '`') && fill())) { add(line[i].toString()); i++ }
          }
          i++
          val text = word!!.text.substring(from)
          if (text.any(Char::isWhitespace)) word!!.inner += text
        }
        c == '\\' && i + 1 < line.length -> { add(line[i + 1].toString()); i += 2 }
        (c == '$' || c == '`') && fill() -> {}
        c.isWhitespace() -> { end(); i++ }
        c == '|' || c == ';' || c == '&' -> {
          end()
          val twice = line.getOrNull(i + 1) == c
          parts += Part(piped = c == '|' && !twice)
          i += if (twice) 2 else 1
        }
        line.startsWith("<<<", i) -> { end(); add("<<<"); end(); i += 3 }
        else -> { add(c.toString()); i++ }
      }
    }
    end()
    return parts
  }

  /** A real value is written there, not a variable, a file or a placeholder. */
  private fun isValue(text: String?): Boolean {
    if (text.isNullOrEmpty()) return false
    val left = text.replace(FILLED_IN, "").trim()
    if (NOT_VALUE_START.containsMatchIn(left) || !SOMETHING.containsMatchIn(left)) return false
    return !NO_VALUE.matches(left) && !FILE_PATH.matches(left)
  }

  private fun looksRandom(text: String) = text.length >= 16 && text.any { it in '0'..'9' } && text.any { it in 'a'..'z' || it in 'A'..'Z' } && Regex("[\\w+=-]+").matches(text)

  /** TOKEN, db.password, --client-secret, AWS_SECRET_ACCESS_KEY and so on. */
  private fun isSecretName(name: String): Boolean {
    if (Regex("-*(?:OLD)?PWD").matches(name)) return false
    val parts = name.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2").lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toMutableList()
    // PASSWORD_1, PASSWORD_HASH, SECRET_KEY_BASE and --secret-string.
    while (parts.size > 1 && Regex("\\d+|hash|base|string|value|old|new").matches(parts.last())) parts.removeAt(parts.lastIndex)
    val last = parts.lastOrNull() ?: return false
    if (name.startsWith("-") && parts[0] in NO_SECRET_OPTION) return false
    if (last == "key") return parts.getOrNull(parts.size - 2) in KEY_KINDS
    if (last == "auth") return parts.size > 1 || name == "_auth"
    return last in SECRET_WORDS || Regex("(?:password|passwd|passphrase|secret|token|apikey)$").containsMatchIn(last)
  }

  private fun isPair(name: String, value: String) = isValue(value) &&
    (isSecretName(name) || (name.endsWith("key", ignoreCase = true) && !Regex("public|pub_?key", RegexOption.IGNORE_CASE).containsMatchIn(name) && looksRandom(value)))

  /** Rules that look at a piece of text, whatever command it belongs to. */
  private fun inText(text: String): Boolean {
    fun some(pattern: Regex, test: (List<String>) -> Boolean) = pattern.findAll(text).any { test(it.groupValues) }
    return SHAPES.any { it.containsMatchIn(text) } ||
      some(URL_LOGIN) { isValue(it[1]) } || some(AUTH_HEADER) { isValue(it[1]) } ||
      some(BEARER) { m -> isValue(m[1]) && m[1].any(Char::isDigit) } ||
      some(HEADER) { '-' in it[1] && isPair(it[1], it[2]) } || some(JSON_PAIR) { isPair(it[1], it[2]) } ||
      some(PAIR) { m ->
        // --from-literal=password=x and -var=token=x
        val nested = NESTED.matchEntire(m[2])?.groupValues
        (!m[1].startsWith("-") && isPair(m[1], m[2])) || (nested != null && isPair(nested[1], nested[2]))
      } ||
      some(SQL_PASSWORD) { isValue(it[2]) } || isValue(COOKIE.find(text)?.groupValues?.get(1))
  }

  /** A password or a line of a key, typed or pasted at a prompt by mistake. */
  private fun isLone(line: String): Boolean {
    if (line.any(Char::isWhitespace) || Regex("^[!$./~#-]").containsMatchIn(line)) return false
    if (line.none { it in 'a'..'z' } || line.none { it in 'A'..'Z' } || line.none { it in '0'..'9' }) return false
    if (Regex("[A-Za-z0-9+/]{40,}={0,2}").matches(line)) return true
    return line.length >= 8 && line.any { it in "!@#$%^&*?" } && line.none { it in "/=(" }
  }

  /** An option with the secret right behind it. "mysql -p name" asks for it, "sshpass -p x" is given it. */
  private class Short(tools: String, val option: String, val apart: Boolean = true, val after: String? = null) { val tools = words(tools) }

  private fun words(text: String) = text.split(' ').toSet()

  private val SHORT = listOf(
    Short("mysql mysqldump mysqladmin mysqlimport mysqlcheck mysqlshow mysqlsh mariadb mariadb-dump mariadb-admin mydumper 7z 7za 7zz rar unrar", "-p", apart = false),
    Short("sshpass mongo mongosh mongodump mongorestore mongoexport mongoimport useradd usermod", "-p"),
    Short("docker podman nerdctl buildah helm oras az oc crane", "-p", after = "login"),
    Short("redis-cli valkey-cli keydb-cli", "-a"), Short("sqlcmd bcp zip unzip ipmitool", "-P"),
    Short("ldapsearch ldapadd ldapmodify ldapdelete ldappasswd ldapwhoami", "-w"), Short("ldappasswd", "-s"),
    Short("openssl", "-k", after = "enc"), Short("openssl", "-K", after = "enc"), Short("ssh-keygen", "-N"), Short("ssh-keygen", "-P"),
  )
  /** Tools that take "name:password" after one of these. */
  private val LOGINS = listOf(
    Triple(words("curl"), Regex("-[a-zA-Z#]*[uU]|--user|--proxy-user"), ':'), Triple(words("http https xh"), Regex("-a|--auth"), ':'),
    Triple(words("smbclient smbcacls rpcclient smbget net"), Regex("-U|--user"), '%'),
  )
  /** Tools where --secret is the name of a stored one. */
  private val NAMES_SECRETS = words("docker podman buildah nerdctl kubectl gcloud docker-compose")

  private fun base(word: String) = word.substringAfterLast('/').substringAfterLast('\\').let { if (it.endsWith(".exe", ignoreCase = true)) it.dropLast(4) else it }

  private fun inOption(words: List<String>): Boolean = words.withIndex().any { (i, word) ->
    val at = word.indexOf('=')
    val name = if (at < 0) word else word.substring(0, at)
    // One letter options are looked up per tool.
    if (!Regex("-{1,2}[A-Za-z][\\w.-]+").matches(name) || !isSecretName(name)) return@any false
    if (Regex("--?secret").matches(name) && words.take(i).any { base(it) in NAMES_SECRETS }) return@any false
    val value = if (at < 0) words.getOrNull(i + 1) else word.substring(at + 1)
    !(at < 0 && value?.startsWith("-") == true) && isValue(value)
  }

  private fun inTool(tool: String, args: List<String>): Boolean {
    for (rule in SHORT) if (tool in rule.tools) {
      val from = if (rule.after == null) 0 else args.indexOf(rule.after) + 1
      if (rule.after != null && from == 0) continue
      for (i in from until args.size) if (args[i].startsWith(rule.option)) {
        val attached = args[i].substring(rule.option.length)
        if (if (attached.isNotEmpty()) isValue(attached) else rule.apart && isValue(args.getOrNull(i + 1))) return true
      }
    }
    for ((tools, option, between) in LOGINS) if (tool in tools) {
      val found = args.withIndex().any { (i, arg) ->
        val equals = arg.indexOf('=')
        val value = when {
          arg.startsWith("--") && equals > 0 && option.matches(arg.substring(0, equals)) -> arg.substring(equals + 1)
          option.matches(arg) -> args.getOrNull(i + 1)
          Regex("^-[uUa][^:%]+[:%]").containsMatchIn(arg) -> arg.substring(2)
          else -> null
        }
        value != null && between in value && isValue(value.substringAfter(between))
      }
      if (found) return true
    }
    val plain = args.filter { !it.startsWith("-") }
    fun after(test: (String) -> Boolean) = args.indexOfFirst(test).let { it >= 0 && isValue(args.getOrNull(it + 1)) }
    fun given(form: Regex) = args.any { isValue(form.matchEntire(it)?.groupValues?.get(1)) }
    return when (tool) {
      "htpasswd" -> args.any { Regex("^-[a-zA-Z]*b").containsMatchIn(it) } && plain.size > 1
      "openssl" -> plain.firstOrNull() == "passwd" && isValue(plain.getOrNull(1))
      "mkpasswd" -> args.withIndex().any { (i, a) -> !a.startsWith("-") && !Regex("-[mSR]").matches(args.getOrElse(i - 1) { "" }) && isValue(a) }
      "wpa_passphrase" -> isValue(plain.getOrNull(1))
      "nmcli" -> after { it == "password" }
      "rabbitmqctl" -> plain.firstOrNull() in setOf("add_user", "change_password", "authenticate_user") && isValue(plain.getOrNull(2))
      "net" -> plain.firstOrNull().equals("user", ignoreCase = true) && plain.getOrNull(2)?.firstOrNull() !in setOf('/', '*') && isValue(plain.getOrNull(2))
      "redis-cli", "valkey-cli" -> after { it.equals("auth", ignoreCase = true) }
      "gh" -> plain.firstOrNull() == "secret" && plain.getOrNull(1) == "set" && (after { it == "-b" || it == "--body" } || given(Regex("--body=(.+)")))
      "vault" -> (plain.firstOrNull() == "login" && plain.getOrNull(1)?.let { isValue(it) && '=' !in it } == true) ||
        (plain.getOrNull(if (plain.firstOrNull() == "kv") 1 else 0) in setOf("write", "put") && given(Regex("[\\w.-]+=(.+)")))
      "xfreerdp", "xfreerdp3", "wfreerdp", "cmdkey" -> given(Regex("/(?:p|pass|password|gp):(.+)", RegexOption.IGNORE_CASE))
      else -> false
    }
  }

  /** "config set db.password x", "git config http.token x". */
  private fun sets(words: List<String>): Boolean {
    val at = words.indexOfFirst { it.equals("set", ignoreCase = true) || it.equals("config", ignoreCase = true) }
    if (at < 0) return false
    return words.withIndex().any { (i, word) ->
      i > at && !word.startsWith("-") && '=' !in word && isSecretName(word.substringAfterLast(':')) && words.getOrNull(i + 1)?.startsWith("-") != true && isValue(words.getOrNull(i + 1))
    }
  }

  private fun readsPassword(words: List<String>): Boolean {
    val sudo = words.indexOfFirst { base(it) == "sudo" }
    return words.withIndex().any { (i, word) ->
      Regex("--password-stdin|--pass(?:word|phrase)?-fd|--stdin|--passphrase-fd=.*").matches(word) || (base(word) in setOf("chpasswd", "kinit", "cryptsetup") && i < 4)
    } || (sudo >= 0 && Regex("^-[a-zA-Z]*S").containsMatchIn(words.getOrElse(sudo + 1) { "" })) || Regex("\\bsecret create\\b").containsMatchIn(words.joinToString(" "))
  }

  private fun feeds(parts: List<Part>): Boolean = parts.withIndex().any { (i, part) ->
    val words = part.texts
    val here = words.indexOf("<<<")
    if (here >= 0 && isValue(words.getOrNull(here + 1)) && readsPassword(words)) return@any true
    val next = parts.getOrNull(i + 1)
    if (next?.piped != true || base(words.firstOrNull().orEmpty()) !in setOf("echo", "printf")) return@any false
    words.drop(1).any { !Regex("-[neE]+").matches(it) && isValue(it) } && readsPassword(next.texts)
  }

  /** The words that are only a message, like the text of a commit. */
  private fun isMessage(words: List<String>, i: Int) = base(words.firstOrNull().orEmpty()) == "git" && Regex("-[a-z]*m|--message").matches(words.getOrElse(i - 1) { "" })

  private fun has(line: String, depth: Int): Boolean {
    val parts = read(line)
    if (SHAPES.any { it.containsMatchIn(line) }) return true
    // Typed at a database prompt, where the quotes are part of the line.
    val first = parts[0].texts.firstOrNull().orEmpty().lowercase()
    if (first in setOf("create", "alter", "set", "grant") && SQL_PASSWORD.findAll(line).any { isValue(it.groupValues[2]) }) return true
    if (feeds(parts)) return true
    return parts.any { part ->
      val words = part.texts
      inOption(words) || sets(words) || words.withIndex().any { (i, word) -> inTool(base(word), words.subList(i + 1, words.size)) } ||
        inText(words.filterIndexed { i, _ -> !isMessage(words, i) }.joinToString(" ")) ||
        part.words.withIndex().any { (i, word) ->
          !isMessage(words, i) && ((words[i].startsWith("pass:") && isValue(words[i].substring(5))) || (depth < MAX_DEPTH && word.inner.any { has(it, depth + 1) }))
        }
    }
  }

  /** Nobody runs a longer line from history, and the rules stay quick. */
  private const val MAX_LINE = 16_384
  private const val MAX_DEPTH = 4
  /** Stands where the shell puts in a variable or the output of a command. */
  private const val FILLED_IN = "\u0000"

  private val FALLBACK = Regex("[^:]*:?[-=+](.*)", RegexOption.DOT_MATCHES_ALL)
  private val VARIABLE = Regex("^\\$(?:env:\\w+|[A-Za-z_]\\w*|[0-9@*#?!$-])", RegexOption.IGNORE_CASE)
  private val NOT_VALUE_START = Regex("^(?:[<>]|\\.[*+])")
  private val SOMETHING = Regex("[^\\s'\"`:,.;=/\\\\(){}\\[\\]-]")
  private val NO_VALUE = Regex(
    "(?:true|false|yes|no|on|off|null|none|nil|undefined|stdin|prompt|ask|-|x{3,}|\\*+|\\.{3,}|<[^>]*>|\\{\\{.*\\}\\}|%\\w+%|(?:env|file|fd):.*)", RegexOption.IGNORE_CASE,
  )
  private val FILE_PATH = Regex("(?:~|\\.{1,2}|/(?:run|etc|home|var|tmp|root|opt|usr|mnt|srv|dev|proc))/[\\w./@-]*")
  private val SECRET_WORDS = words("pass passwd password passwords passphrase passcode pw pwd secret token apikey pat psk passin passout requirepass masterauth sshpass dbpass userpass authtoken")
  private val KEY_KINDS: Set<String?> = words("api access secret private encryption master signing auth account shared storage service license app client")
  /** "--ask-pass" and the like take no secret. */
  private val NO_SECRET_OPTION = words("no without ask prompt change show reset generate require need use skip force disable enable allow set csrf")

  private val SHAPES = listOf(
    "-----BEGIN [A-Z0-9 ]*PRIVATE KEY", "\\b(?:AKIA|ASIA)[0-9A-Z]{16}\\b", "\\bgh[pousr]_[A-Za-z0-9]{20,}", "\\bgithub_pat_\\w{20,}",
    "\\bgl(?:pat|ptt|rt|dt|soat)-[\\w-]{16,}", "\\bxox[a-z]-[\\w-]{10,}", "\\bxapp-[\\w-]{10,}", "\\bsk-(?=[\\w-]*\\d)[\\w-]{20,}", "\\b[spr]k_(?:live|test)_\\w{10,}",
    "\\bAIza[\\w-]{30,}", "\\bya29\\.[\\w-]{20,}", "\\beyJ[\\w-]{8,}\\.eyJ[\\w-]{4,}", "\\bnpm_[A-Za-z0-9]{30,}", "\\bpypi-[\\w-]{20,}", "\\bdo[opr]_v1_[a-f0-9]{20,}",
    "\\bhf_[A-Za-z0-9]{20,}", "\\bSG\\.[\\w-]{10,}\\.[\\w-]{10,}", "\\btskey-[\\w-]{10,}", "\\bAGE-SECRET-KEY-1\\w{20,}", "\\bhv[sb]\\.[\\w-]{20,}",
    "(?i)\\bshp(?:at|ss|ca|pa)_[a-f0-9]{20,}", "\\bdckr_pat_[\\w-]{16,}", "\\btmx_[a-f0-9]{32,}", "hooks\\.slack\\.com/services/\\w+/\\w+/\\w+",
    "discord(?:app)?\\.com/api/webhooks/\\d+/[\\w-]{20,}", "api\\.telegram\\.org/bot\\d+:[\\w-]{20,}",
    // A login with only a long token in it.
    "://[\\w-]{24,}@",
  ).map(::Regex)

  private val URL_LOGIN = Regex("[a-z][a-z0-9+.-]{0,30}://[^\\s/@:'\"]*:([^\\s/@'\"]+)@", RegexOption.IGNORE_CASE)
  private val AUTH_HEADER = Regex("\\bauthorization['\"]?\\s*[:=]\\s*['\"]?(?:(?:bearer|basic|token|apikey|digest|negotiate|key)\\s+)?([^\\s'\"]+)", RegexOption.IGNORE_CASE)
  private val BEARER = Regex("\\bbearer\\s+([\\w.~+/=\\u0000-]{8,})", RegexOption.IGNORE_CASE)
  private val HEADER = Regex("(?:^|['\"\\s])([A-Za-z][\\w-]*):\\s+([^\\s'\"]+)")
  private val COOKIE = Regex("^\\s*(?:set-)?cookie:\\s*\\S+=(\\S{8,})", RegexOption.IGNORE_CASE)
  private val JSON_PAIR = Regex("[\"']([\\w.-]+)[\"']\\s*:\\s*[\"']([^\"']+)[\"']")
  private val PAIR = Regex("(?:^|[\\s,;&?{('\":/])([\\w.-]+)\\s?=\\s?([^\\s,;&'\"})]+)")
  private val NESTED = Regex("([\\w.-]+)=(.+)")
  private val SQL_PASSWORD = Regex("\\b(?:identified\\s+(?:with\\s+\\S+\\s+)?by|password)\\s*=?\\s*(['\"])([^'\"]+)\\1", RegexOption.IGNORE_CASE)
}
