package com.xymusic.app.data.network

import com.xymusic.app.BuildConfig
import com.xymusic.app.core.network.ServerGeneration
import com.xymusic.app.core.network.ServerRuntimeCoordinator
import com.xymusic.app.core.network.ServerSynchronizedClock
import com.xymusic.app.core.network.StaleServerGenerationException
import com.xymusic.app.core.security.AccessToken
import com.xymusic.app.core.security.TokenVault
import com.xymusic.app.core.session.ActiveSessionIdentity
import com.xymusic.app.core.session.SessionIdentityProvider
import com.xymusic.app.domain.server.ServerConfigRepository
import com.xymusic.app.domain.server.ServerEndpoint
import java.io.IOException
import javax.inject.Inject
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8

class SessionRequestContextBinder
@Inject
constructor(
    private val tokenVault: TokenVault,
    private val sessionIdentityProvider: SessionIdentityProvider,
    private val serverRuntimeCoordinator: ServerRuntimeCoordinator,
    private val serverConfigRepository: ServerConfigRepository,
) {
    fun bind(request: Request): Request {
        if (request.tag(SessionRequestContext::class.java) != null) return request
        return request
            .newBuilder()
            .tag(SessionRequestContext::class.java, captureContext())
            .build()
    }

    private fun captureContext(): SessionRequestContext {
        val generation = serverRuntimeCoordinator.captureGeneration()
        val endpoint =
            serverConfigRepository.currentEndpoint()
                ?: throw IOException("Server endpoint is not configured")
        val identityBeforeRead = sessionIdentityProvider.activeIdentity()
        val tokens = tokenVault.read()
        val identityAfterRead = sessionIdentityProvider.activeIdentity()
        serverRuntimeCoordinator.requireCurrent(generation)
        val identity =
            identityBeforeRead?.takeIf {
                it == identityAfterRead &&
                    it.serverGeneration == generation &&
                    tokens != null &&
                    tokens.userId == it.userId &&
                    tokens.sessionId == it.sessionId
            }
        return SessionRequestContext(
            userId = identity?.userId,
            sessionId = identity?.sessionId,
            serverGeneration = generation,
            serverEndpoint = endpoint,
            accessToken = identity?.let { checkNotNull(tokens).accessToken },
        )
    }
}

class SessionRequestContextCallFactory(
    private val delegate: Call.Factory,
    private val contextBinder: SessionRequestContextBinder,
) : Call.Factory {
    override fun newCall(request: Request): Call = delegate.newCall(contextBinder.bind(request))
}

class SessionRequestContextInterceptor
@Inject
constructor(private val contextBinder: SessionRequestContextBinder) :
    Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(contextBinder.bind(chain.request()))
}

class SessionRequestContextValidationInterceptor
@Inject
constructor(
    private val tokenVault: TokenVault,
    private val sessionIdentityProvider: SessionIdentityProvider,
    private val serverRuntimeCoordinator: ServerRuntimeCoordinator,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val context =
            chain.request().tag(SessionRequestContext::class.java)
                ?: throw StaleSessionRequestException()
        if (!context.isCurrent(tokenVault, sessionIdentityProvider, serverRuntimeCoordinator)) {
            throw StaleSessionRequestException()
        }
        return chain.proceed(chain.request())
    }
}

class ServerEndpointInterceptor
@Inject
constructor(
    private val serverConfigRepository: ServerConfigRepository,
    private val serverRuntimeCoordinator: ServerRuntimeCoordinator = ServerRuntimeCoordinator(),
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val boundServer =
            request.tag(ExpectedServerRequestContext::class.java)
                ?: request.tag(SessionRequestContext::class.java)?.let {
                    ExpectedServerRequestContext(it.serverEndpoint, it.serverGeneration)
                }
        val generation = boundServer?.generation ?: serverRuntimeCoordinator.captureGeneration()
        val currentEndpoint = resolveCurrentEndpoint(boundServer)
        serverRuntimeCoordinator.requireCurrent(generation)
        val endpoint = boundServer?.endpoint ?: currentEndpoint
        requireCurrentEndpoint(boundServer, currentEndpoint, endpoint)
        val rewrittenUrl =
            request.url
                .newBuilder()
                .scheme(endpoint.protocol.scheme)
                .host(endpoint.host)
                .port(endpoint.port)
                .build()
        val response =
            chain.proceed(
                request
                    .newBuilder()
                    .url(rewrittenUrl)
                    .tag(
                        ServerRequestContext::class.java,
                        ServerRequestContext(endpoint, generation),
                    ).build(),
            )
        return requireCurrentGeneration(response, generation)
    }

    private fun resolveCurrentEndpoint(boundServer: ExpectedServerRequestContext?): ServerEndpoint =
        serverConfigRepository.currentEndpoint() ?: if (boundServer != null) {
            throw StaleServerGenerationException()
        } else {
            throw IOException("Server endpoint is not configured")
        }

    private fun requireCurrentEndpoint(
        boundServer: ExpectedServerRequestContext?,
        currentEndpoint: ServerEndpoint,
        requestEndpoint: ServerEndpoint,
    ) {
        if (boundServer != null && currentEndpoint != requestEndpoint) {
            throw StaleServerGenerationException()
        }
    }

    private fun requireCurrentGeneration(response: Response, generation: ServerGeneration): Response {
        try {
            serverRuntimeCoordinator.requireCurrent(generation)
        } catch (failure: IOException) {
            response.close()
            throw failure
        }
        return response
    }
}

