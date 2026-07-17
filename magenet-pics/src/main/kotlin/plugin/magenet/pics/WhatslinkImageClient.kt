package plugin.magenet.pics

import io.ktor.client.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*

internal object WhatslinkImageClient {

    private const val BASE_URL = "https://whatslink.info/image"
    private const val USER_AGENT =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36"
    private val imageIdRegex = Regex("^[0-9a-fA-F]{32}$")

    fun isValidImageId(id: String): Boolean = imageIdRegex.matches(id)

    suspend fun fetch(http: HttpClient, imageId: String): HttpResponse {
        val normalized = imageId.lowercase()
        require(isValidImageId(normalized)) { "Invalid whatslink image id: $imageId" }

        return http.get("$BASE_URL/$normalized") {
            headers {
                append(HttpHeaders.Accept, "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
                append(HttpHeaders.UserAgent, USER_AGENT)
            }
        }
    }
}
