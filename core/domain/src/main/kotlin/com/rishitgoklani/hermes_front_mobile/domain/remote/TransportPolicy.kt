package com.rishitgoklani.hermes_front_mobile.domain.remote

/** Where a host sits, judged from the text alone (names are never resolved: a name can point anywhere). */
enum class HostScope { Loopback, PrivateAddress, Other }

sealed interface TransportVerdict {
    /** TLS (https or wss). */
    data object Secure : TransportVerdict
    /** Plain text that never leaves the phone. */
    data object LoopbackCleartext : TransportVerdict
    /** Plain text to a private address, allowed only because the user switched it on. */
    data object PrivateCleartext : TransportVerdict
    /** Not allowed; [reason] is written for the user. */
    data class Refused(val reason: String) : TransportVerdict

    val allowed: Boolean get() = this !is Refused
}

/**
 * The one rule for where the app may send keys, tokens and tool calls: TLS everywhere, except loopback (never leaves the phone) and,
 * only when the user explicitly turns it on, literal private-network addresses.
 */
object TransportPolicy {
    private val secureSchemes = setOf("https", "wss")
    private val plainSchemes = setOf("http", "ws")

    fun evaluate(scheme: String, host: String, allowPrivateCleartext: Boolean): TransportVerdict {
        val s = scheme.lowercase()
        if (s in secureSchemes) return TransportVerdict.Secure
        if (s !in plainSchemes) return TransportVerdict.Refused("Use an address that starts with https:// or wss://.")
        return when (scope(host)) {
            HostScope.Loopback -> TransportVerdict.LoopbackCleartext
            HostScope.PrivateAddress -> if (allowPrivateCleartext) TransportVerdict.PrivateCleartext
                else TransportVerdict.Refused("Plain $s to a network address is off. Use ${s}s://, or switch on \"Allow unencrypted private network\" if you trust that network.")
            HostScope.Other -> TransportVerdict.Refused("Plain $s is only allowed to this phone or a private IP address. Use ${s}s:// for $host.")
        }
    }

    /** [url] as typed by the user. Rejects user names or passwords inside the address, so secrets are never kept in a URL. */
    fun check(url: String, allowPrivateCleartext: Boolean, schemes: Set<String> = secureSchemes + plainSchemes): TransportVerdict {
        val uri = parse(url) ?: return TransportVerdict.Refused("That is not a complete address. Example: https://my-server.example.com")
        val scheme = uri.scheme.lowercase()
        if (scheme !in schemes) return TransportVerdict.Refused("The address must start with ${schemes.sorted().joinToString(" or ") { "$it://" }}.")
        if (uri.rawUserInfo != null) return TransportVerdict.Refused("Do not put a user name or password in the address.")
        return evaluate(scheme, uri.host, allowPrivateCleartext)
    }

    fun isLoopbackUrl(url: String): Boolean = parse(url)?.let { scope(it.host) == HostScope.Loopback } ?: false

    fun scope(host: String): HostScope {
        val h = host.trim().removePrefix("[").removeSuffix("]").lowercase()
        if (h == "localhost" || h == "::1") return HostScope.Loopback
        ipv4(h)?.let { (a, b) ->
            return when {
                a == 127 -> HostScope.Loopback
                a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254) -> HostScope.PrivateAddress
                a == 100 && b in 64..127 -> HostScope.PrivateAddress // carrier-grade NAT range, which Tailscale uses
                else -> HostScope.Other
            }
        }
        if (':' in h && h.all { it in "0123456789abcdef:%." || it.isLetterOrDigit() }) {
            val first = h.substringBefore(':')
            if (first.length == 4 && (first.startsWith("fc") || first.startsWith("fd") || first.startsWith("fe8") || first.startsWith("fe9") || first.startsWith("fea") || first.startsWith("feb"))) return HostScope.PrivateAddress
        }
        return HostScope.Other
    }

    /** Strict dotted quad only: no octal, hex or short forms, which different libraries read differently. */
    private fun ipv4(h: String): Pair<Int, Int>? {
        val parts = h.split('.')
        if (parts.size != 4) return null
        val n = parts.map { p -> p.takeIf { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) && (it == "0" || !it.startsWith("0")) }?.toInt()?.takeIf { it <= 255 } ?: return null }
        return n[0] to n[1]
    }

    private fun parse(url: String): java.net.URI? = runCatching { java.net.URI(url.trim()) }.getOrNull()?.takeIf { it.scheme != null && !it.host.isNullOrBlank() }
}
