package com.zapret.tv.services

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.InetAddress

class DnsWireTest {
    @Test
    fun buildsStandardRecursiveAQuery() {
        val query = DnsWire.buildQuery("www.youtube.com", id = 0x1234)
        assertEquals(0x12, query[0].toInt() and 0xFF)
        assertEquals(0x34, query[1].toInt() and 0xFF)
        assertEquals(0x01, query[2].toInt() and 0xFF)
        assertEquals(0x00, query[3].toInt() and 0xFF)
        assertEquals(1, query[5].toInt() and 0xFF)
        val expectedName = byteArrayOf(
            3, 'w'.code.toByte(), 'w'.code.toByte(), 'w'.code.toByte(),
            7, 'y'.code.toByte(), 'o'.code.toByte(), 'u'.code.toByte(), 't'.code.toByte(),
            'u'.code.toByte(), 'b'.code.toByte(), 'e'.code.toByte(),
            3, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0
        )
        assertArrayEquals(expectedName, query.copyOfRange(12, 12 + expectedName.size))
        val tail = 12 + expectedName.size
        assertEquals(0, query[tail].toInt())
        assertEquals(1, query[tail + 1].toInt())
        assertEquals(1, query[tail + 3].toInt())
    }

    @Test
    fun parsesCompressedAndUncompressedARecords() {
        val response = response(
            answers = listOf(
                Answer(1, byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34)),
                Answer(1, byteArrayOf(142.toByte(), 251.toByte(), 156.toByte(), 4)),
                Answer(28, ByteArray(16) { 0x20 })
            )
        )
        val addresses = DnsWire.parseAddresses(response)
        assertEquals(2, addresses.size)
        assertEquals(InetAddress.getByName("93.184.216.34"), addresses[0])
        assertEquals(InetAddress.getByName("142.251.156.4"), addresses[1])
    }

    @Test
    fun includesIpv6OnlyWhenRequested() {
        val response = response(
            answers = listOf(
                Answer(1, byteArrayOf(1, 2, 3, 4)),
                Answer(28, byteArrayOf(0x20, 0x01, 0x0d, 0xb8.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1))
            )
        )
        assertEquals(1, DnsWire.parseAddresses(response, includeIpv6 = false).size)
        assertEquals(2, DnsWire.parseAddresses(response, includeIpv6 = true).size)
    }

    @Test
    fun malformedResponsesReturnEmptyWithoutThrowing() {
        val response = response(answers = listOf(Answer(1, byteArrayOf(1, 2, 3, 4))))
        assertTrue(DnsWire.parseAddresses(ByteArray(0)).isEmpty())
        assertTrue(DnsWire.parseAddresses(response.copyOf(10)).isEmpty())
        assertTrue(DnsWire.parseAddresses(response.copyOf(response.size - 2)).isEmpty())
        val badLabel = response.copyOf()
        badLabel[12] = 0x40
        assertTrue(DnsWire.parseAddresses(badLabel).isEmpty())
    }

    private data class Answer(val type: Int, val rdata: ByteArray)

    private fun response(answers: List<Answer>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(0x12); out.write(0x34)
        out.write(0x81); out.write(0x80)
        out.write(0x00); out.write(0x01)
        out.write(0x00); out.write(answers.size)
        out.write(0x00); out.write(0x00)
        out.write(0x00); out.write(0x00)
        // question: www.youtube.com
        val labels = listOf("www", "youtube", "com")
        for (label in labels) {
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0)
        out.write(0); out.write(1)
        out.write(0); out.write(1)
        for ((index, answer) in answers.withIndex()) {
            if (index % 2 == 0) {
                out.write(0xC0); out.write(0x0C)
            } else {
                for (label in labels) {
                    out.write(label.length)
                    out.write(label.toByteArray(Charsets.US_ASCII))
                }
                out.write(0)
            }
            out.write(0); out.write(answer.type)
            out.write(0); out.write(1)
            out.write(0); out.write(0); out.write(0); out.write(60)
            out.write(0); out.write(answer.rdata.size)
            out.write(answer.rdata)
        }
        return out.toByteArray()
    }
}
