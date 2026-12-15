package com.camhub

import android.content.Context
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

data class DiscoveredDevice(
    val name: String,
    val address: String,
    val protocol: String,
    val endpoint: String?,
    val stableId: String? = null
)

private data class DiscoveryReply(
    val address: String,
    val payload: ByteArray
)

class DeviceScanner(private val context: Context) {
    suspend fun scan(onDevice: (DiscoveredDevice) -> Unit): Int = withContext(Dispatchers.IO) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val multicastLock = wifi.createMulticastLock("cam-hub-discovery")
        multicastLock.setReferenceCounted(true)
        multicastLock.acquire()

        val found = linkedMapOf<String, DiscoveredDevice>()
        try {
            coroutineScope {
                val ssdp = async { probeSsdp(found, onDevice) }
                val onvif = async { probeOnvif(found, onDevice) }
                ssdp.await()
                onvif.await()
            }
        } finally {
            multicastLock.release()
        }
        found.size
    }

    private fun probeSsdp(
        found: MutableMap<String, DiscoveredDevice>,
        onDevice: (DiscoveredDevice) -> Unit
    ) {
        val request = """
            M-SEARCH * HTTP/1.1\r
            HOST: 239.255.255.250:1900\r
            MAN: "ssdp:discover"\r
            MX: 2\r
            ST: ssdp:all\r
            \r
        """.trimIndent().replace("\n", "\r\n")

        val replies = receiveReplies(1900, InetAddress.getByName("239.255.255.250"), request.toByteArray())
        replies.forEach { reply ->
            val headers = parseHttpHeaders(reply.payload)
            val server = headers["SERVER"] ?: headers["ST"] ?: "UPnP device"
            val endpoint = headers["LOCATION"]
            val device = DiscoveredDevice(
                name = server.trim().ifEmpty { "UPnP device" },
                address = reply.address,
                protocol = "SSDP",
                endpoint = endpoint,
                stableId = headers["USN"]?.substringBefore("::")?.trim()
            )
            addFound(found, device, onDevice)
        }
    }

    private fun probeOnvif(
        found: MutableMap<String, DiscoveredDevice>,
        onDevice: (DiscoveredDevice) -> Unit
    ) {
        val messageId = "uuid:${UUID.randomUUID()}"
        val probe = """
            <?xml version="1.0" encoding="UTF-8"?>
            <e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope"
              xmlns:w="http://schemas.xmlsoap.org/ws/2005/04/discovery"
              xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery">
              <e:Header>
                <w:MessageID>$messageId</w:MessageID>
                <w:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>
                <w:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action>
              </e:Header>
              <e:Body><w:Probe/></e:Body>
            </e:Envelope>
        """.trimIndent().replace("\n", "")

        val replies = receiveReplies(3702, InetAddress.getByName("239.255.255.250"), probe.toByteArray())
        replies.forEach { reply ->
            val text = reply.payload.toString(Charsets.UTF_8)
            val xAddrs = Regex("""(?:XAddrs|xAddrs)[^>]*>([^<]+)""").find(text)
                ?.groupValues?.get(1)
                ?.split(Regex("\\s+"))
                ?.firstOrNull()
            val stableId = Regex(
                """<(?:\w+:)?EndpointReference\b[\s\S]*?<(?:\w+:)?Address\b[^>]*>([^<]+)""",
                RegexOption.IGNORE_CASE
            ).find(text)?.groupValues?.get(1)?.trim()
            val device = DiscoveredDevice(
                name = "ONVIF camera",
                address = reply.address,
                protocol = "ONVIF",
                endpoint = xAddrs,
                stableId = stableId
            )
            addFound(found, device, onDevice)
        }
    }

    private fun receiveReplies(port: Int, multicastAddress: InetAddress, payload: ByteArray): List<DiscoveryReply> {
        val replies = mutableListOf<DiscoveryReply>()
        DatagramSocket().use { socket ->
            socket.soTimeout = 500
            socket.broadcast = true
            socket.send(DatagramPacket(payload, payload.size, multicastAddress, port))
            socket.send(DatagramPacket(payload, payload.size, InetAddress.getByName("255.255.255.255"), port))

            val deadline = System.currentTimeMillis() + 3500
            val buffer = ByteArray(8192)
            while (System.currentTimeMillis() < deadline) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    replies += DiscoveryReply(
                        packet.address.hostAddress ?: "Unknown",
                        packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
                    )
                } catch (_: java.net.SocketTimeoutException) {
                    break
                } catch (_: Exception) {
                    break
                }
            }
        }
        return replies
    }

    private fun parseHttpHeaders(reply: ByteArray): Map<String, String> {
        val text = reply.toString(Charsets.UTF_8)
        return text.lineSequence()
            .drop(1)
            .map { it.split(':', limit = 2) }
            .filter { it.size == 2 }
            .associate { it[0].trim().uppercase() to it[1].trim() }
    }

    private fun addFound(
        found: MutableMap<String, DiscoveredDevice>,
        device: DiscoveredDevice,
        onDevice: (DiscoveredDevice) -> Unit
    ) {
        val key = "${device.address}|${device.protocol}|${device.endpoint.orEmpty()}"
        synchronized(found) {
            if (found.putIfAbsent(key, device) == null) {
                onDevice(device)
            }
        }
    }
}
