package com.zapret.tv.services

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.zapret.tv.core.DiagnosticStore
import com.zapret.tv.core.NativeEngine
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Проксирует IP-пакеты между TUN-интерфейсом и hev-socks5-tunnel через AF_UNIX SOCK_DGRAM socket pair.
 * Перехватывает UDP:443 (QUIC) и отвечает ICMP Destination Unreachable (Type 3, Code 3),
 * не пропуская пакет в hev-socks5-tunnel. Все остальные пакеты передаёт в hev.
 *
 * Использует Os.socketpair(AF_UNIX, SOCK_DGRAM, 0) для сохранения границ IP-пакетов.
 */
class IcmpTunnelProxy(
    private val context: Context,
    private val tunPfd: ParcelFileDescriptor,
    private val config: String,
    private val ipv6Enabled: Boolean,
    private val blockQuic: Boolean,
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
    private val dnsExecutor = ThreadPoolExecutor(
        2, 2, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(32),
        { task -> Thread(task, "zapret-doh").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()
    )
    private val quic4Blocked = AtomicLong()
    private val quic6Blocked = AtomicLong()
    private val dnsQueries = AtomicLong()
    private val dohSuccess = AtomicLong()
    private val dohFailure = AtomicLong()
    private val dnsFallback = AtomicLong()
    private val ipv6Blocked = AtomicLong()
    private val ipv6Forwarded = AtomicLong()
    private val packetsForwarded = AtomicLong()
    private val dotForwarded = AtomicLong()
    @Volatile private var lastMetricsFlush = 0L

    private var hevThreadRef: Thread? = null

    fun awaitExit() {
        hevThreadRef?.join()
    }

    @Volatile
    private var hevExitCode: Int? = null

    fun start(): Int {
        DiagnosticStore.record(context, "vpn", "packet_pipeline_start", mapOf("phase" to "start", "enabled" to "true"))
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
                // QUIC filtering is performed once, in this Kotlin TUN pump. Do not
                // nest the native SOCK_STREAM blocker around this SOCK_DGRAM packet pipe:
                // SOCK_STREAM destroys packet boundaries.
                NativeEngine.nativeStartTunnel(config, hevFdInt)
            } catch (t: Throwable) {
                Log.e(TAG, "hev tunnel crashed", t)
                -99
            }
            hevExitCode = rc
            flushMetrics(force = true)
            DiagnosticStore.record(context, "vpn", "hev_tunnel_exit", mapOf("code" to rc.toString()))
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

                val ipVersion = (buf[0].toInt() ushr 4) and 0x0F

                // IPv6 is always routed into TUN. If disabled, return ICMPv6
                // No Route so apps can fall back to IPv4. If enabled, only
                // QUIC is rejected and other IPv6 packets use the SOCKS tunnel.
                if (ipVersion == 6 && len >= 40) {
                    if (!ipv6Enabled) {
                        ipv6Blocked.incrementAndGet()
                        Ipv6IcmpInterceptor.sendUnreachable(buf, len, tunOut, code = 0)
                        flushMetrics()
                        continue
                    }
                    if (blockQuic && Ipv6IcmpInterceptor.udpDestinationPort(buf, len) == 443) {
                        quic6Blocked.incrementAndGet()
                        Ipv6IcmpInterceptor.sendUnreachable(buf, len, tunOut, code = 4)
                        flushMetrics()
                        continue
                    }
                    ipv6Forwarded.incrementAndGet()
                }

                // IPv4 packet inspection.
                if (ipVersion == 4 && len >= 20) {
                    val ihl = (buf[0].toInt() and 0x0F) * 4
                    if (ihl >= 20 && len >= ihl) {
                        val protocol = buf[9].toInt() and 0xFF
                        if (protocol == 17 && len >= ihl + 8) { // UDP
                            val dstPort = ((buf[ihl + 2].toInt() and 0xFF) shl 8) or
                                (buf[ihl + 3].toInt() and 0xFF)
                            val fragmentField = ((buf[6].toInt() and 0xFF) shl 8) or
                                (buf[7].toInt() and 0xFF)
                            val firstFragment = (fragmentField and 0x1FFF) == 0

                            // DNS (UDP:53) -> DoH. If DoH fails, forward the
                            // original packet through hev instead of black-holing DNS.
                            if (dstPort == 53 && firstFragment) {
                                dnsQueries.incrementAndGet()
                                val originalPacket = buf.copyOf(len)
                                try {
                                    // DoH runs off the TUN pump so a slow DNS resolver
                                    // cannot pause forwarding of unrelated TCP/UDP packets.
                                    dnsExecutor.execute {
                                        var delivered = false
                                        val dnsPayloadOffset = ihl + 8
                                        val dnsPayloadLen = originalPacket.size - dnsPayloadOffset
                                        if (dnsPayloadLen >= 12 && running) {
                                            try {
                                                val dnsQuery = originalPacket.copyOfRange(dnsPayloadOffset, originalPacket.size)
                                                val dnsResponse = dohClient.resolve(dnsQuery)
                                                if (dnsResponse != null && running) {
                                                    val reply = buildDnsReplyPacket(originalPacket, originalPacket.size, ihl, dnsResponse)
                                                    if (reply != null) {
                                                        synchronized(tunOut) {
                                                            tunOut.write(reply)
                                                            tunOut.flush()
                                                        }
                                                        dohSuccess.incrementAndGet()
                                                        delivered = true
                                                    }
                                                }
                                            } catch (t: Throwable) {
                                                Log.w(TAG, "DoH query failed; falling back to UDP DNS (${t.javaClass.simpleName})")
                                            }
                                        }
                                        if (!delivered && running) {
                                            dohFailure.incrementAndGet()
                                            dnsFallback.incrementAndGet()
                                            try {
                                                synchronized(hevOut) { hevOut.write(originalPacket) }
                                            } catch (t: Throwable) {
                                                DiagnosticStore.record(context, "vpn", "dns_fallback_error", mapOf("exception" to t.javaClass.simpleName))
                                            }
                                        }
                                        flushMetrics()
                                    }
                                } catch (_: RejectedExecutionException) {
                                    dohFailure.incrementAndGet()
                                    dnsFallback.incrementAndGet()
                                    try {
                                        synchronized(hevOut) { hevOut.write(originalPacket) }
                                    } catch (_: Exception) {}
                                }
                                flushMetrics()
                                continue
                            }

                            // QUIC (UDP:443) -> ICMP Port Unreachable.
                            if (blockQuic && dstPort == 443) {
                                QuicIcmpInterceptor.intercept(buf, len, tunOut)
                                quic4Blocked.incrementAndGet()
                                flushMetrics()
                                continue
                            }
                        }

                        // Do not silently discard Private DNS over TLS. Forward
                        // TCP/853 through the same local tunnel and record it.
                        if (protocol == 6 && len >= ihl + 4) {
                            val dstPort = ((buf[ihl + 2].toInt() and 0xFF) shl 8) or
                                (buf[ihl + 3].toInt() and 0xFF)
                            if (dstPort == 853) dotForwarded.incrementAndGet()
                        }
                    }
                }

                // Все остальные пакеты -> hev
                try {
                    synchronized(hevOut) { hevOut.write(buf, 0, len) }
                    packetsForwarded.incrementAndGet()
                    flushMetrics()
                } catch (e: Exception) {
                    DiagnosticStore.record(context, "vpn", "tun_forward_error", mapOf("exception" to e.javaClass.simpleName))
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

    private fun flushMetrics(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastMetricsFlush < 5000L) return
        lastMetricsFlush = now
        DiagnosticStore.saveVpnMetrics(context, mapOf(
            "quic4Blocked" to quic4Blocked.get(),
            "quic6Blocked" to quic6Blocked.get(),
            "dnsQueries" to dnsQueries.get(),
            "dohSuccess" to dohSuccess.get(),
            "dohFailure" to dohFailure.get(),
            "dnsFallback" to dnsFallback.get(),
            "ipv6Blocked" to ipv6Blocked.get(),
            "ipv6Forwarded" to ipv6Forwarded.get(),
            "packetsForwarded" to packetsForwarded.get(),
            "dotForwarded" to dotForwarded.get(),
            "tunnelExitCode" to (hevExitCode ?: -1).toLong()
        ))
    }

    fun stop() {
        running = false
        dnsExecutor.shutdownNow()
        flushMetrics(force = true)
        DiagnosticStore.record(context, "vpn", "packet_pipeline_stop", mapOf("phase" to "stop"))
        tunToHevThread?.interrupt()
        hevToTunThread?.interrupt()
        try { kotlinSidePfd?.close() } catch (_: Throwable) {}
        try { hevSidePfd?.close() } catch (_: Throwable) {}
        try { NativeEngine.nativeStopTunnel() } catch (_: Throwable) {}
    }
}