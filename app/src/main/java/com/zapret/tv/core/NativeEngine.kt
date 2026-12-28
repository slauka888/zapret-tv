package com.zapret.tv.core

object NativeEngine {
    init {
        System.loadLibrary("zapret")
    }

    external fun nativeStartProxy(args: Array<String>, eventFd: Int): Int
    external fun nativeStopProxy(): Int
    external fun nativeStartTunnel(config: String, fd: Int): Int
    external fun nativeStartTunnelWithQuicBlock(config: String, tunFd: Int, blockQuic: Int): Int
    external fun nativeStopTunnel(): Int

    fun tunnelConfig(port: Int): String = buildString {
        append("tunnel:\n")
        append("  mtu: 8500\n")
        append("misc:\n")
        append("  task-stack-size: 81920\n")
        append("socks5:\n")
        append("  address: 127.0.0.1\n")
        append("  port: ").append(port).append("\n")
        append("  udp: udp\n")
    }
}
