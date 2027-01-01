package de.feldlicht.vitrodesk.tools

import android.content.ContentValues
import de.feldlicht.vitrodesk.data.Database
import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.data.rows

data class Process(val pid: Int, val name: String, /** Of one core. */ val cpu: Float, val memKb: Long)
data class Disk(val mount: String, val usedKb: Long, val totalKb: Long) { val part get() = usedKb.toFloat() / totalKb }

data class Sample(
  val at: Long, /** 0 to 100, null in the first one. */ val cpu: Float?, val cores: Int, val memUsedKb: Long, val memTotalKb: Long, val swapUsedKb: Long, val swapTotalKb: Long,
  val load: List<String>, val uptime: Long, /** Bytes a second. */ val down: Float?, val up: Float?, val processes: List<Process>, val disks: List<Disk>,
) { val mem get() = memUsedKb * 100f / memTotalKb }

/** One look after the other at /proc of a Linux server. */
class Metrics(private val remote: Remote?) {
  class Unsupported : Exception()

  private class Before(val busy: Long, val total: Long, val uptime: Double, val down: Long, val up: Long, val ticks: Map<String, Long>)
  private var before: Before? = null
  private var disks: List<Disk> = emptyList()
  private var disksAt = 0L

  suspend fun next(now: Long = System.currentTimeMillis()): Sample {
    // Disks fill slowly, and asking for them can wake one up.
    val withDisks = now - disksAt > 30_000
    val out = remote!!.run(SCRIPT + if (withDisks) "echo @@; df -TkP 2>/dev/null | tail -n +2; exit 0\n" else "", seconds = 15)
    if (withDisks) { disks = disks(out.split("@@\n").getOrElse(5) { "" }); disksAt = now }
    return read(out, now)
  }

  suspend fun end(p: Process, force: Boolean) = remote!!.run("kill ${if (force) "-9 " else ""}${p.pid} 2>&1", root = true)

