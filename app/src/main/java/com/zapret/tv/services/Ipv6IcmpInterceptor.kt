package com.zapret.tv.services

/**
 * Minimal IPv6 handling for the VPN TUN pump.
 *
 * When IPv6 is disabled, packets receive ICMPv6 Destination Unreachable /
 * No Route (Type 1, Code 0) so applications can fall back to IPv4. When IPv6
 * is enabled, UDP/443 receives Port Unreachable (Type 1, Code 4) to reject
 * QUIC while ordinary IPv6 TCP/UDP is passed to the SOCKS tunnel.
 */
object Ipv6IcmpInterceptor {
    private const val IPV6_HEADER_SIZE = 40
    private const val ICMPV6_HEADER_SIZE = 8
    private const val ICMPV6_NEXT_HEADER = 58
    private const val UDP_NEXT_HEADER = 17

    fun udpDestinationPort(packet: ByteArray, length: Int): Int? {
        val transport = findTransport(packet, length) ?: return null
        if (transport.protocol != UDP_NEXT_HEADER || length < transport.offset + 8) return null
        return ((packet[transport.offset + 2].toInt() and 0xFF) shl 8) or
            (packet[transport.offset + 3].toInt() and 0xFF)
    }

    /**
     * Writes an ICMPv6 error into the TUN. The quoted packet is capped so the
     * complete response never exceeds IPv6's 1280-byte minimum MTU.
     */
    fun sendUnreachable(packet: ByteArray, length: Int, tunOut: java.io.FileOutputStream, code: Int): Boolean {
        if (length < IPV6_HEADER_SIZE) return false
        if (((packet[0].toInt() ushr 4) and 0x0F) != 6) return false

        // ICMPv6 errors must not generate more ICMPv6 errors.
        val transport = findTransport(packet, length)
        if (transport?.protocol == ICMPV6_NEXT_HEADER &&
            length > transport.offset &&
            (packet[transport.offset].toInt() and 0xFF) < 128
        ) return false

        // Never send errors in response to multicast destinations.
        if ((packet[24].toInt() and 0xFF) == 0xFF) return false

        val quoteLength = minOf(length, 1232)
        val icmpLength = ICMPV6_HEADER_SIZE + quoteLength
        val response = ByteArray(IPV6_HEADER_SIZE + icmpLength)

        response[0] = 0x60
        response[4] = ((icmpLength ushr 8) and 0xFF).toByte()
        response[5] = (icmpLength and 0xFF).toByte()
        response[6] = ICMPV6_NEXT_HEADER.toByte()
        response[7] = 64
        // The ICMPv6 source is the original destination; its destination is the original source.
        System.arraycopy(packet, 24, response, 8, 16)
        System.arraycopy(packet, 8, response, 24, 16)

        response[40] = 1 // Destination Unreachable
        response[41] = code.coerceIn(0, 7).toByte()
        System.arraycopy(packet, 0, response, 48, quoteLength)

        val pseudoAndMessage = ByteArray(40 + icmpLength)
        System.arraycopy(response, 8, pseudoAndMessage, 0, 32)
        pseudoAndMessage[35] = ((icmpLength ushr 24) and 0xFF).toByte()
        pseudoAndMessage[36] = ((icmpLength ushr 16) and 0xFF).toByte()
        pseudoAndMessage[37] = ((icmpLength ushr 8) and 0xFF).toByte()
        pseudoAndMessage[38] = (icmpLength and 0xFF).toByte()
        pseudoAndMessage[39] = ICMPV6_NEXT_HEADER.toByte()
        System.arraycopy(response, 40, pseudoAndMessage, 40, icmpLength)
        val checksum = internetChecksum(pseudoAndMessage)
        response[42] = (checksum ushr 8).toByte()
        response[43] = checksum.toByte()

        return try {
            synchronized(tunOut) {
                tunOut.write(response)
                tunOut.flush()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private data class Transport(val protocol: Int, val offset: Int)

    private fun findTransport(packet: ByteArray, length: Int): Transport? {
        if (length < IPV6_HEADER_SIZE || ((packet[0].toInt() ushr 4) and 0x0F) != 6) return null
        var next = packet[6].toInt() and 0xFF
        var offset = IPV6_HEADER_SIZE
        var steps = 0
        while (steps++ < 8) {
            when (next) {
                0, 43, 60, 135, 139, 140 -> {
                    if (length < offset + 2) return null
                    val following = packet[offset].toInt() and 0xFF
                    val extensionLength = ((packet[offset + 1].toInt() and 0xFF) + 1) * 8
                    if (length < offset + extensionLength) return null
                    next = following
                    offset += extensionLength
                }
                44 -> {
                    if (length < offset + 8) return null
                    val following = packet[offset].toInt() and 0xFF
                    val fragment = ((packet[offset + 2].toInt() and 0xFF) shl 8) or
                        (packet[offset + 3].toInt() and 0xFF)
                    // Non-initial fragments do not contain the UDP header.
                    if ((fragment and 0xFFF8) != 0) return null
                    next = following
                    offset += 8
                }
                51 -> {
                    if (length < offset + 2) return null
                    val following = packet[offset].toInt() and 0xFF
                    val extensionLength = ((packet[offset + 1].toInt() and 0xFF) + 2) * 4
                    if (length < offset + extensionLength) return null
                    next = following
                    offset += extensionLength
                }
                else -> return Transport(next, offset)
            }
        }
        return null
    }

    private fun internetChecksum(data: ByteArray): Int {
        var sum = 0L
        var i = 0
        while (i + 1 < data.size) {
            sum += ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < data.size) sum += (data[i].toInt() and 0xFF) shl 8
        while ((sum ushr 16) != 0L) sum = (sum and 0xFFFF) + (sum ushr 16)
        return (sum.inv() and 0xFFFF).toInt()
    }
}