class ServerResourceUrlInterceptor
@Inject
constructor() : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val body = response.body
        val mediaType = body.contentType()
        if (mediaType?.subtype?.contains("json", ignoreCase = true) != true) return response
        // A relative URL starts at a JSON string boundary. Absolute artwork URLs,
        // artist separators and escaped newlines in lyrics need no JSON tree.
        if (mediaType.charset(Charsets.UTF_8) == Charsets.UTF_8) {
            try {
                if (!body.source().mayContainResourcePath()) return response
            } catch (failure: IOException) {
                response.close()
                throw failure
            }
        }

        val serverOrigin =
            response.request.url
                .newBuilder()
                .encodedPath("/")
                .query(null)
                .fragment(null)
                .build()
                .toString()
                .removeSuffix("/")
        val rawBody = body.string()
        val rewritten = rewriteResourceUrls(rawBody, serverOrigin)
        val rewrittenBytes = rewritten.toByteArray(Charsets.UTF_8)
        return response
            .newBuilder()
            .apply {
                // The body is rebuilt, so a stale length would be wrong; when the origin
                // response declared one, keep the header accurate instead of dropping it.
                if (response.header(HEADER_CONTENT_LENGTH) != null) {
                    header(HEADER_CONTENT_LENGTH, rewrittenBytes.size.toString())
                } else {
                    removeHeader(HEADER_CONTENT_LENGTH)
                }
            }
            .body(rewrittenBytes.toResponseBody(mediaType))
            .build()
    }

    private fun BufferedSource.mayContainResourcePath(): Boolean {
        var offset = 1L
        while (true) {
            val marker = indexOfElement(RESOURCE_MARKERS, offset)
            if (marker < 0) return false
            if (buffer[marker - 1] == '"'.code.toByte()) return true
            offset = marker + 1
        }
    }

    private companion object {
        const val HEADER_CONTENT_LENGTH = "Content-Length"
        val RESOURCE_MARKERS = "/\\".encodeUtf8()
    }
}

class ServerClockSyncInterceptor
@Inject
constructor(private val clock: ServerSynchronizedClock) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        clock.synchronizeFromHttpDate(response.header(HEADER_DATE))
        return response
    }

    private companion object {
        const val HEADER_DATE = "Date"
    }
}

// Resource URLs in JSON are relative by contract. They must be made absolute before
// Coil/Media3 consumes them because those consumers do not inherit Retrofit's
// configured base URL.
private val RESOURCE_URL_PREFIXES = arrayOf(
    "/api/v1/assets/",
    "/api/v1/playback/streams/",
    "/api/v1/users/me/avatar/uploads/",
)

private val MAX_RESOURCE_PREFIX_LENGTH = RESOURCE_URL_PREFIXES.maxOf(String::length)

/**
 * Prefixes matching relative resource URL string values in a JSON payload with [serverOrigin].
 *
 * Scans JSON strings in a single pass with zero AST parsing, clone, or full re-serialization.
 * Decodes escaped slashes (`\/`, `\u002f`/`\u002F`) when checking prefixes and leaves object keys,
 * arbitrary text containing URL-like substrings, and malformed JSON untouched.
 */
