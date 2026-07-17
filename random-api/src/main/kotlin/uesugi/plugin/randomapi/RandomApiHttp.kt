package uesugi.plugin.randomapi

import io.ktor.client.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.utils.io.*
import kotlinx.io.readByteArray
import java.net.URI

object RandomApiHttp {
    suspend fun execute(
        client: HttpClient,
        request: RenderedRequest,
        timeoutMs: Long,
        maxRedirects: Int,
        maxBodyBytes: Long,
    ): RenderedHttpResponse = HttpClient(client.engine) {
        followRedirects = false
        install(HttpTimeout)
    }.use { redirectClient ->
        executeWithoutAutomaticRedirects(redirectClient, request, timeoutMs, maxRedirects, maxBodyBytes)
    }

    private suspend fun executeWithoutAutomaticRedirects(
        client: HttpClient,
        request: RenderedRequest,
        timeoutMs: Long,
        maxRedirects: Int,
        maxBodyBytes: Long,
    ): RenderedHttpResponse {
        var currentUrl = appendQuery(request.url, request.query)
        var method = request.method
        var headers = request.headers
        requireHttpUrl(currentUrl)

        repeat(maxRedirects + 1) { redirectCount ->
            val response = client.request(currentUrl) {
                this.method = HttpMethod.parse(method)
                timeout {
                    requestTimeoutMillis = timeoutMs
                    connectTimeoutMillis = timeoutMs
                    socketTimeoutMillis = timeoutMs
                }
                headers.forEach { (name, value) -> header(name, value) }
                if (request.body != null && method !in setOf("GET", "HEAD")) {
                    contentType(ContentType.parse(request.contentType))
                    val body = when (val raw = request.body) {
                        is String -> raw
                        else -> randomApiObjectMapper.writeValueAsString(raw)
                    }
                    setBody(TextContent(body, ContentType.parse(request.contentType)))
                }
            }

            val status = response.status.value
            val nextUrl = RedirectResolver.nextUrl(currentUrl, status, response.headers[HttpHeaders.Location])
            if (nextUrl != null) {
                if (redirectCount >= maxRedirects) {
                    response.bodyAsChannel().cancel()
                    error("redirect limit exceeded at $currentUrl")
                }
                requireHttpUrl(nextUrl)
                require(!isHttpsDowngrade(currentUrl, nextUrl)) { "HTTPS redirect downgrade is not allowed" }
                if (!hasSameOrigin(currentUrl, nextUrl)) {
                    headers = headers.filterKeys { it.lowercase() !in SENSITIVE_HEADERS }
                }
                currentUrl = nextUrl
                if (status == 303 || (status in setOf(301, 302) && method == "POST")) {
                    method = "GET"
                    headers = headers.filterKeys { it.lowercase() !in ENTITY_HEADERS }
                }
                response.bodyAsChannel().cancel()
                return@repeat
            }

            if (status !in 200..299) {
                response.bodyAsChannel().cancel()
                error("upstream returned HTTP $status")
            }

            return RenderedHttpResponse(
                status = status,
                finalUrl = currentUrl,
                headers = response.headers.entries().associate { it.key to it.value },
                contentType = response.contentType()?.toString(),
                body = readBody(response.contentLength(), response.bodyAsChannel(), maxBodyBytes),
            )
        }

        error("redirect limit exceeded at $currentUrl")
    }

    suspend fun downloadResource(
        client: HttpClient,
        url: String,
        timeoutMs: Long,
        maxRedirects: Int,
        maxBodyBytes: Long,
    ): RenderedHttpResponse =
        execute(
            client = client,
            request = RenderedRequest(
                method = "GET",
                url = url,
                headers = emptyMap(),
                query = emptyMap(),
                body = null,
                contentType = "application/octet-stream",
            ),
            timeoutMs = timeoutMs,
            maxRedirects = maxRedirects,
            maxBodyBytes = maxBodyBytes,
        )

    private fun appendQuery(url: String, query: Map<String, String>): String {
        if (query.isEmpty()) return url
        val separator = when {
            url.endsWith("?") || url.endsWith("&") -> ""
            "?" in url -> "&"
            else -> "?"
        }
        val rendered = query.entries.joinToString("&") { (key, value) ->
            "${encode(key)}=${encode(value)}"
        }
        return "$url$separator$rendered"
    }

    private fun encode(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8)

    private suspend fun readBody(
        contentLength: Long?,
        channel: io.ktor.utils.io.ByteReadChannel,
        maxBodyBytes: Long,
    ): ByteArray {
        require(contentLength == null || contentLength <= maxBodyBytes) {
            "response exceeds configured body limit"
        }
        val bytes = channel.readRemaining(maxBodyBytes + 1).readByteArray()
        if (bytes.size > maxBodyBytes) {
            channel.cancel()
            error("response exceeds configured body limit")
        }
        return bytes
    }

    private fun requireHttpUrl(url: String) {
        val uri = URI(url)
        require(uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)) {
            "only HTTP and HTTPS URLs are supported"
        }
        require(!uri.host.isNullOrBlank()) { "URL must include a host" }
    }

    private fun hasSameOrigin(first: String, second: String): Boolean {
        val firstUri = URI(first)
        val secondUri = URI(second)
        return firstUri.scheme.equals(secondUri.scheme, ignoreCase = true) &&
                firstUri.host.equals(secondUri.host, ignoreCase = true) &&
                effectivePort(firstUri) == effectivePort(secondUri)
    }

    private fun isHttpsDowngrade(first: String, second: String): Boolean =
        URI(first).scheme.equals("https", ignoreCase = true) &&
                URI(second).scheme.equals("http", ignoreCase = true)

    private fun effectivePort(uri: URI): Int =
        if (uri.port >= 0) uri.port else if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80

    private val SENSITIVE_HEADERS = setOf("authorization", "cookie", "proxy-authorization")
    private val ENTITY_HEADERS = setOf("content-length", "content-type", "transfer-encoding")
}
