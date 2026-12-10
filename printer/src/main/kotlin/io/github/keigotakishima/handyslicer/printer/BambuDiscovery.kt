package io.github.keigotakishima.handyslicer.printer

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException

/** A printer that announced itself on the network (no access code yet). */
data class DiscoveredPrinter(val name: String, val ip: String, val serial: String, val model: String)

/**
 * Finds Bambu printers on the local network. They send SSDP NOTIFY messages to UDP port 2021
 * every few seconds, with headers such as "Location: <ip>", "USN: <serial>",
 * "DevModel.bambu.com: N2S" and "DevName.bambu.com: <name>".
 */
object BambuDiscovery {
    private const val PORT = 2021
    private const val GROUP = "239.255.255.250"

    /** Listens for [timeoutMs] and returns the printers heard, calling [onFound] as each one appears. */
    suspend fun scan(
        context: Context,
        timeoutMs: Long = 8000,
        onFound: (DiscoveredPrinter) -> Unit = {},
    ): List<DiscoveredPrinter> = withContext(Dispatchers.IO) {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi.createMulticastLock("HandySlicer:ssdp").apply { setReferenceCounted(false); acquire() }
        val found = LinkedHashMap<String, DiscoveredPrinter>()
        try {
            MulticastSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(PORT))
                runCatching { socket.joinGroup(InetAddress.getByName(GROUP)) }
                socket.soTimeout = 500
                val buf = ByteArray(2048)
                val end = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < end) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val p = parse(String(packet.data, 0, packet.length, Charsets.UTF_8), packet.address.hostAddress.orEmpty())
                    if (p != null && p.serial !in found) {
                        found[p.serial] = p
                        onFound(p)
                    }
                }
            }
        } finally {
            lock.release()
        }
        found.values.toList()
    }

    /** Parses one SSDP message; null if it is not from a Bambu printer. */
    fun parse(message: String, senderIp: String): DiscoveredPrinter? {
        val headers = message.lineSequence()
            .mapNotNull { line -> line.indexOf(':').takeIf { it > 0 }?.let { line.substring(0, it).trim().lowercase() to line.substring(it + 1).trim() } }
            .toMap()
        val nt = headers["nt"].orEmpty() + headers["st"].orEmpty()
        val model = headers["devmodel.bambu.com"]
        if (model == null && !nt.contains("bambulab", ignoreCase = true)) return null
        val serial = headers["usn"]?.takeIf { it.isNotBlank() } ?: return null
        val ip = headers["location"]?.takeIf { it.isNotBlank() } ?: senderIp
        return DiscoveredPrinter(
            name = headers["devname.bambu.com"]?.takeIf { it.isNotBlank() } ?: serial,
            ip = ip,
            serial = serial,
            model = model.orEmpty(),
        )
    }
}
