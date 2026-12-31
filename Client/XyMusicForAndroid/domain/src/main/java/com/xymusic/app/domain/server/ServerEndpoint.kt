package com.xymusic.app.domain.server

import java.net.IDN
import java.util.Locale

enum class ServerProtocol(val scheme: String, val defaultPort: Int) {
    HTTP("http", 80),
    HTTPS("https", 443),
}

@ConsistentCopyVisibility
data class ServerEndpoint private constructor(val protocol: ServerProtocol, val host: String, val port: Int) {
    val displayValue: String
        get() {
            val renderedHost = if (':' in host) "[$host]" else host
            val renderedPort = if (port == protocol.defaultPort) "" else ":$port"
            return "${protocol.scheme}://$renderedHost$renderedPort"
        }

    companion object {
        fun parse(host: String, port: String, protocol: ServerProtocol = ServerProtocol.HTTPS): ServerEndpoint? {
            val normalizedHost = host.trim()
            val portText = port.trim()
            val parsedPort = portText.takeIf { text -> text.all { it in '0'..'9' } }?.toIntOrNull() ?: return null
            if (parsedPort !in 1..65_535 || !normalizedHost.isValidServerHost()) return null
            val canonicalHost = canonicalHost(normalizedHost) ?: return null
            return ServerEndpoint(protocol, canonicalHost, parsedPort)
        }

        private fun String.isValidServerHost(): Boolean = isNotEmpty() &&
            none(Char::isWhitespace) &&
            !contains('/') &&
            !contains("://")

        private fun canonicalHost(host: String): String? {
            val unbracketed = host.removeSurrounding("[", "]")
            if (unbracketed.contains(':')) {
                val candidate = unbracketed.lowercase(Locale.ROOT)
                return candidate.takeIf { it.isIpv6Literal() }
            }
            if (host != unbracketed) return null
            val asciiHost = try {
                IDN.toASCII(host)
            } catch (_: IllegalArgumentException) {
                return null
            }
            val candidate = asciiHost.lowercase(Locale.ROOT)
            return candidate.takeIf { it.isHostNameOrIpv4() }
        }

        private fun String.isHostNameOrIpv4(): Boolean {
            if (all { it in '0'..'9' || it == '.' } && contains('.')) return isIpv4Literal()
            return isNotEmpty() &&
                all { it.isAsciiLetterOrDigit() || it == '-' || it == '.' || it == '_' } &&
                !startsWith('.') &&
                !contains("..")
        }

        private fun Char.isAsciiLetterOrDigit(): Boolean = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
    }
}
