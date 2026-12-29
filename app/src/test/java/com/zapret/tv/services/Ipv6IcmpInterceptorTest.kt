package com.zapret.tv.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

class Ipv6IcmpInterceptorTest {
    @Test
    fun readsUdpPortFromBasicIpv6Packet() {
        val packet = ipv6UdpPacket(443)
        assertEquals(443, Ipv6IcmpInterceptor.udpDestinationPort(packet, packet.size))
        assertEquals(53, Ipv6IcmpInterceptor.udpDestinationPort(ipv6UdpPacket(53), 48))
    }

    @Test
    fun readsUdpPortAfterHopByHopExtensionHeader() {
        val packet = ByteArray(56)
        packet[0] = 0x60
        packet[5] = 16
        packet[6] = 0 // Hop-by-Hop Options
        packet[40] = 17 // UDP follows extension
        packet[41] = 0 // 8-byte extension header
        packet[48] = 0x30
        packet[49] = 0x39
        packet[50] = 0x01
        packet[51] = 0xBB.toByte() // 443
        packet[53] = 8
        assertEquals(443, Ipv6IcmpInterceptor.udpDestinationPort(packet, packet.size))
    }

    @Test
    fun ignoresNonInitialIpv6Fragments() {
        val packet = ByteArray(56)
        packet[0] = 0x60
        packet[5] = 16
        packet[6] = 44 // Fragment header
        packet[40] = 17 // UDP follows
        packet[42] = 0
        packet[43] = 8 // non-zero fragment offset
        packet[50] = 0x01
        packet[51] = 0xBB.toByte()
        assertNull(Ipv6IcmpInterceptor.udpDestinationPort(packet, packet.size))
    }

    @Test
    fun createsIcmpv6PortUnreachableResponse() {
        val packet = ipv6UdpPacket(443)
        val file = File.createTempFile("zapret-ipv6", ".bin")
        try {
            FileOutputStream(file).use { output ->
                assertTrue(Ipv6IcmpInterceptor.sendUnreachable(packet, packet.size, output, code = 4))
            }
            val response = file.readBytes()
            assertEquals(1, response[40].toInt() and 0xFF) // Destination Unreachable
            assertEquals(4, response[41].toInt() and 0xFF) // Port Unreachable
            assertEquals(6, (response[0].toInt() ushr 4) and 0x0F)
            assertTrue((response[42].toInt() or response[43].toInt()) != 0)
        } finally {
            file.delete()
        }
    }

    @Test
    fun doesNotAnswerMulticastDestination() {
        val packet = ipv6UdpPacket(443)
        packet[24] = 0xFF.toByte()
        val file = File.createTempFile("zapret-ipv6", ".bin")
        try {
            FileOutputStream(file).use { output ->
                assertFalse(Ipv6IcmpInterceptor.sendUnreachable(packet, packet.size, output, code = 4))
            }
            assertEquals(0L, file.length())
        } finally {
            file.delete()
        }
    }

    private fun ipv6UdpPacket(destinationPort: Int): ByteArray {
        return ByteArray(48).apply {
            this[0] = 0x60
            this[5] = 8
            this[6] = 17 // UDP
            this[7] = 64
            this[8] = 0xFD.toByte()
            this[23] = 1
            this[24] = 0x20
            this[25] = 1
            this[39] = 1
            this[40] = 0x30
            this[41] = 0x39
            this[42] = ((destinationPort ushr 8) and 0xFF).toByte()
            this[43] = (destinationPort and 0xFF).toByte()
            this[45] = 8
        }
    }
}
