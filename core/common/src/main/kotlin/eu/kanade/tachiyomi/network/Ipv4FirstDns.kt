package eu.kanade.tachiyomi.network

import okhttp3.Dns
import java.net.Inet4Address
import java.net.InetAddress

/** Prefer IPv4 exclusively when present so OkHttp 5's Happy Eyeballs never hits dead IPv6 routes. */
internal class Ipv4FirstDns(private val delegate: Dns) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = delegate.lookup(hostname)
        return addresses.filterIsInstance<Inet4Address>().ifEmpty { addresses }
    }
}