  internal fun read(out: String, now: Long): Sample {
    val parts = out.split("@@\n")
    if (parts.size < 5) throw Unsupported()
    val cpu = parts[0].lines()
    // user nice system idle iowait irq softirq steal; guests are already in the first two.
    val all = cpu.firstOrNull { it.startsWith("cpu ") }?.trim()?.split(SPACE)?.drop(1)?.take(8)?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size >= 4 } ?: throw Unsupported()
    val total = all.sum()
    val busy = total - all[3] - all.getOrElse(4) { 0 }
    val cores = cpu.count { Regex("^cpu\\d").containsMatchIn(it) }.coerceAtLeast(1)
    val mem = parts[1].lines().mapNotNull { l -> l.trim().split(SPACE).takeIf { it.size >= 2 }?.let { it[0].trimEnd(':') to (it[1].toLongOrNull() ?: 0) } }.toMap()
    val memTotal = mem["MemTotal"]?.takeIf { it > 0 } ?: throw Unsupported()
    val (load, up) = parts[2].lines().let { it[0].split(' ').take(3) to (it.getOrElse(1) { "" }.substringBefore(' ').toDoubleOrNull() ?: 0.0) }
    var down = 0L
    var sent = 0L
    for (line in parts[3].lines()) {
      val name = line.substringBefore(':', "").trim()
      // Bridges and their ends would count the same bytes again.
      if (name.isEmpty() || name == "lo" || name.startsWith("veth") || name.startsWith("br-") || name.startsWith("docker")) continue
      val f = line.substringAfter(':').trim().split(SPACE)
      down += f[0].toLongOrNull() ?: 0
      sent += f.getOrNull(8)?.toLongOrNull() ?: 0
    }
    val b = before?.takeIf { up > it.uptime && total > it.total }
    val seconds = if (b != null) (up - b.uptime).toFloat() else 0f
    val ticks = HashMap<String, Long>()
    val list = parts[4].lines().mapNotNull { l ->
      val f = l.split('\t')
      if (f.size < 5) return@mapNotNull null
      val t = f[1].toLongOrNull() ?: 0
      val key = f[0] + ":" + f[3]
      ticks[key] = t
      val used = b?.ticks?.get(key)?.let { (t - it).coerceAtLeast(0) } ?: 0
      Process(f[0].toIntOrNull() ?: return@mapNotNull null, f.drop(4).joinToString("\t"), if (b != null) used * 100f * cores / (total - b.total) else 0f, f[2].toLongOrNull() ?: 0)
    }
    before = Before(busy, total, up, down, sent, ticks)
    return Sample(
      now, b?.let { ((busy - it.busy) * 100f / (total - it.total)).coerceIn(0f, 100f) }, cores, memTotal - (mem["MemAvailable"] ?: mem["MemFree"] ?: 0), memTotal,
      (mem["SwapTotal"] ?: 0) - (mem["SwapFree"] ?: 0), mem["SwapTotal"] ?: 0, load, up.toLong(),
      b?.let { ((down - it.down) / seconds).coerceAtLeast(0f) }, b?.let { ((sent - it.up) / seconds).coerceAtLeast(0f) },
      list.sortedWith(compareByDescending<Process> { it.cpu }.thenByDescending { it.memKb }).take(40), disks,
    )
  }

  companion object {
    private val SPACE = Regex("\\s+")
    private val NOT_REAL = Regex("tmpfs|devtmpfs|overlay|udev|none|shm|squashfs|efivarfs|fuse\\..*|ramfs")

    internal fun disks(text: String): List<Disk> = text.lines().map { it.trim().split(SPACE) }.filter { it.size >= 7 && !NOT_REAL.matches(it[1]) }
      .mapNotNull { f -> Disk(f.drop(6).joinToString(" "), f[3].toLongOrNull() ?: 0, f[2].toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null) }.distinctBy { it.usedKb to it.totalKb }

    /** One awk reads all of /proc, so a look costs the server next to nothing. */
    private val SCRIPT = """
[ -r /proc/stat ] || exit 0
grep '^cpu' /proc/stat; echo @@
grep -E '^(MemTotal|MemFree|MemAvailable|SwapTotal|SwapFree):' /proc/meminfo; echo @@
cat /proc/loadavg /proc/uptime; echo @@
tail -n +3 /proc/net/dev; echo @@
awk -v pg="$(getconf PAGESIZE 2>/dev/null || echo 4096)" 'BEGIN{for(i=1;i<ARGC;i++){f=ARGV[i];if((getline s<f)>0){a=index(s,"(");if(a&&match(s,/\)[^)]*$/)){split(substr(s,RSTART+2),x," ");print substr(s,1,a-2)"\t"(x[12]+x[13])"\t"int(x[22]*pg/1024)"\t"x[20]"\t"substr(s,a+1,RSTART-a-1)}}close(f)}}' /proc/[0-9]*/stat 2>/dev/null
"""
  }
}

/** One value a minute for a week, from the times the numbers were looked at. */
class MetricHistory(private val db: Database) {
  data class Point(val at: Long, val cpu: Float?, val mem: Float?)

  suspend fun add(host: Host, s: Sample) = db.write(quiet = true) { d ->
    val disk = s.disks.find { it.mount == "/" } ?: s.disks.firstOrNull()
    d.insert("metric_samples", null, ContentValues().apply {
      put("host_sync_id", host.syncId); put("ts", s.at); put("cpu", s.cpu); put("mem", s.mem); put("disk", disk?.let { it.part * 100 }); put("rx", s.down); put("tx", s.up)
    })
    d.execSQL("DELETE FROM metric_samples WHERE ts < ?", arrayOf<Any?>(s.at - 7 * 86_400_000L))
  }

  suspend fun since(host: Host, from: Long): List<Point> = db.read { d ->
    d.rows("SELECT ts, cpu, mem FROM metric_samples WHERE host_sync_id = ? AND ts >= ? ORDER BY ts", host.syncId, from) { c ->
      Point(c.getLong(0), if (c.isNull(1)) null else c.getFloat(1), if (c.isNull(2)) null else c.getFloat(2))
    }
  }
}
