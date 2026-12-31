package com.xymusic.app.domain.server

/** Syntax only. Validation must never ask the platform resolver to perform a lookup. */
fun isIpAddress(ip: String): Boolean {
    val address = ip.trim()
    return if (':' in address) address.isIpv6Literal() else address.isIpv4Literal()
}

internal fun String.isIpv4Literal(): Boolean {
    if (length !in 7..15) return false
    val octets = split('.')
    return octets.size == 4 &&
        octets.all { octet ->
            octet.length in 1..3 &&
                octet.all { it in '0'..'9' } &&
                octet.toInt() <= 255
        }
}

internal fun String.isIpv6Literal(): Boolean {
    if (length !in 2..45) return false
    val halves = split("::", limit = 3)
    if (halves.size > 2) return false
    val groups = halves.flatMap { if (it.isEmpty()) emptyList() else it.split(':') }
    val last = groups.lastOrNull()
    val embeddedIpv4 = last != null && '.' in last && endsWith(last)
    val hexCount = groups.size - if (embeddedIpv4) 1 else 0
    val units = groups.size + if (embeddedIpv4) 1 else 0
    val validCount = if (halves.size == 2) units < 8 else units == 8
    return validCount &&
        (!embeddedIpv4 || groups.last().isIpv4Literal()) &&
        (0 until hexCount).all { index -> groups[index].isHexGroup() }
}

private fun String.isHexGroup() = length in 1..4 && all(Char::isHexDigit)

private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
