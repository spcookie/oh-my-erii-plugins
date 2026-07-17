package uesugi.plugin.randomapi

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.contentType

object RandomApiHttp {
    suspend fun execute(
        client: HttpClient,
        request: RenderedRequest,
        timeoutMs: Long,
        maxRedirects: Int,
    ): RenderedHttpResponse {
        var currentUrl = appendQuery(request.url, request.query)
        var method = request.method

        repeat(maxRedirects + 1) { redirectCount ->
            val response = client.request(currentUrl) {
                this.method = HttpMethod.parse(method)
                timeout {
                    requestTimeoutMillis = timeoutMs
                    connectTimeoutMillis = timeoutMs
                    socketTimeoutMillis = timeoutMs
                }
                request.headers.forEach { (name, value) -> header(name, value) }
                if (request.body != null && method !in setOf("GET", "DELETE")) {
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
                    error("redirect limit exceeded at $currentUrl")
                }
                currentUrl = nextUrl
                if (status == 303) {
                    method = "GET"
                }
                return@repeat
            }

            return RenderedHttpResponse(
                status = status,
                finalUrl = currentUrl,
                headers = response.headers.entries().associate { it.key to it.value },
                contentType = response.contentType()?.toString(),
                body = response.bodyAsBytes(),
            )
        }

        error("redirect limit exceeded at $currentUrl")
    }

    suspend fun downloadResource(
        client: HttpClient,
        url: String,
        timeoutMs: Long,
        maxRedirects: Int,
    ): ByteArray =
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
        ).body

    private fun appendQuery(url: String, query: Map<String, String>): String {
        if (query.isEmpty()) return url
        val separator = if ("?" in url) "&" else "?"
        val rendered = query.entries.joinToString("&") { (key, value) ->
            "${encode(key)}=${encode(value)}"
        }
        return "$url$separator$rendered"
    }

    private fun encode(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8)
}
