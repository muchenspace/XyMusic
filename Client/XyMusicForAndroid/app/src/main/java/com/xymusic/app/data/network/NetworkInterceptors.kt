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
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
        val rewritten = rewriteResourceUrls(body.string(), serverOrigin)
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
private val RESOURCE_URL_PREFIXES = listOf(
    "/api/v1/assets/",
    "/api/v1/playback/streams/",
    "/api/v1/users/me/avatar/uploads/",
)

private val RESOURCE_URL_JSON = Json
private val ESCAPED_RESOURCE_SLASH = Regex("""\\u002[fF]""")

/**
 * Prefixes matching relative resource URL strings in a JSON payload with [serverOrigin].
 *
 * Uses JSON AST traversal so escaped slashes (`\/`) are decoded before matching and arbitrary
 * text containing URL-like substrings is left intact. Returns [content] unchanged when invalid
 * JSON or no resource URLs are present.
 */
internal fun rewriteResourceUrls(content: String, serverOrigin: String): String {
    if ('/' !in content && !ESCAPED_RESOURCE_SLASH.containsMatchIn(content)) return content
    val root =
        try {
            RESOURCE_URL_JSON.parseToJsonElement(content)
        } catch (_: SerializationException) {
            return content
        }
    val rewritten = rewriteJsonElement(root, serverOrigin) ?: return content
    return RESOURCE_URL_JSON.encodeToString(JsonElement.serializer(), rewritten)
}

private fun rewriteJsonElement(element: JsonElement, serverOrigin: String): JsonElement? = when (element) {
    is JsonObject -> rewriteJsonObject(element, serverOrigin)
    is JsonArray -> rewriteJsonArray(element, serverOrigin)
    is JsonPrimitive -> rewriteJsonPrimitive(element, serverOrigin)
}

private fun rewriteJsonObject(obj: JsonObject, serverOrigin: String): JsonObject? {
    var updated: LinkedHashMap<String, JsonElement>? = null
    for ((key, value) in obj) {
        val rewritten = rewriteJsonElement(value, serverOrigin)
        if (rewritten != null) {
            val copy = updated ?: LinkedHashMap(obj).also { updated = it }
            copy[key] = rewritten
        }
    }
    return updated?.let(::JsonObject)
}

private fun rewriteJsonArray(array: JsonArray, serverOrigin: String): JsonArray? {
    var updated: MutableList<JsonElement>? = null
    array.forEachIndexed { index, item ->
        val rewritten = rewriteJsonElement(item, serverOrigin)
        if (rewritten != null) {
            val copy = updated ?: array.toMutableList().also { updated = it }
            copy[index] = rewritten
        }
    }
    return updated?.let(::JsonArray)
}

private fun rewriteJsonPrimitive(primitive: JsonPrimitive, serverOrigin: String): JsonPrimitive? {
    if (!primitive.isString) return null
    val value = primitive.content
    if (RESOURCE_URL_PREFIXES.none { prefix -> value.startsWith(prefix) }) return null
    return JsonPrimitive("$serverOrigin$value")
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
    private val sessionIdentityProvider: SessionIdentityProvider =
        SessionIdentityProvider {
            tokenVault.read()?.let { tokens ->
                ActiveSessionIdentity(
                    tokens.userId,
                    tokens.sessionId,
                    serverRuntimeCoordinator.captureGeneration(),
                )
            }
        },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val unboundRequest = chain.request()
        val sessionContext =
            unboundRequest.tag(SessionRequestContext::class.java)
                ?: captureFallbackContext()
        val originalRequest =
            if (unboundRequest.tag(SessionRequestContext::class.java) == null) {
                unboundRequest
                    .newBuilder()
                    .tag(SessionRequestContext::class.java, sessionContext)
                    .build()
            } else {
                unboundRequest
            }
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

    private fun captureFallbackContext(): SessionRequestContext {
        val generation = serverRuntimeCoordinator.captureGeneration()
        val endpoint =
            serverConfigRepository.currentEndpoint()
                ?: throw IOException("Server endpoint is not configured")
        val identity = sessionIdentityProvider.activeIdentity()
        val tokens = tokenVault.read()
        serverRuntimeCoordinator.requireCurrent(generation)
        val isConsistent =
            identity != null &&
                tokens != null &&
                identity.serverGeneration == generation &&
                tokens.userId == identity.userId &&
                tokens.sessionId == identity.sessionId
        return SessionRequestContext(
            userId = identity?.userId?.takeIf { isConsistent },
            sessionId = identity?.sessionId?.takeIf { isConsistent },
            serverGeneration = generation,
            serverEndpoint = endpoint,
            accessToken = tokens?.accessToken?.takeIf { isConsistent },
        )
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
