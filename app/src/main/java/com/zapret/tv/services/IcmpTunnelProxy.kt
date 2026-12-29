package com.zapret.tv.services

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.zapret.tv.core.NativeEngine
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Проксирует IP-пакеты между TUN-интерфейсом и hev-socks5-tunnel через AF_UNIX SOCK_DGRAM socket pair.
 * Перехватывает UDP:443 (QUIC) и отвечает ICMP Destination Unreachable (Type 3, Code 3),
 * не пропуская пакет в hev-socks5-tunnel. Все остальные пакеты передаёт в hev.
 *
 * Использует Os.socketpair(AF_UNIX, SOCK_DGRAM, 0) для сохранения границ IP-пакетов.
 */
class IcmpTunnelProxy(
    private val tunPfd: ParcelFileDescriptor,
    private val config: String,
    private val onExit: (Int) -> Unit
) {
    companion object {
        private const val TAG = "IcmpTunnelProxy"
        private const val BUF_SIZE = 32767
    }

    private var kotlinSidePfd: ParcelFileDescriptor? = null
    private var hevSidePfd: ParcelFileDescriptor? = null
    private var tunToHevThread: Thread? = null
    private var hevToTunThread: Thread? = null
    @Volatile
    private var running = true

    private val dohClient = DoHClient(socksProxyPort = 1080)

    private var hevThreadRef: Thread? = null

    fun awaitExit() {
        hevThreadRef?.join()
    }

    @Volatile
    private var hevExitCode: Int? = null

    fun start(): Int {
        val fd0 = FileDescriptor()
        val fd1 = FileDescriptor()
        Os.socketpair(OsConstants.AF_UNIX, OsConstants.SOCK_DGRAM, 0, fd0, fd1)

        val ks = ParcelFileDescriptor.dup(fd0)
        val hs = ParcelFileDescriptor.dup(fd1)
        Os.close(fd0)
        Os.close(fd1)

        kotlinSidePfd = ks
        hevSidePfd = hs

        // Увеличиваем буферы
        try {
            Os.setsockoptInt(ks.fileDescriptor, OsConstants.SOL_SOCKET, OsConstants.SO_RCVBUF, 524288)
            Os.setsockoptInt(ks.fileDescriptor, OsConstants.SOL_SOCKET, OsConstants.SO_SNDBUF, 524288)
            Os.setsockoptInt(hs.fileDescriptor, OsConstants.SOL_SOCKET, OsConstants.SO_RCVBUF, 524288)
            Os.setsockoptInt(hs.fileDescriptor, OsConstants.SOL_SOCKET, OsConstants.SO_SNDBUF, 524288)
        } catch (t: Throwable) {
            Log.w(TAG, "setsockopt failed", t)
        }

        // Запускаем hev-socks5-tunnel с detachFd
        val hevFdInt = hs.detachFd()
        val hevThread = Thread({
            val rc = try {
                NativeEngine.nativeStartTunnel(config, hevFdInt) // QUIC уже блокируется выше, в Kotlin TUN-pump
            } catch (t: Throwable) {
                Log.e(TAG, "hev tunnel crashed", t)
                -99
            }
            hevExitCode = rc
            onExit(rc)
        }, "icmp-hev-tunnel").apply { isDaemon = true }
        hevThread.start()

        // Сохраняем ссылку для ожидания
        this.hevThreadRef = hevThread

        // Запускаем два потока перекачки
        startPumpThreads(tunPfd, ks)

        return 0
    }

    private fun startPumpThreads(tunPfd: ParcelFileDescriptor, hevPfd: ParcelFileDescriptor) {
        val tunIn = FileInputStream(tunPfd.fileDescriptor)
        val tunOut = FileOutputStream(tunPfd.fileDescriptor)
        val hevIn = FileInputStream(hevPfd.fileDescriptor)
        val hevOut = FileOutputStream(hevPfd.fileDescriptor)

        // Поток 1: TUN -> фильтр -> hev
        tunToHevThread = Thread({
            val buf = ByteArray(BUF_SIZE)
            while (running) {
                val len = try { tunIn.read(buf) } catch (e: Exception) { break }
                if (len <= 0) continue

                // Проверяем IPv4 UDP
                if (len >= 28 && (buf[0].toInt() ushr 4) == 4) {
                    val ihl = (buf[0].toInt() and 0x0F) * 4
                    if (ihl >= 20 && len >= ihl + 8) {
                        val protocol = buf[9].toInt() and 0xFF
                        if (protocol == 17) { // UDP
                            val dstPort = ((buf[ihl + 2].toInt() and 0xFF) shl 8) or (buf[ihl + 3].toInt() and 0xFF)
                            val dnsPayloadOffset = ihl + 8
                            val dnsPayloadLen = len - dnsPayloadOffset

                            // DNS (UDP:53) -> DoH
                            if (dstPort == 53 && dnsPayloadLen > 0) {
                                Log.d(TAG, "Intercepted DNS query ($dnsPayloadLen bytes) -> DoH")
                                val originalPacket = buf.copyOf(len)
                                val dnsQuery = originalPacket.copyOfRange(dnsPayloadOffset, len)
                                resolveDnsAsync(originalPacket, ihl, dnsQuery, tunOut, hevOut)
                                // Never wait for the remote DoH request on the TUN pump thread.
                                continue
                            }

                            // QUIC (UDP:443) -> ICMP Port Unreachable
                            if (dstPort == 443) {
                                val icmpReply = QuicIcmpInterceptor.intercept(buf, len, tunOut)
                                if (!icmpReply) {
                                    // Fallback: просто не пропускаем
                                }
                                continue
                            }
                        }
                    }
                }

                // TCP/853 (DoT - Private DNS) -> drop to force fallback to UDP:53
                if (len >= 20 && (buf[0].toInt() ushr 4) == 4) {
                    val ihl2 = (buf[0].toInt() and 0x0F) * 4
                    if (ihl2 >= 20 && len >= ihl2) {
                        val protocol2 = buf[9].toInt() and 0xFF
                        if (protocol2 == 6) { // TCP
                            val dstPort2 = ((buf[ihl2 + 2].toInt() and 0xFF) shl 8) or (buf[ihl2 + 3].toInt() and 0xFF)
                            if (dstPort2 == 853) {
                                // Drop DoT packet - force system to fall back to UDP:53
                                Log.d(TAG, "Dropped DoT packet (TCP/853) to force UDP:53 fallback")
                                continue
                            }
                        }
                    }
                }

                // IPv6 -> drop (предотвращает обход TUN по IPv6, где DPI работает иначе)
                if (len >= 40 && (buf[0].toInt() ushr 4) == 6) {
                    Log.d(TAG, "Dropped IPv6 packet (len=$len) - forces IPv4-only traffic")
                    continue
                }

                // Все остальные пакеты -> hev
                try {
                    synchronized(hevOut) {
                        hevOut.write(buf, 0, len)
                    }
                } catch (e: Exception) {
                    break
                }
            }
        }, "TunToHevPump").apply { isDaemon = true }
        tunToHevThread?.start()

        // Поток 2: hev -> TUN
        hevToTunThread = Thread({
            val buf = ByteArray(BUF_SIZE)
            while (running) {
                val len = try { hevIn.read(buf) } catch (e: Exception) { break }
                if (len <= 0) continue
                try {
                    synchronized(tunOut) {
                        tunOut.write(buf, 0, len)
                    }
                } catch (e: Exception) {
                    break
                }
            }
        }, "HevToTunPump").apply { isDaemon = true }
        hevToTunThread?.start()
    }

    /**
     * Resolve DNS off the TUN pump thread so a slow DoH request cannot stall
     * unrelated TCP/UDP packets. The bounded queue prevents unbounded growth;
     * on DoH failure or saturation, preserve the original DNS datagram and let
     * hev/ByeDPI handle it through the configured SOCKS5 UDP path.
     */
    private val dnsExecutor = ThreadPoolExecutor(
        2,
        2,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue<Runnable>(64),
        { task -> Thread(task, "zapret-doh").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()
    )

    private fun resolveDnsAsync(
        originalPacket: ByteArray,
        ihl: Int,
        dnsQuery: ByteArray,
        tunOut: FileOutputStream,
        hevOut: FileOutputStream
    ) {
        val packetLength = originalPacket.size
        try {
            dnsExecutor.execute {
                if (!running) return@execute
                val dnsResponse = dohClient.resolve(dnsQuery)
                if (!running) return@execute

                val reply = dnsResponse?.let {
                    buildDnsReplyPacket(originalPacket, packetLength, ihl, it)
                }
                try {
                    if (reply != null) {
                        synchronized(tunOut) {
                            if (running) tunOut.write(reply)
                        }
                    } else {
                        synchronized(hevOut) {
                            if (running) hevOut.write(originalPacket)
                        }
                    }
                } catch (t: Throwable) {
                    if (running) Log.w(TAG, "Could not deliver asynchronous DNS result", t)
                }
            }
        } catch (_: RejectedExecutionException) {
            Log.w(TAG, "DoH queue is full; forwarding DNS through hev")
            try {
                synchronized(hevOut) {
                    if (running) hevOut.write(originalPacket)
                }
            } catch (t: Throwable) {
                if (running) Log.w(TAG, "Could not forward DNS through hev", t)
            }
        }
    }

    /**
     * Формирует ответный IP+UDP пакет с DNS-ответом (RFC 8484 DoH).
     * Меняет местами src/dst IP и src/dst port, пересчитывает checksums.
     */
    private fun buildDnsReplyPacket(orig: ByteArray, origLen: Int, ihl: Int, dnsResponse: ByteArray): ByteArray? {
        val udpHeaderLen = 8
        val newTotalLen = ihl + udpHeaderLen + dnsResponse.size
        val out = ByteArray(newTotalLen)

        // 1. IP заголовок (копируем из оригинала, меняем src/dst)
        System.arraycopy(orig, 0, out, 0, ihl)
        // Total Length (байты 2-3)
        out[2] = ((newTotalLen ushr 8) and 0xFF).toByte()
        out[3] = (newTotalLen and 0xFF).toByte()
        // Src IP = бывший Dst IP (байты 16..19)
        System.arraycopy(orig, 16, out, 12, 4)
        // Dst IP = бывший Src IP (байты 12..15)
        System.arraycopy(orig, 12, out, 16, 4)
        // Обнуляем и пересчитываем IP checksum (байты 10-11)
        out[10] = 0
        out[11] = 0
        val ipCsum = computeChecksum(out, 0, ihl)
        out[10] = ((ipCsum ushr 8) and 0xFF).toByte()
        out[11] = (ipCsum and 0xFF).toByte()

        // 2. UDP заголовок (смещение ihl)
        val srcPort = ((orig[ihl].toInt() and 0xFF) shl 8) or (orig[ihl + 1].toInt() and 0xFF)
        val dstPort = ((orig[ihl + 2].toInt() and 0xFF) shl 8) or (orig[ihl + 3].toInt() and 0xFF)
        // Swap ports: src=53, dst=original src port
        out[ihl] = (53 shr 8).toByte()
        out[ihl + 1] = (53 and 0xFF).toByte()
        out[ihl + 2] = (srcPort shr 8).toByte()
        out[ihl + 3] = (srcPort and 0xFF).toByte()
        // Length (8 + dns response size)
        val udpLen = 8 + dnsResponse.size
        out[ihl + 4] = (udpLen shr 8).toByte()
        out[ihl + 5] = (udpLen and 0xFF).toByte()
        // Checksum = 0 (optional for IPv4)
        out[ihl + 6] = 0
        out[ihl + 7] = 0

        // 3. DNS response payload
        System.arraycopy(dnsResponse, 0, out, ihl + udpHeaderLen, dnsResponse.size)

        return out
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

    fun stop() {
        running = false
        dnsExecutor.shutdownNow()
        tunToHevThread?.interrupt()
        hevToTunThread?.interrupt()
        try { kotlinSidePfd?.close() } catch (_: Throwable) {}
        try { hevSidePfd?.close() } catch (_: Throwable) {}
        try { NativeEngine.nativeStopTunnel() } catch (_: Throwable) {}
    }
}