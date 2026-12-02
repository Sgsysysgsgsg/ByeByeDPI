package io.github.romanvht.byedpi.utility

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.LinkProperties
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Network checks for the Roblox diagnostics flow.
 *
 * UDP is verified with a DNS request/reply, not by DatagramSocket.send() alone.
 * This confirms UDP request/reply to the selected DNS resolver; it does NOT prove
 * Roblox game UDP ports are reachable.
 */
object NetworkDiagnostics {
    enum class Status { PASS, FAIL, INCONCLUSIVE }

    data class Check(
        val status: Status,
        val durationMs: Long? = null,
        val detail: String = ""
    )

    data class Snapshot(
        val transport: String,
        val networkName: String,
        val dnsServers: List<String>,
        val isValidated: Boolean?,
        val isMetered: Boolean?
    )

    data class Report(
        val network: Snapshot,
        val dns: Check,
        val tcp443: Check,
        val udpDns: Check
    ) {
        fun toPlainText(): String = buildString {
            appendLine("Network: ${network.networkName} (${network.transport})")
            appendLine("DNS servers: ${network.dnsServers.joinToString().ifBlank { "unknown" }}")
            appendLine("Internet validated: ${network.isValidated?.toString() ?: "unknown"}")
            appendLine("Metered: ${network.isMetered?.toString() ?: "unknown"}")
            appendLine("DNS lookup: ${dns.status} ${dns.durationMs?.let { "(${it}ms)" } ?: ""} ${dns.detail}")
            appendLine("TCP/443: ${tcp443.status} ${tcp443.durationMs?.let { "(${it}ms)" } ?: ""} ${tcp443.detail}")
            appendLine("UDP DNS: ${udpDns.status} ${udpDns.durationMs?.let { "(${it}ms)" } ?: ""} ${udpDns.detail}")
            append("Note: UDP DNS success does not guarantee Roblox game UDP reachability.")
        }
    }

    fun snapshot(context: Context): Snapshot {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = if (Build.VERSION.SDK_INT >= 23) manager.activeNetwork else null
        val capabilities = network?.let { manager.getNetworkCapabilities(it) }
        val links: LinkProperties? = network?.let { manager.getLinkProperties(it) }
        val transport = when {
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "Mobile data"
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "Ethernet"
            capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true -> "VPN"
            else -> "Unknown"
        }
        val name = links?.interfaceName?.takeIf { it.isNotBlank() } ?: "active network"
        return Snapshot(
            transport = transport,
            networkName = name,
            dnsServers = links?.dnsServers?.map { it.hostAddress ?: it.toString() }.orEmpty(),
            isValidated = if (Build.VERSION.SDK_INT >= 23 && capabilities != null)
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) else null,
            isMetered = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)?.not()
        )
    }

    suspend fun run(context: Context, timeoutMs: Int = 2500): Report = withContext(Dispatchers.IO) {
        val snapshot = snapshot(context)
        val dns = timedCheck {
            val addresses = InetAddress.getAllByName("roblox.com")
            if (addresses.isEmpty()) throw IOException("No addresses returned")
            "Resolved to ${addresses.size} address(es)"
        }
        val tcp = timedCheck {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("1.1.1.1", 443), timeoutMs)
            }
            "TCP handshake to 1.1.1.1:443 succeeded"
        }
        val resolver = snapshot.dnsServers.firstOrNull()?.let {
            runCatching { InetAddress.getByName(it) }.getOrNull()
        }
        val udp = if (resolver == null) {
            Check(Status.INCONCLUSIVE, detail = "No DNS resolver address available")
        } else {
            udpDnsQuery(resolver, timeoutMs)
        }
        Report(snapshot, dns, tcp, udp)
    }

    private inline fun timedCheck(block: () -> String): Check {
        val start = System.nanoTime()
        return try {
            val detail = block()
            Check(Status.PASS, elapsedMs(start), detail)
        } catch (error: Exception) {
            Check(Status.FAIL, elapsedMs(start), error.message ?: error.javaClass.simpleName)
        }
    }

    private fun elapsedMs(startNanos: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

    private fun udpDnsQuery(resolver: InetAddress, timeoutMs: Int): Check {
        val started = System.nanoTime()
        return try {
            val id = Random.nextInt(0, 65536)
            val query = dnsAQuery(id, "roblox.com")
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                socket.send(DatagramPacket(query, query.size, resolver, 53))
                val response = ByteArray(1500)
                val packet = DatagramPacket(response, response.size)
                socket.receive(packet)
                if (packet.length < 12 ||
                    ((packet.data[0].toInt() and 0xff) shl 8 or (packet.data[1].toInt() and 0xff)) != id ||
                    (packet.data[2].toInt() and 0x80) == 0
                ) throw IOException("Invalid DNS UDP response")
                Check(Status.PASS, elapsedMs(started), "DNS UDP request/reply from ${resolver.hostAddress}")
            }
        } catch (error: Exception) {
            Check(Status.FAIL, elapsedMs(started), error.message ?: error.javaClass.simpleName)
        }
    }

    private fun dnsAQuery(id: Int, hostname: String): ByteArray {
        val output = ArrayList<Byte>(64)
        fun word(value: Int) {
            output.add((value ushr 8).toByte())
            output.add(value.toByte())
        }
        word(id)
        word(0x0100) // recursion desired
        word(1); word(0); word(0); word(0)
        hostname.split('.').forEach { label ->
            val bytes = label.toByteArray(Charsets.US_ASCII)
            output.add(bytes.size.toByte())
            bytes.forEach { output.add(it) }
        }
        output.add(0)
        word(1) // A
        word(1) // IN
        return output.toByteArray()
    }
}
