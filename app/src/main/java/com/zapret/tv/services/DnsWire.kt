package com.zapret.tv.services

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import kotlin.random.Random

/**
 * Minimal DNS wire-format encoder/decoder used by the DoH clients.
 * Only A/AAAA answers are extracted; bounds are validated for every read.
 */
object DnsWire {
    const val TYPE_A = 1
    const val TYPE_AAAA = 28
    private const val CLASS_IN = 1

    fun buildQuery(
        hostname: String,
        type: Int = TYPE_A,
        id: Int = Random.nextInt(0x10000)
    ): ByteArray {
        val name = hostname.trim().trimEnd('.').lowercase()
        require(name.isNotEmpty()) { "empty hostname" }
        require(name.length <= 253) { "hostname too long" }
        val labels = name.split('.')
        require(labels.size <= 127) { "too many labels" }
        val out = ByteArrayOutputStream(32 + name.length)
        fun u16(value: Int) {
            out.write((value ushr 8) and 0xFF)
            out.write(value and 0xFF)
        }
        u16(id and 0xFFFF)
        u16(0x0100) // recursion desired
        u16(1)
        u16(0)
        u16(0)
        u16(0)
        for (label in labels) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            require(bytes.isNotEmpty() && bytes.size <= 63) { "invalid label" }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        u16(type)
        u16(CLASS_IN)
        return out.toByteArray()
    }

    fun parseAddresses(response: ByteArray, includeIpv6: Boolean = false): List<InetAddress> {
        if (response.size < 12) return emptyList()
        val questionCount = readU16(response, 4)
        val answerCount = readU16(response, 6)
        if (questionCount < 0 || answerCount < 0) return emptyList()
        var pos = 12
        repeat(questionCount) {
            pos = skipName(response, pos)
            if (pos < 0 || pos + 4 > response.size) return emptyList()
            pos += 4
        }
        val result = ArrayList<InetAddress>()
        val seen = HashSet<String>()
        repeat(answerCount) {
            pos = skipName(response, pos)
            if (pos < 0 || pos + 10 > response.size) return result
            val type = readU16(response, pos)
            val klass = readU16(response, pos + 2)
            val dataLength = readU16(response, pos + 8)
            if (dataLength < 0) return result
            val dataStart = pos + 10
            val dataEnd = dataStart + dataLength
            if (dataEnd > response.size) return result
            if (klass == CLASS_IN) {
                val expectedLength = when {
                    type == TYPE_A && dataLength == 4 -> 4
                    includeIpv6 && type == TYPE_AAAA && dataLength == 16 -> 16
                    else -> 0
                }
                if (expectedLength > 0) {
                    val address = InetAddress.getByAddress(response.copyOfRange(dataStart, dataEnd))
                    val key = address.hostAddress ?: ""
                    if (seen.add(key)) result.add(address)
                }
            }
            pos = dataEnd
        }
        return result
    }

    private fun readU16(data: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 1 >= data.size) return -1
        return ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
    }

    private fun skipName(data: ByteArray, start: Int): Int {
        var pos = start
        while (pos < data.size) {
            val length = data[pos].toInt() and 0xFF
            when {
                length == 0 -> return pos + 1
                (length and 0xC0) == 0xC0 -> {
                    if (pos + 1 >= data.size) return -1
                    return pos + 2
                }
                (length and 0xC0) != 0 -> return -1
                else -> {
                    pos += 1 + length
                    if (pos > data.size) return -1
                }
            }
        }
        return -1
    }
}
