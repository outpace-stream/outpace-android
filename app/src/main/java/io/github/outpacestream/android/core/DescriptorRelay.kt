package io.github.outpacestream.android.core

import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URISyntaxException
import java.net.UnknownHostException

/** One user-provided resolver for the local engine. The token must never appear in diagnostics. */
@ConsistentCopyVisibility
data class DescriptorRelay private constructor(val url: String, internal val token: String) {
    override fun toString(): String = "DescriptorRelay(configured)"

    companion object {
        private const val MAX_URL_BYTES = 8192
        private val bearerToken = Regex("[A-Za-z0-9._~+/-]+=*")
        private val ipNumber = Regex("[0-9]+|0[xX][0-9a-fA-F]*")

        fun validToken(token: String): Boolean =
            token.isEmpty() || (token.length in 16..512 && bearerToken.matches(token))

        fun parse(address: String, token: String): DescriptorRelay? {
            if (!validToken(token)) return null
            val url = address.trim()
            // OUTPACE_RESOLVERS uses commas and whitespace to separate entries and options.
            if (url.any { it == ',' || it.isWhitespace() || it.isISOControl() }) return null
            val uri = try {
                URI(url).parseServerAuthority()
            } catch (_: URISyntaxException) {
                return null
            }
            val host = uri.host ?: return null
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
            if (uri.rawAuthority.endsWith(':') || (uri.port != -1 && uri.port !in 1..65535)) return null
            if ('%' in host) return null // Scoped IPv6 addresses are not supported.
            val asciiUrl = uri.toASCIIString()
            if (asciiUrl.length > MAX_URL_BYTES) return null

            val withoutRootDot = host.removeSuffix(".")
            val literal = when {
                host.startsWith('[') -> {
                    // URI has already validated a bracketed IPv6 literal. This does no DNS lookup.
                    try { InetAddress.getByName(host) } catch (_: UnknownHostException) { return null }
                }
                ipNumber.matches(withoutRootDot.substringAfterLast('.')) -> ipv4(withoutRootDot) ?: return null
                else -> null
            }
            if (literal != null && !allowedRelayAddress(literal)) return null
            when {
                uri.scheme.equals("https", ignoreCase = true) -> Unit
                uri.scheme.equals("http", ignoreCase = true) && isLoopback(host, literal) -> Unit
                else -> return null
            }
            return DescriptorRelay(asciiUrl, token)
        }

        /** The engine's WHATWG URL parser also recognizes non-canonical IPv4 spellings. */
        private fun ipv4(host: String): InetAddress? {
            val parts = host.split('.')
            if (parts.size != 4) return null
            val bytes = ByteArray(4)
            for ((i, part) in parts.withIndex()) {
                val value = part.toIntOrNull() ?: return null
                if (value !in 0..255 || part != value.toString()) return null
                bytes[i] = value.toByte()
            }
            return InetAddress.getByAddress(bytes)
        }

        private fun isLoopback(host: String, literal: InetAddress?): Boolean =
            host.equals("localhost", ignoreCase = true) || (
                literal?.isLoopbackAddress == true && !host.endsWith('.') &&
                    (!host.startsWith('[') || literal is Inet6Address)
                )

        /** Match the literal-address policy in the engine's resolver source parser. */
        private fun allowedRelayAddress(address: InetAddress): Boolean {
            if (address.isAnyLocalAddress || address.isLinkLocalAddress || address.isMulticastAddress) return false
            if (address is Inet6Address) return true
            // Java normalizes IPv4-mapped IPv6 literals to IPv4 addresses.
            val bytes = address.address
            val a = bytes[0].toInt() and 255
            val b = bytes[1].toInt() and 255
            val c = bytes[2].toInt() and 255
            val d = bytes[3].toInt() and 255
            return !(a == 255 && b == 255 && c == 255 && d == 255) &&
                !(a == 192 && b == 0 && c == 2) &&
                !(a == 198 && b == 51 && c == 100) &&
                !(a == 203 && b == 0 && c == 113)
        }
    }
}
