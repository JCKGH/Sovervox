package app.sovervox.assistant.security

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Enforces HTTPS-only for all public destinations while permitting cleartext HTTP for local
 * loopback, RFC 1918 LAN, Tailscale CGNAT (100.64.0.0/10), IPv6 loopback/ULA/link-local, and
 * `.local` / `.lan` / `.home.arpa` / `.internal` hostnames.
 *
 * Android's `network_security_config.xml` cannot express IP ranges or CIDR blocks, so the XML
 * permits cleartext at the OS layer and this network interceptor enforces the real boundary on the
 * resolved remote IP address (preventing DNS-rebinding or public-IP cleartext leaks).
 */
object LocalCleartextPolicy {
    private val LOCAL_HOST_SUFFIXES = listOf(".local", ".lan", ".home.arpa", ".internal")

    fun isLocalHostName(host: String): Boolean {
        val h = host.trim().lowercase().trimEnd('.')
        if (h.isEmpty()) return false
        if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "[::1]") return true
        if (LOCAL_HOST_SUFFIXES.any { h.endsWith(it) }) return true
        return parseNumericIp(h)?.let(::isLocalAddress) ?: false
    }

    fun isLocalAddress(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress) return true
        if (addr is Inet4Address) {
            val b = addr.address
            val o0 = b[0].toInt() and 0xFF
            val o1 = b[1].toInt() and 0xFF
            // RFC 1918: 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16 (also covered by isSiteLocalAddress)
            if (o0 == 10) return true
            if (o0 == 172 && o1 in 16..31) return true
            if (o0 == 192 && o1 == 168) return true
            // RFC 6598 CGNAT / Tailscale 100.64.0.0/10
            if (o0 == 100 && (o1 and 0xC0) == 64) return true
            // Loopback 127.0.0.0/8
            if (o0 == 127) return true
            // Link-local 169.254.0.0/16
            if (o0 == 169 && o1 == 254) return true
            return false
        }
        if (addr is Inet6Address) {
            val b = addr.address
            // IPv6 Unique Local Address fc00::/7 (includes Tailscale fd7a:115c:a1e0::/48)
            val first = b[0].toInt() and 0xFF
            if ((first and 0xFE) == 0xFC) return true
            return false
        }
        return false
    }

    /**
     * Parses a literal IPv4/IPv6 string without triggering DNS resolution.
     */
    internal fun parseNumericIp(raw: String): InetAddress? {
        val s = raw.trim().removePrefix("[").removeSuffix("]")
        if (s.isEmpty()) return null
        // Dotted-quad IPv4 literal
        val v4Parts = s.split('.')
        if (v4Parts.size == 4 && v4Parts.all { it.isNotEmpty() && it.all(Char::isDigit) }) {
            val octets = ByteArray(4)
            for (i in 0..3) {
                val v = v4Parts[i].toIntOrNull() ?: return null
                if (v !in 0..255) return null
                octets[i] = v.toByte()
            }
            return runCatching { InetAddress.getByAddress(octets) }.getOrNull()
        }
        // IPv6 literal (must contain ':' and only hex / ':' / '.')
        if (':' in s && s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) {
            return runCatching { InetAddress.getByName(s) }.getOrNull()
        }
        return null
    }

    fun requireAllowed(url: HttpUrl, resolvedRemote: InetAddress?) {
        if (url.isHttps) return
        val host = url.host
        if (resolvedRemote != null) {
            if (!isLocalAddress(resolvedRemote)) {
                throw IOException(
                    "Cleartext HTTP to $host (${resolvedRemote.hostAddress}) is blocked. Use HTTPS for public servers, or a private LAN/Tailscale/loopback address for local HTTP.",
                )
            }
            return
        }
        // Application-level fallback when no resolved socket address is available yet
        val numeric = parseNumericIp(host)
        if (numeric != null && !isLocalAddress(numeric)) {
            throw IOException(
                "Cleartext HTTP to $host is blocked. Use HTTPS for public servers, or a private LAN/Tailscale/loopback address for local HTTP.",
            )
        }
    }

    /**
     * Application interceptor: rejects obviously public numeric IPs before DNS/connect.
     */
    val appInterceptor: Interceptor = Interceptor { chain ->
        val req = chain.request()
        if (!req.url.isHttps) {
            val host = req.url.host
            val numeric = parseNumericIp(host)
            if (numeric != null) {
                if (!isLocalAddress(numeric)) {
                    throw IOException(
                        "Cleartext HTTP to $host is blocked. Use HTTPS for public servers, or a private LAN/Tailscale/loopback address for local HTTP.",
                    )
                }
            } else if (!isLocalHostName(host)) {
                // Verify DNS resolution before OkHttp even opens a TCP socket to a public host.
                val resolved = runCatching { InetAddress.getAllByName(host) }.getOrNull()
                if (resolved != null && resolved.isNotEmpty() && resolved.any { !isLocalAddress(it) }) {
                    throw IOException(
                        "Cleartext HTTP to $host is blocked. Use HTTPS for public servers, or a private LAN/Tailscale/loopback address for local HTTP.",
                    )
                }
            }
        }
        chain.proceed(req)
    }

    /**
     * Network interceptor: checks the actual resolved peer IP address before writing any HTTP
     * bytes (guards against DNS rebinding and catches any hostname that resolved to a public IP).
     */
    val networkInterceptor: Interceptor = Interceptor { chain ->
        val req = chain.request()
        if (!req.url.isHttps) {
            val remote = chain.connection()?.route()?.socketAddress?.address
                ?: throw IOException("Cleartext HTTP to ${req.url.host} blocked: unable to verify peer address.")
            requireAllowed(req.url, remote)
        }
        chain.proceed(req)
    }
}
