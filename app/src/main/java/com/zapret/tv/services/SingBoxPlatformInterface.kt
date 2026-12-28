package com.zapret.tv.services

import android.content.Context
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.system.Os
import android.util.Log
import io.nekohasekai.libbox.*
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Реализация PlatformInterface для Android VpnService.
 * Минимальная версия: openTun, autoDetectInterfaceControl, getInterfaces.
 */
class SingBoxPlatformInterface(
    private val vpnService: VpnService,
    private val context: Context
) : PlatformInterface {

    companion object {
        private const val TAG = "SBPlatform"
    }

    override fun openTun(options: TunOptions): Int {
        val builder = vpnService.Builder()
        builder.setSession("Zapret TV (sing-box)")
        builder.addAddress("10.0.0.1", 32)
        builder.addRoute("0.0.0.0", 0)
        builder.setMtu(options.mtu)
        try {
            builder.addDisallowedApplication(context.packageName)
        } catch (_: Throwable) {}

        val pfd = builder.establish() ?: throw IllegalStateException("VPN not created")
        return pfd.detachFd()
    }

    override fun autoDetectInterfaceControl(fd: Int) {
        try {
            vpnService.protect(fd)
        } catch (t: Throwable) {
            Log.w(TAG, "protect failed", t)
        }
    }

    override fun getInterfaces(): NetworkInterfaceIterator {
        val ifaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: emptyList()
        return object : NetworkInterfaceIterator {
            private var index = 0
            override fun hasNext(): Boolean = index < ifaces.size
            override fun next(): io.nekohasekai.libbox.NetworkInterface {
                // Возвращаем заглушку — libbox использует интерфейсы для маршрутизации
                return io.nekohasekai.libbox.NetworkInterface()
            }
        }
    }

    override fun includeAllNetworks(): Boolean = false

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun usePlatformBridge(): Boolean = false

    override fun usePlatformShell(): Boolean = false

    override fun localDNSTransport(): LocalDNSTransport? = null

    override fun createBridge(options: BridgeOptions): BridgeSession? = null

    override fun clearDNSCache() {}

    override fun cancelNotification(tag: String, id: Int) {}

    override fun checkPlatformShell() {}

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {}

    override fun closeNeighborMonitor(listener: NeighborUpdateListener) {}

    override fun findConnectionOwner(protocol: Int, sourceAddress: String, sourcePort: Int, destinationAddress: String, destinationPort: Int): ConnectionOwner? = null

    override fun lookupUser(username: String): PlatformUser? = null

    override fun openShellSession(user: PlatformUser, command: String, env: StringIterator, workDir: String, rows: Int, cols: Int): ShellSession? = null

    override fun readSystemSSHHostKey(): String = ""

    override fun readWIFIState(): WIFIState? = null

    override fun registerMyInterface(name: String) {}

    override fun sendNotification(notification: Notification) {}

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {}

    override fun startNeighborMonitor(listener: NeighborUpdateListener) {}

    override fun tailscaleHostname(): String = ""

    override fun underAppStore(): Boolean = false

    override fun underNetworkExtension(): Boolean = false

    override fun lookupSFTPServer(): String = ""
}