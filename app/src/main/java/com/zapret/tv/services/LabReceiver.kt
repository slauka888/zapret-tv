package com.zapret.tv.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.zapret.tv.BuildConfig
import com.zapret.tv.core.AppController
import com.zapret.tv.core.isSuccessfulHttpProbe
import com.zapret.tv.core.ProxySession
import com.zapret.tv.data.Strategy
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext

/**
 * Debug-only diagnostics: test an arbitrary ByeDPI args string against a set
 * of HTTPS targets and log the result under the "ZapretTV-Lab" tag.
 *
 * adb shell am broadcast -a com.zapret.tv.LAB_PROBE --es b64 <base64(args)> [--es host "h1,h2"]
 */
class LabReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "ZapretTV-Lab"
        const val ACTION = "com.zapret.tv.LAB_PROBE"
        private const val PORT = 10901
        private val sslFactory = SSLContext.getInstance("TLS").apply { init(null, null, null) }.socketFactory
        private val defaultTargets = listOf(
            "https://www.youtube.com/",
            "https://youtube.com/",
            "https://youtubei.googleapis.com/",
            "https://yt3.ggpht.com/",
            "https://redirector.googlevideo.com/generate_204",
            "https://rr1---sn-4axm-n8vs.googlevideo.com/generate_204"
        )
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (!BuildConfig.DEBUG) return
        if (intent.action != ACTION) return
        val b64 = intent.getStringExtra("b64") ?: return
        val args = try {
            String(Base64.decode(b64, Base64.NO_WRAP), Charsets.UTF_8).trim()
        } catch (_: Exception) {
            return
        }
        val timeout = intent.getIntExtra("timeout", 6000).coerceIn(1000, 12000)
        val host = intent.getStringExtra("host")
        val targets = if (!host.isNullOrBlank()) {
            host.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                .map { if (it.startsWith("http")) it else "https://$it/" }
        } else defaultTargets
        val pending = goAsync()
        Thread({
            val started = SystemClock.elapsedRealtime()
            val session = ProxySession(
                AppController.strategies.resolveArgs(Strategy("lab", "lab", args), PORT, "127.0.0.1"),
                tag = "lab"
            )
            try {
                session.start()
                val ready = session.awaitReady(PORT, 2600)
                if (!ready) {
                    Log.d(TAG, "LAB ready=false args='$args'")
                    return@Thread
                }
                Log.d(TAG, "LAB start args='$args' timeout=$timeout")
                var okCount = 0
                for (t in targets) {
                    val url = try { URL(t) } catch (_: Exception) { continue }
                    val t0 = SystemClock.elapsedRealtime()
                    var conn: HttpURLConnection? = null
                    try {
                        conn = url.openConnection(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", PORT))) as HttpURLConnection
                        if (conn is HttpsURLConnection) conn.sslSocketFactory = sslFactory
                        conn.connectTimeout = timeout
                        conn.readTimeout = timeout
                        conn.instanceFollowRedirects = false
                        conn.useCaches = false
                        conn.setRequestProperty("Connection", "close")
                        conn.setRequestProperty("Accept-Encoding", "identity")
                        conn.setRequestProperty("Accept", "*/*")
                        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 9; TV) AppleWebKit/537.36")
                        val code = conn.responseCode
                        val declared = conn.contentLengthLong
                        var actual = 0L
                        val limit = when {
                            code !in 200..299 -> 0L
                            code == 204 || code == 205 -> 0L
                            declared > 0L -> minOf(declared, 256 * 1024L)
                            declared < 0L -> 64 * 1024L
                            else -> 0L
                        }
                        if (limit > 0L) {
                            conn.inputStream.use { stream ->
                                val buffer = ByteArray(8192)
                                while (actual < limit) {
                                    val read = stream.read(buffer, 0, minOf(buffer.size.toLong(), limit - actual).toInt())
                                    if (read < 0) break
                                    actual += read
                                }
                            }
                        }
                        val ok = isSuccessfulHttpProbe(code, declared, actual)
                        val ms = (SystemClock.elapsedRealtime() - t0).toInt()
                        if (ok) okCount++
                        Log.d(TAG, "  ${if (ok) "OK" else "FAIL"} ${url.host} http=$code body=$actual declared=$declared ${ms}ms")
                    } catch (e: Throwable) {
                        val ms = (SystemClock.elapsedRealtime() - t0).toInt()
                        val msg = (e.message ?: e.javaClass.simpleName).lineSequence().firstOrNull()?.take(90)
                        Log.d(TAG, "  FAIL ${url.host} ${ms}ms ${e.javaClass.simpleName}: $msg")
                    } finally {
                        try { conn?.disconnect() } catch (_: Exception) {}
                    }
                }
                Log.d(TAG, "LAB done ok=$okCount/${targets.size} total=${SystemClock.elapsedRealtime() - started}ms args='$args'")
            } catch (t: Throwable) {
                Log.d(TAG, "LAB error ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                try { session.stopAndJoin() } catch (_: Throwable) {}
                try { pending.finish() } catch (_: Throwable) {}
            }
        }, "zapret-lab").start()
    }
}
