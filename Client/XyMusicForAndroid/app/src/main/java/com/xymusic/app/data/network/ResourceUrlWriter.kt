package com.xymusic.app.data.network

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

// Resource URLs in JSON are relative by contract. They must be made absolute before
// Coil/Media3 consumes them because those consumers do not inherit Retrofit's
// configured base URL.
private val RESOURCE_URL_PREFIXES = arrayOf(
    "/api/v1/assets/",
    "/api/v1/playback/streams/",
    "/api/v1/users/me/avatar/uploads/",
)

/**
 * Copy only when a relative resource is found. A raw URL just needs an origin
 * inserted at its first character. Only an escaped candidate needs decoding.
 */
internal fun rewriteResourceUrls(content: String, serverOrigin: String): String {
    val result = ResourceUrlWriter(content, serverOrigin)
    val nesting = ArrayDeque<Char>()
    var index = 0
    while (index < content.length) {
        index = when (content[index]) {
            '"' -> result.readString(index)
            '{' -> {
                nesting.addLast('}')
                index + 1
            }
            '[' -> {
                nesting.addLast(']')
                index + 1
            }
            '}', ']' -> if (nesting.removeLastOrNull() == content[index]) index + 1 else -1
            else -> index + 1
        }
        if (index < 0) return content
    }
    return if (nesting.isEmpty()) result.finish() else content
}

private class ResourceUrlWriter(private val content: String, private val origin: String) {
    private var output: StringBuilder? = null
    private var copyStart = 0

    fun readString(quote: Int): Int {
        val start = quote + 1
        var index = start
        var escaped = false
        while (index < content.length && content[index] != '"') {
            if (content[index] == '\\') {
                escaped = true
                index++
            } else if (content[index] < ' ') {
                return -1
            }
            index++
        }
        if (index >= content.length) return -1
        if (couldStartWithSlash(content, start) && !isKey(index)) {
            if (escaped) rewriteEscaped(quote, index) else insertOrigin(start)
        }
        return index + 1
    }

    private fun isKey(close: Int): Boolean {
        val token = skipJsonWhitespace(content, close + 1)
        return token < content.length && content[token] == ':'
    }

    private fun insertOrigin(start: Int) {
        if (RESOURCE_URL_PREFIXES.none { content.startsWith(it, start) }) return
        copyUntil(start).append(origin)
    }

    private fun rewriteEscaped(quote: Int, close: Int) {
        val value = try {
            Json.decodeFromString<String>(content.substring(quote, close + 1))
        } catch (_: SerializationException) {
            return
        }
        if (RESOURCE_URL_PREFIXES.none { value.startsWith(it) }) return
        val builder = copyUntil(quote + 1)
        builder.append(origin)
        appendJsonEscaped(builder, value)
        copyStart = close
    }

    private fun copyUntil(index: Int): StringBuilder {
        val builder = output ?: StringBuilder(content.length + 64).also { output = it }
        builder.append(content, copyStart, index)
        copyStart = index
        return builder
    }

    fun finish(): String = output?.append(content, copyStart, content.length)?.toString() ?: content
}

private fun couldStartWithSlash(content: String, index: Int): Boolean {
    val first = content[index]
    if (first == '/') return true
    if (first != '\\' || index + 1 >= content.length) return false
    val second = content[index + 1]
    if (second == '/') return true
    return second == 'u' &&
        index + 5 < content.length &&
        content[index + 2] == '0' &&
        content[index + 3] == '0' &&
        content[index + 4] == '2' &&
        (content[index + 5] == 'f' || content[index + 5] == 'F')
}

private fun skipJsonWhitespace(content: String, start: Int): Int {
    var i = start
    while (i < content.length) {
        when (content[i]) {
            ' ', '\t', '\r', '\n' -> i++
            else -> return i
        }
    }
    return i
}

private fun appendJsonEscaped(out: StringBuilder, value: String) {
    for (ch in value) {
        when (ch) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\b' -> out.append("\\b")
            '\u000C' -> out.append("\\f")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> if (ch < ' ') {
                out.append("\\u")
                val hex = ch.code.toString(16).padStart(4, '0')
                out.append(hex)
            } else {
                out.append(ch)
            }
        }
    }
}
