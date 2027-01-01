package dev.nova.tv.data.remote

import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/**
 * Sets `TCP_NODELAY = true` on every created socket to eliminate Nagle's
 * algorithm latency on HLS segment requests and JSON API handshakes
 * (adapted from NuvioMedia/NuvioTV `NoDelaySocketFactory`).
 */
object NoDelaySocketFactory : SocketFactory() {
    private val delegate: SocketFactory = getDefault()

    private fun configure(socket: Socket): Socket = socket.apply {
        runCatching { tcpNoDelay = true }
    }

    override fun createSocket(): Socket = configure(delegate.createSocket())

    override fun createSocket(host: String, port: Int): Socket =
        configure(delegate.createSocket(host, port))

    override fun createSocket(
        host: String,
        port: Int,
        localHost: InetAddress,
        localPort: Int
    ): Socket = configure(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(address: InetAddress, port: Int): Socket =
        configure(delegate.createSocket(address, port))

    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int
    ): Socket = configure(delegate.createSocket(address, port, localAddress, localPort))
}
