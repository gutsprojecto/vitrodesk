package de.feldlicht.vitrodesk.data

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A port that goes through SSH: from here to there, from there to here, or a SOCKS proxy here. */
data class Tunnel(
  val mode: Mode = Mode.LOCAL,
  /** The port on this device. */
  val port: Int = 8080,
  /** What the server reaches, for [Mode.LOCAL]; where it listens, for [Mode.REMOTE]. */
  val target: String = "127.0.0.1",
  val targetPort: Int = 80,
  val autoStart: Boolean = false,
  /** All as it was saved, so what is not shown here stays. */
  private val rest: JsonObject = JsonObject(emptyMap()),
) {
  enum class Mode(val id: String) { LOCAL("local"), REMOTE("remote"), SOCKS("dynamic") }

  val valid: Boolean get() = port in 1..65535 && (mode == Mode.SOCKS || (target.isNotBlank() && targetPort in 1..65535))

  /** The same for the same tunnel, whatever else changed. */
  fun key(host: Host) = "${host.id}/${mode.id}/$port/$target/$targetPort"

  fun json() = JsonObject(
    rest + mapOf(
      "mode" to JsonPrimitive(mode.id), "sourcePort" to JsonPrimitive(port), "targetHost" to JsonPrimitive(target.trim()), "endpointPort" to JsonPrimitive(targetPort),
      "autoStart" to JsonPrimitive(autoStart), "maxRetries" to (rest["maxRetries"] ?: JsonPrimitive(3)), "retryInterval" to (rest["retryInterval"] ?: JsonPrimitive(10)),
    ),
  )

  companion object {
    fun of(o: JsonObject): Tunnel? = Tunnel(
      mode = (o["mode"].asText() ?: o["tunnelType"].asText()).let { id -> Mode.entries.find { it.id == id } ?: Mode.LOCAL },
      port = o["sourcePort"].asLong()?.toInt() ?: return null,
      target = o["targetHost"].asText()?.ifBlank { null } ?: "127.0.0.1", targetPort = o["endpointPort"].asLong()?.toInt() ?: 80,
      autoStart = o["autoStart"].asFlag(), rest = o,
    )
  }
}
