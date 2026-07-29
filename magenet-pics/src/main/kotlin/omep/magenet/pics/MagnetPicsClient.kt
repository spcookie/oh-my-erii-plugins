package omep.magenet.pics

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.ktor.client.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*

internal object MagnetPicsClient {

    private const val BASE_URL = "https://magnet.pics"
    private const val USER_AGENT =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36"
    private const val TIMEOUT_MS = 15_000L

    private val screenshotRegex =
        Regex("""\{"time":(\d+),"screenshot":"(https?://[^"]+)"}""")
    private val titleRegex1 =
        Regex(""""children":"『([^』]+)』影片截圖 - 磁力印象"""")
    private val titleRegex2 =
        Regex(""""className":"magnet-info","children":\["([^"]+)"""")
    private val sizeRegex =
        Regex(""""className":"magnet-stats","children":\["（","([^"]+)","）"]""")
    private val imageIdRegex =
        Regex("""/image/([a-f0-9]{32})""", RegexOption.IGNORE_CASE)

    suspend fun lookupPreview(http: HttpClient, hash: String): PreviewFetchResult {
        return try {
            val rscText = fetchRsc(http, hash) ?: return PreviewFetchResult.NotFound
            val preview = parseRsc(hash, rscText)
            if (preview.screenshots.isEmpty()) {
                PreviewFetchResult.NotFound
            } else {
                PreviewFetchResult.Success(preview)
            }
        } catch (e: Exception) {
            PreviewFetchResult.Failure(e.message ?: e::class.simpleName.orEmpty())
        }
    }

    private suspend fun fetchRsc(http: HttpClient, hash: String): String? {
        val response = http.get("$BASE_URL/m/$hash") {
            timeout {
                requestTimeoutMillis = TIMEOUT_MS
                connectTimeoutMillis = TIMEOUT_MS
                socketTimeoutMillis = TIMEOUT_MS
            }
            headers {
                append(HttpHeaders.Accept, "*/*")
                append("next-router-prefetch", "1")
                append("next-url", "/")
                append("rsc", "1")
                append(HttpHeaders.UserAgent, USER_AGENT)
            }
        }

        if (response.status == HttpStatusCode.NotFound) return null
        if (!response.status.isSuccess()) {
            throw RuntimeException("magnet.pics returned HTTP ${response.status.value}")
        }

        return response.bodyAsText()
    }

    internal fun parseRsc(hash: String, input: String): MagnetPreview {
        val seen = mutableSetOf<String>()
        val screenshots = screenshotRegex.findAll(input).mapNotNull { match ->
            val url = decodeJsonString(match.groupValues[2])
            if (!seen.add(url)) return@mapNotNull null
            MagnetScreenshot(
                time = match.groupValues[1].toDoubleOrNull() ?: 0.0,
                url = url,
                proxyUrl = extractImageProxyPath(url),
            )
        }.toList()

        return MagnetPreview(
            hash = hash,
            magnet = "magnet:?xt=urn:btih:$hash",
            title = parseTitle(input) ?: "",
            size = firstMatch(input, sizeRegex) ?: "",
            screenshots = screenshots,
        )
    }

    private fun parseTitle(input: String): String? =
        firstMatch(input, titleRegex1) ?: firstMatch(input, titleRegex2)

    private fun firstMatch(input: String, pattern: Regex): String? {
        val value = pattern.find(input)?.groupValues?.get(1) ?: return null
        return decodeJsonString(value)
    }

    private fun decodeJsonString(value: String): String {
        return try {
            val escaped = value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
            jacksonObjectMapper()
                .readValue("\"$escaped\"", String::class.java)
        } catch (_: Exception) {
            value
        }
    }

    internal fun extractImageProxyPath(url: String): String {
        val id = imageIdRegex.find(url)?.groupValues?.get(1)?.lowercase()
        return id?.let { "/api/images/$it" } ?: url
    }
}
