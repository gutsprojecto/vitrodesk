package de.feldlicht.vitrodesk.tools

import de.feldlicht.vitrodesk.data.Host
import de.feldlicht.vitrodesk.data.asText
import de.feldlicht.vitrodesk.data.macBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface

/** Six times FF, then the address of the network card sixteen times. */
fun wakePacket(mac: ByteArray): ByteArray = ByteArray(6) { 0xff.toByte() } + (1..16).flatMap { mac.toList() }

/** Sends it to everyone in the networks this device is in. True when at least one took it. */
suspend fun sendWake(host: Host): Boolean = withContext(Dispatchers.IO) {
  val packet = wakePacket(host.mac?.let(::macBytes) ?: return@withContext false)
  val own = host.plugin("wake-on-lan")["broadcastAddress"].asText()?.ifBlank { null }?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
  val near = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }
  var sent = false
  DatagramSocket().use { socket ->
    socket.broadcast = true
    for (to in (listOfNotNull(own) + near + InetAddress.getByName("255.255.255.255")).distinct()) sent = runCatching { socket.send(DatagramPacket(packet, packet.size, to, 9)) }.isSuccess || sent
  }
  sent
}
