package com.zapret.tv.core

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import org.json.JSONObject
import java.io.BufferedReader
import java.io.FileInputStream
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One run of the native ByeDPI proxy with a telemetry pipe.
 *
 * The native side blocks in ByeDPI's event loop. stopAndJoin() flips the stop
 * flag, shuts the listener down, and waits for the event reader to drain.
 */
class ProxySession(
    private val args: List<String>,
    private val tag: String = "proxy",
    private val onEvent: ((JSONObject) -> Unit)? = null
) {
    private val pipe: Array<ParcelFileDescriptor> = ParcelFileDescriptor.createPipe()
    private val readPfd: ParcelFileDescriptor = pipe[0]
    private val writePfd: ParcelFileDescriptor = pipe[1]

    private val started = AtomicBoolean(false)
    private val stopped = AtomicBoolean(false)

    @Volatile
    var exitCode: Int? = null
        private set

    @Volatile
    private var proxyThread: Thread? = null

    @Volatile
    private var readerThread: Thread? = null

    fun start(): Boolean {
        if (!started.compareAndSet(false, true)) return false
        DiagnosticsLogger.event("proxy.session.start", "tag=$tag")
        readerThread = Thread({
            try {
                val stream = FileInputStream(readPfd.fileDescriptor)
                val reader = BufferedReader(InputStreamReader(stream, Charsets.UTF_8))
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) continue
                    try {
                        val obj = JSONObject(line)
                        onEvent?.invoke(obj)
                    } catch (_: Exception) {
                        // Ignore malformed/truncated telemetry lines.
                    }
                }
            } catch (t: Exception) {
                DiagnosticsLogger.event("proxy.telemetry.reader.error", "type=${t.javaClass.simpleName}")
            } finally {
                try { readPfd.close() } catch (_: Exception) {}
            }
        }, "zapret-events-$tag").apply {
            isDaemon = true
            start()
        }

        proxyThread = Thread({
            var code = -99
            try {
                code = NativeEngine.nativeStartProxy(args.toTypedArray(), writePfd.fd)
            } catch (t: Throwable) {
                code = -98
                DiagnosticsLogger.event("proxy.native.error", "type=${t.javaClass.simpleName};tag=$tag")
            } finally {
                exitCode = code
                DiagnosticsLogger.event("proxy.native.exit", "code=$code;tag=$tag")
                try { writePfd.close() } catch (_: Exception) {}
            }
        }, "zapret-proxy-$tag").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun isProxyAlive(): Boolean = proxyThread?.isAlive == true

    /** Poll the SOCKS listener until it accepts connections or the proxy dies. */
    fun awaitReady(port: Int, timeoutMs: Long, cancelled: () -> Boolean = { false }): Boolean {
        val startedAt = SystemClock.elapsedRealtime()
        val deadline = startedAt + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (cancelled()) {
                DiagnosticsLogger.event("proxy.ready.cancelled", "tag=$tag")
                return false
            }
            val pt = proxyThread
            if (pt != null && !pt.isAlive) {
                DiagnosticsLogger.event(
                    "proxy.ready.process_exited",
                    "tag=$tag;exitCode=${exitCode ?: "unknown"};elapsedMs=${SystemClock.elapsedRealtime() - startedAt}"
                )
                return false
            }
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress("127.0.0.1", port), 180)
                    DiagnosticsLogger.event(
                        "proxy.ready.success",
                        "tag=$tag;elapsedMs=${SystemClock.elapsedRealtime() - startedAt}"
                    )
                    return true
                }
            } catch (_: Exception) {
            }
            try { Thread.sleep(35) } catch (_: InterruptedException) {
                DiagnosticsLogger.event("proxy.ready.interrupted", "tag=$tag")
                return false
            }
        }
        DiagnosticsLogger.event("proxy.ready.timeout", "tag=$tag;timeoutMs=$timeoutMs")
        return false
    }

    /** Ask the native proxy to stop and wait for its threads to finish. */
    fun stopAndJoin(proxyTimeoutMs: Long = 3000, readerTimeoutMs: Long = 1500) {
        if (!started.get()) return
        if (stopped.compareAndSet(false, true)) {
            try { NativeEngine.nativeStopProxy() } catch (_: Throwable) {}
        }
        val pt = proxyThread
        if (pt != null && pt !== Thread.currentThread()) {
            try { pt.join(proxyTimeoutMs) } catch (_: InterruptedException) {}
            if (pt.isAlive) {
                // Last resort: try again then wait a bit more.
                try { NativeEngine.nativeStopProxy() } catch (_: Throwable) {}
                try { pt.join(1500) } catch (_: InterruptedException) {}
            }
        }
        val rt = readerThread
        if (rt != null && rt !== Thread.currentThread()) {
            try { rt.join(readerTimeoutMs) } catch (_: InterruptedException) {}
        }
    }
}
