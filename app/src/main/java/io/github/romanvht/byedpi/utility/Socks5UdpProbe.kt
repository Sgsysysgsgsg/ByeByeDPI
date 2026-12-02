package io.github.romanvht.byedpi.utility

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Verifies the actual SOCKS5 UDP ASSOCIATE relay exposed by the local ByeDPI
 * proxy. This is stronger than opening a raw UDP socket: it exercises the
 * SOCKS5 control handshake, relay address, encapsulation and a UDP reply.
 *
 * It does not prove that Roblox's dynamically assigned game endpoints are
 * reachable; it only verifies an end-to-end UDP DNS exchange through this
 * SOCKS5 relay.
 */
object Socks5UdpProbe {
    data class Result(
        val passed: Boolean,
        val durationMs: Long,
        val detail: String
    )

    fun run(host: String, port: Int, timeoutMs: Int = 2500): Result {
        val started = System.nanoTime()
        return try {
            require(port in 1..65535) { "Invalid SOCKS port" }
            val connectHost = when (host) {
                "0.0.0.0" -> "127.0.0.1"
                "::", "[::]" -> "::1"
                else -> host.removePrefix("[").removeSuffix("]")
            }

            Socket().use { control ->
                control.connect(InetSocketAddress(connectHost, port), timeoutMs)
                control.soTimeout = timeoutMs
                val input = DataInputStream(control.getInputStream())
                val output = DataOutputStream(control.getOutputStream())

                // SOCKS5, one authentication method: no authentication.
                output.write(byteArrayOf(0x05, 0x01, 0x00))
                output.flush()
                val greeting = ByteArray(2)
                input.readFully(greeting)
                if (greeting[0].toInt() != 5 || greeting[1].toInt() != 0) {
                    throw IOException("SOCKS5 no-auth negotiation rejected")
                }

                // UDP ASSOCIATE with an unspecified client UDP endpoint.
                output.write(byteArrayOf(
                    0x05, 0x03, 0x00, 0x01,
                    0x00, 0x00, 0x00, 0x00, 0x00, 0x00
                ))
                output.flush()

                val response = ByteArray(4)
                input.readFully(response)
                if (response[0].toInt() != 5) throw IOException("Invalid SOCKS5 response")
                if (response[1].toInt() != 0) {
                    throw IOException("SOCKS5 UDP ASSOCIATE rejected (code ${response[1].toInt() and 0xff})")
                }
                if (response[2].toInt() != 0) throw IOException("Invalid SOCKS5 reserved field")

                val relayAddress = when (response[3].toInt() and 0xff) {
                    1 -> readAddress(input, 4)
                    4 -> readAddress(input, 16)
                    3 -> {
                        val length = input.readUnsignedByte()
                        val name = ByteArray(length).also { input.readFully(it) }
                        InetAddress.getByName(String(name, Charsets.US_ASCII))
                    }
                    else -> throw IOException("Unsupported SOCKS5 relay address type")
                }
                val relayPort = input.readUnsignedShort()
                if (relayPort == 0) throw IOException("SOCKS5 returned an empty UDP relay port")

                val usableRelay = if (relayAddress.isAnyLocalAddress) control.localAddress else relayAddress
                val dnsId = Random.nextInt(0, 65536)
                val dnsQuery = buildDnsQuery(dnsId, "roblox.com")
                val wrapped = wrapUdpRequest(dnsQuery)

                DatagramSocket().use { udp ->
                    udp.soTimeout = timeoutMs
                    udp.send(DatagramPacket(
                        wrapped, wrapped.size,
                        InetSocketAddress(usableRelay, relayPort)
                    ))

                    val buffer = ByteArray(2048)
                    val packet = DatagramPacket(buffer, buffer.size)
                    udp.receive(packet)
                    val dnsPayload = unwrapUdpResponse(packet.data, packet.length)
                    if (dnsPayload.size < 12) throw IOException("UDP relay returned a short DNS response")
                    val returnedId = ((dnsPayload[0].toInt() and 0xff) shl 8) or
                        (dnsPayload[1].toInt() and 0xff)
                    if (returnedId != dnsId) throw IOException("UDP relay returned an unrelated DNS response")
                    if ((dnsPayload[2].toInt() and 0x80) == 0) {
                        throw IOException("DNS response flag is missing")
                    }
                }
            }

            Result(true, elapsedMs(started), "SOCKS5 UDP ASSOCIATE and DNS reply succeeded")
        } catch (error: Exception) {
            Result(false, elapsedMs(started), error.message ?: error.javaClass.simpleName)
        }
    }

    private fun readAddress(input: DataInputStream, length: Int): InetAddress {
        val address = ByteArray(length)
        input.readFully(address)
        return InetAddress.getByAddress(address)
    }

    private fun buildDnsQuery(id: Int, hostname: String): ByteArray {
        val bytes = ArrayList<Byte>(64)
        fun word(value: Int) {
            bytes.add((value ushr 8).toByte())
            bytes.add(value.toByte())
        }
        word(id)
        word(0x0100) // recursion desired
        word(1); word(0); word(0); word(0)
        hostname.split('.').forEach { label ->
            val encoded = label.toByteArray(Charsets.US_ASCII)
            bytes.add(encoded.size.toByte())
            encoded.forEach { bytes.add(it) }
        }
        bytes.add(0)
        word(1) // A
        word(1) // IN
        return bytes.toByteArray()
    }

    private fun wrapUdpRequest(payload: ByteArray): ByteArray {
        val header = byteArrayOf(
            0x00, 0x00, 0x00, // RSV + FRAG
            0x01,             // IPv4
            1, 1, 1, 1,       // 1.1.1.1
            0x00, 0x35        // UDP/53
        )
        return header + payload
    }

    private fun unwrapUdpResponse(data: ByteArray, length: Int): ByteArray {
        if (length < 10) throw IOException("Short SOCKS5 UDP response")
        if (data[0].toInt() != 0 || data[1].toInt() != 0 || data[2].toInt() != 0) {
            throw IOException("Invalid SOCKS5 UDP response header")
        }
        val addressLength = when (data[3].toInt() and 0xff) {
            1 -> 4
            4 -> 16
            3 -> {
                if (length < 5) throw IOException("Short SOCKS5 domain response")
                (data[4].toInt() and 0xff) + 1
            }
            else -> throw IOException("Invalid SOCKS5 UDP address type")
        }
        val payloadOffset = 4 + addressLength + 2
        if (payloadOffset > length) throw IOException("Truncated SOCKS5 UDP response")
        return data.copyOfRange(payloadOffset, length)
    }

    private fun elapsedMs(started: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
}
