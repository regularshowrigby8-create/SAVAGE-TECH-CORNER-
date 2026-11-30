package dev.nova.tv.data.remote

import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException

/** Reuse the configured resolver, but never connect to its private/local answers. */
class PublicDns(private val delegate: Dns) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname).filter(UrlSafety::isPublicAddress)
        if (addresses.isEmpty()) throw UnknownHostException("no public address for $hostname")
        return addresses
    }
}
