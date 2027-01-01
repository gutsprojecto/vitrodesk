package de.feldlicht.vitrodesk.tools

import androidx.compose.runtime.mutableStateMapOf
import de.feldlicht.vitrodesk.data.Host
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Which servers answer. Asked only while a page shows them. */
class Reach {
  private val answers = mutableStateMapOf<Long, Boolean>()

  /** Null as long as nobody knows, and for servers behind others, which this device can't ask itself. */
  fun of(host: Host): Boolean? = answers[host.id]

  suspend fun watch(hosts: List<Host>) {
    val asked = hosts.filter(::canAsk)
    answers.keys.retainAll(asked.mapTo(HashSet()) { it.id })
    val few = Semaphore(8)
    while (true) {
      coroutineScope {
        for (host in asked) launch {
          few.withPermit {
            // One lost packet is not an outage.
            answers[host.id] = answersNow(host) || answersNow(host)
          }
        }
      }
      delay(EVERY)
    }
  }

  private suspend fun answersNow(host: Host): Boolean = withContext(Dispatchers.IO) {
    runCatching { Socket().use { it.connect(InetSocketAddress(host.address.trim('[', ']'), host.portFor(host.kind)), PATIENCE) } }.isSuccess
  }

  internal companion object {
    private const val EVERY = 30_000L
    private const val PATIENCE = 4_000
    fun canAsk(host: Host) = host.checked && host.jumpHostIds.isEmpty() && host.proxy == null && host.knocks.isEmpty()
  }
}