internal fun rewriteResourceUrls(content: String, serverOrigin: String): String {
    if ('/' !in content && '\\' !in content) return content
    var out: StringBuilder? = null
    var copyStart = 0
    var index = 0
    val length = content.length
    while (index < length) {
        val ch = content[index]
        if (ch != '"') {
            index++
            continue
        }
        val valueStart = index + 1
        if (valueStart >= length) return content
        val mightStartWithSlash = couldStartWithSlash(content, valueStart)
        if (!mightStartWithSlash) {
            val closeIndex = skipJsonString(content, valueStart)
            if (closeIndex < 0) return content
            index = closeIndex + 1
            continue
        }
        val decoded = decodeMatchingResourceUrl(content, valueStart, serverOrigin)
        if (decoded == null) {
            val closeIndex = skipJsonString(content, valueStart)
            if (closeIndex < 0) return content
            index = closeIndex + 1
            continue
        }
        // Object keys are always followed by ':'. Never rewrite keys.
        val nextToken = skipJsonWhitespace(content, decoded.closeIndex + 1)
        if (nextToken >= length || content[nextToken] == ':') {
            index = decoded.closeIndex + 1
            continue
        }
        val builder = out ?: StringBuilder(length + 64).also { out = it }
        builder.append(content, copyStart, valueStart)
        appendJsonEscaped(builder, decoded.rewrittenValue)
        copyStart = decoded.closeIndex
        index = decoded.closeIndex + 1
    }
    val builder = out ?: return content
    if (!hasValidJsonTail(content)) return content
    builder.append(content, copyStart, length)
    return builder.toString()
}

private class RewrittenJsonString(val rewrittenValue: String, val closeIndex: Int)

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

private fun skipJsonString(content: String, start: Int): Int {
    var i = start
    val length = content.length
    while (i < length) {
        val ch = content[i]
        if (ch == '"') return i
        if (ch == '\\') {
            i += 2
            continue
        }
        i++
    }
    return -1
}

private fun decodeMatchingResourceUrl(
    content: String,
    start: Int,
    serverOrigin: String,
): RewrittenJsonString? {
    val decoded = StringBuilder(64)
    var i = start
    var matchedPrefix = false
    val length = content.length
    while (i < length) {
        val ch = content[i]
        if (ch == '"') {
            if (!matchedPrefix) {
                matchedPrefix = matchesResourcePrefix(decoded)
            }
            return if (matchedPrefix) {
                RewrittenJsonString(serverOrigin + decoded.toString(), i)
            } else {
                null
            }
        }
        if (ch == '\\') {
            if (i + 1 >= length) return null
            val escaped = content[i + 1]
            if (escaped == 'u') {
                if (i + 5 >= length) return null
                val codeUnit = parseHex4(content, i + 2)
                if (codeUnit < 0) return null
                decoded.append(codeUnit.toChar())
                i += 6
            } else {
                val decodedChar = when (escaped) {
                    '"', '\\', '/' -> escaped
                    'b' -> '\b'
                    'f' -> '\u000C'
                    'n' -> '\n'
                    'r' -> '\r'
                    't' -> '\t'
                    else -> return null
                }
                decoded.append(decodedChar)
                i += 2
            }
        } else {
            if (ch < ' ') return null
            decoded.append(ch)
            i++
        }
        if (!matchedPrefix) {
            if (decoded.length > MAX_RESOURCE_PREFIX_LENGTH) return null
            if (!canMatchAnyResourcePrefix(decoded)) return null
            if (matchesResourcePrefix(decoded)) matchedPrefix = true
        }
    }
    return null
}

private fun canMatchAnyResourcePrefix(prefix: CharSequence): Boolean {
    for (candidate in RESOURCE_URL_PREFIXES) {
        if (prefix.length <= candidate.length && candidate.startsWith(prefix)) return true
        if (prefix.length > candidate.length && prefix.startsWith(candidate)) return true
    }
    return false
}

private fun matchesResourcePrefix(value: CharSequence): Boolean {
    for (prefix in RESOURCE_URL_PREFIXES) {
        if (value.length >= prefix.length && value.startsWith(prefix)) return true
    }
    return false
}

