package com.rishitgoklani.hermes_front_mobile.data.remote

import com.rishitgoklani.hermes_front_mobile.domain.remote.TransportPolicy
import com.rishitgoklani.hermes_front_mobile.domain.remote.TransportRefused
import com.rishitgoklani.hermes_front_mobile.domain.remote.TransportVerdict
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.Proxy

/**
 * The enforcement point for [TransportPolicy] on every request that carries a Hermes key or bridge token. It judges the address OkHttp
 * will really dial, never follows redirects, and never sends cleartext through a proxy.
 *
 * Private-network cleartext: the platform's network security config only lets the app speak cleartext to loopback names, and it cannot
 * express "private addresses, if the user said so". Rather than opening cleartext for the whole app, such a request (and only that one) is
 * addressed as `localhost`, resolved to the literal private address the policy approved, with the real Host header kept.
 */
object SecureRoute {
    data class Prepared(val client: OkHttpClient, val request: Request)

    fun prepare(
        base: OkHttpClient, request: Request, allowPrivateCleartext: Boolean,
        literal: (String) -> InetAddress = { InetAddress.getByName(it) },
    ): Prepared {
        val url = request.url
        val client = base.newBuilder().followRedirects(false).followSslRedirects(false)
        return when (val verdict = TransportPolicy.evaluate(url.scheme, url.host, allowPrivateCleartext)) {
            is TransportVerdict.Refused -> throw TransportRefused(verdict.reason)
            TransportVerdict.Secure -> Prepared(client.build(), request)
            TransportVerdict.LoopbackCleartext -> Prepared(client.proxy(Proxy.NO_PROXY).build(), request)
            TransportVerdict.PrivateCleartext -> {
                // A literal address (the policy accepts nothing else here), so nothing is looked up on the network.
                val address = literal(url.host)
                val host = (if (':' in url.host) "[${url.host}]" else url.host) + ":" + url.port
                Prepared(
                    client.proxy(Proxy.NO_PROXY).dns(Pinned(address)).build(),
                    request.newBuilder().url(url.newBuilder().host(ALIAS).build()).header("Host", host).build(),
                )
            }
        }
    }

    internal const val ALIAS = "localhost"

    private data class Pinned(val address: InetAddress) : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            if (hostname == ALIAS) listOf(InetAddress.getByAddress(ALIAS, address.address)) else Dns.SYSTEM.lookup(hostname)
    }
}
