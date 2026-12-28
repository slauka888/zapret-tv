package com.zapret.tv.services

import java.io.FileOutputStream
import java.nio.ByteBuffer

/**
 * Перехватывает исходящий IPv4 UDP-пакет на порт 443 (QUIC) при чтении из TUN
 * и записывает обратно в TUN синтетический ICMP Destination Unreachable (Type 3, Code 3).
 * Это заставляет клиент мгновенно переключаться на TCP/TLS без ожидания таймаута QUIC.
 *
 * RFC 792: ICMP Destination Unreachable состоит из:
 * - нового заголовка IPv4 (20 байт): Src/Dst IP поменяны местами, Protocol=1 (ICMP)
 * - заголовка ICMP (8 байт): Type=3, Code=3, Checksum, Unused (4 нуля)
 * - payload: оригинальный IP-заголовок + первые 8 байт UDP-дейтаграммы
 */
object QuicIcmpInterceptor {

    /**
     * @param packet буфер с прочитанным из TUN пакетом
     * @param length фактическая длина прочитанного пакета
     * @param tunOut поток записи в TUN (FileOutputStream)
     * @return true, если пакет был перехвачен (QUIC заблокирован), иначе false
     */
    fun intercept(packet: ByteArray, length: Int, tunOut: FileOutputStream): Boolean {
        if (length < 28) return false // минимум 20 байт IPv4 + 8 байт UDP

        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version != 4) return false // IPv6 обрабатывается отдельно

        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < 20 || length < ihl + 8) return false

        val protocol = packet[9].toInt() and 0xFF
        if (protocol != 17) return false // 17 = UDP

        val dstPort = ((packet[ihl + 2].toInt() and 0xFF) shl 8) or
                (packet[ihl + 3].toInt() and 0xFF)
        if (dstPort != 443) return false

        val quotedLen = ihl + 8
        val totalIcmpPacketLen = 20 + 8 + quotedLen

        val response = ByteArray(totalIcmpPacketLen)
        val buf = ByteBuffer.wrap(response)

        // 1. Новый заголовок IPv4 (20 байт)
        buf.put(0x45.toByte())               // Version=4, IHL=5
        buf.put(0x00.toByte())               // DSCP/ECN
        buf.putShort(totalIcmpPacketLen.toShort()) // Total Length
        buf.putShort(0x0000.toShort())       // Identification
        buf.putShort(0x4000.toShort())       // Flags (DF) + Fragment Offset
        buf.put(64.toByte())                 // TTL
        buf.put(1.toByte())                  // Protocol=1 (ICMP)
        buf.putShort(0x0000.toShort())       // Header Checksum (заполним ниже)

        // Меняем местами Src IP (байты 12..15) и Dst IP (байты 16..19)
        System.arraycopy(packet, 16, response, 12, 4) // New Src = Old Dst
        System.arraycopy(packet, 12, response, 16, 4) // New Dst = Old Src

        // Контрольная сумма IPv4 заголовка
        val ipChecksum = computeChecksum(response, 0, 20)
        response[10] = (ipChecksum ushr 8).toByte()
        response[11] = (ipChecksum and 0xFF).toByte()

        // 2. Заголовок ICMP (8 байт, смещение 20..27)
        response[20] = 3.toByte()            // Type=3 (Destination Unreachable)
        response[21] = 3.toByte()            // Code=3 (Port Unreachable)
        // response[22..23] = Checksum (заполним после payload)
        // response[24..27] = Unused (уже 0)

        // 3. Payload: оригинальный IP-заголовок + 8 байт UDP
        System.arraycopy(packet, 0, response, 28, quotedLen)

        // Контрольная сумма ICMP
        val icmpChecksum = computeChecksum(response, 20, 8 + quotedLen)
        response[22] = (icmpChecksum ushr 8).toByte()
        response[23] = (icmpChecksum and 0xFF).toByte()

        // 4. Запись обратно в TUN
        synchronized(tunOut) {
            tunOut.write(response)
            tunOut.flush()
        }

        return true
    }

    private fun computeChecksum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        val end = offset + length

        while (i < end - 1) {
            val word = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            sum += word
            i += 2
        }

        if (i < end) {
            sum += (data[i].toInt() and 0xFF) shl 8
        }

        while ((sum ushr 16) != 0L) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }

        return (sum.inv() and 0xFFFF).toInt()
    }
}