private fun parseHex4(content: String, offset: Int): Int {
    var result = 0
    for (i in 0 until 4) {
        val digit = content[offset + i].digitToIntOrNull(16) ?: return -1
        result = (result shl 4) or digit
    }
    return result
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

private fun hasValidJsonTail(content: String): Boolean {
    var depth = 0
    var i = 0
    val length = content.length
    val stack = ArrayDeque<Char>()
    while (i < length) {
        when (val ch = content[i]) {
            '"' -> {
                val close = skipJsonString(content, i + 1)
                if (close < 0) return false
                i = close
            }
            '{', '[' -> {
                stack.addLast(if (ch == '{') '}' else ']')
                depth++
            }
            '}', ']' -> {
                if (depth == 0 || stack.removeLast() != ch) return false
                depth--
            }
        }
        i++
    }
    return depth == 0
}

class ClientMetadataInterceptor
@Inject
constructor() : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request =
            chain
                .request()
                .newBuilder()
                .header(HEADER_ACCEPT, MEDIA_TYPE_JSON)
                .header(HEADER_PLATFORM, PLATFORM_ANDROID)
                .header(HEADER_APP_VERSION, BuildConfig.VERSION_NAME)
                .build()
        return chain.proceed(request)
    }

    private companion object {
        const val HEADER_ACCEPT = "Accept"
        const val HEADER_PLATFORM = "X-Client-Platform"
        const val HEADER_APP_VERSION = "X-Client-Version"
        const val MEDIA_TYPE_JSON = "application/json"
        const val PLATFORM_ANDROID = "ANDROID"
    }
}

class BearerTokenInterceptor
@Inject
constructor(
    private val tokenVault: TokenVault,
    private val serverConfigRepository: ServerConfigRepository,
    private val serverRuntimeCoordinator: ServerRuntimeCoordinator = ServerRuntimeCoordinator(),
    private val sessionIdentityProvider: SessionIdentityProvider,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val sessionContext =
            originalRequest.tag(SessionRequestContext::class.java)
                ?: throw StaleSessionRequestException()
        val requestBuilder = originalRequest.newBuilder()
        val endpoint = serverConfigRepository.currentEndpoint()
        val requestContext = originalRequest.tag(ServerRequestContext::class.java)
        val generation = requestContext?.generation ?: sessionContext.serverGeneration
        serverRuntimeCoordinator.requireCurrent(generation)
        val isApiOrigin =
            endpoint != null &&
                originalRequest.url.scheme == endpoint.protocol.scheme &&
                originalRequest.url.host == endpoint.host &&
                originalRequest.url.port == endpoint.port
        val isCurrentServer = requestContext == null || requestContext.endpoint == endpoint
        val isCurrentSession =
            sessionContext.serverGeneration == generation &&
                sessionContext.isCurrent(
                    tokenVault,
                    sessionIdentityProvider,
                    serverRuntimeCoordinator,
                )

        if (
            isApiOrigin &&
            isCurrentServer &&
            isCurrentSession &&
            sessionContext.accessToken != null
        ) {
            requestBuilder
                .header(AUTHORIZATION_HEADER, "Bearer " + sessionContext.accessToken.value)
        } else {
            requestBuilder.removeHeader(AUTHORIZATION_HEADER)
        }
        return chain.proceed(requestBuilder.build())
    }
}

data class SessionRequestContext(
    val userId: String?,
    val sessionId: String?,
    val serverGeneration: ServerGeneration,
    val serverEndpoint: ServerEndpoint,
    val accessToken: AccessToken?,
) {
    fun identityOrNull(): ActiveSessionIdentity? {
        val boundUserId = userId ?: return null
        val boundSessionId = sessionId ?: return null
        if (accessToken == null) return null
        return ActiveSessionIdentity(boundUserId, boundSessionId, serverGeneration)
    }

    fun isCurrent(
        tokenVault: TokenVault,
        sessionIdentityProvider: SessionIdentityProvider,
        serverRuntimeCoordinator: ServerRuntimeCoordinator,
    ): Boolean {
        if (!serverRuntimeCoordinator.isCurrent(serverGeneration)) return false
        val expectedIdentity = identityOrNull()
        val identityBeforeRead = sessionIdentityProvider.activeIdentity()
        val tokens = tokenVault.read()
        val identityAfterRead = sessionIdentityProvider.activeIdentity()
        if (expectedIdentity == null) {
            return identityBeforeRead == null && identityAfterRead == null && tokens == null
        }
        return identityBeforeRead == expectedIdentity &&
            identityAfterRead == expectedIdentity &&
            tokens != null &&
            tokens.userId == expectedIdentity.userId &&
            tokens.sessionId == expectedIdentity.sessionId
    }
}

internal data class ServerRequestContext(val endpoint: ServerEndpoint, val generation: ServerGeneration)

internal data class ExpectedServerRequestContext(val endpoint: ServerEndpoint, val generation: ServerGeneration)

internal class StaleSessionRequestException :
    IOException(
        "Request belongs to a previous session",
    )

class RemoveAuthorizationInterceptor
@Inject
constructor() : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(
        chain
            .request()
            .newBuilder()
            .removeHeader(AUTHORIZATION_HEADER)
            .build(),
    )
}

internal const val AUTHORIZATION_HEADER = "Authorization"
