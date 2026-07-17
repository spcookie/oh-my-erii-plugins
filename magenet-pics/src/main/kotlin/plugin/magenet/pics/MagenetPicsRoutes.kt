package plugin.magenet.pics

import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

private val log = KotlinLogging.logger {}

internal fun Route.installMagenetPicsRoutes(
    http: HttpClient,
    template: String,
) {
    get("/previews/{hash}") {
        call.applyPageSecurityHeaders()
        call.response.header(HttpHeaders.CacheControl, "no-store")

        val hash = extractBtih(call.parameters["hash"])
        if (hash == null) {
            call.respondText(
                renderErrorHtml(template, "INVALID HASH", "无法读取这个链接", "BTIH 必须是 40 位十六进制字符。"),
                ContentType.Text.Html,
                HttpStatusCode.BadRequest,
            )
            return@get
        }

        when (val result = MagnetPicsClient.lookupPreview(http, hash)) {
            is PreviewFetchResult.Success -> call.respondText(
                renderPreviewHtml(template, result.preview),
                ContentType.Text.Html,
                HttpStatusCode.OK,
            )

            is PreviewFetchResult.NotFound -> call.respondText(
                renderErrorHtml(template, "NO PREVIEW", "没有找到预览图片", "上游服务尚未收录这个 BTIH。"),
                ContentType.Text.Html,
                HttpStatusCode.NotFound,
            )

            is PreviewFetchResult.Failure -> {
                log.warn { "Preview page lookup failed for $hash: ${result.detail}" }
                call.respondText(
                    renderErrorHtml(template, "UPSTREAM OFFLINE", "预览服务暂不可用", "稍后重新打开此页面即可重试。"),
                    ContentType.Text.Html,
                    HttpStatusCode.BadGateway,
                )
            }
        }
    }

    get("/images/{imageId}") {
        call.response.header("X-Content-Type-Options", "nosniff")
        val imageId = call.parameters["imageId"]?.lowercase()
        if (imageId == null || !WhatslinkImageClient.isValidImageId(imageId)) {
            call.respondText("Invalid image id", ContentType.Text.Plain, HttpStatusCode.BadRequest)
            return@get
        }

        try {
            val response = WhatslinkImageClient.fetch(http, imageId)
            if (response.status == HttpStatusCode.NotFound) {
                call.respondText("Image not found", ContentType.Text.Plain, HttpStatusCode.NotFound)
                return@get
            }
            if (!response.status.isSuccess()) {
                call.respondText("Image service unavailable", ContentType.Text.Plain, HttpStatusCode.BadGateway)
                return@get
            }

            val upstreamType = response.contentType()
            if (upstreamType == null || upstreamType.contentType != "image") {
                call.respondText("Invalid image response", ContentType.Text.Plain, HttpStatusCode.BadGateway)
                return@get
            }

            response.headers[HttpHeaders.CacheControl]?.let {
                call.response.header(HttpHeaders.CacheControl, it)
            } ?: call.response.header(HttpHeaders.CacheControl, "public, max-age=86400, immutable")
            response.headers[HttpHeaders.ETag]?.let {
                call.response.header(HttpHeaders.ETag, it)
            }
            call.respondBytes(response.body<ByteArray>(), upstreamType, HttpStatusCode.OK)
        } catch (error: Exception) {
            log.warn(error) { "Image proxy failed for $imageId" }
            call.respondText("Image service unavailable", ContentType.Text.Plain, HttpStatusCode.BadGateway)
        }
    }
}

private fun ApplicationCall.applyPageSecurityHeaders() {
    response.header(
        "Content-Security-Policy",
        "default-src 'none'; img-src 'self' data:; style-src 'unsafe-inline'; script-src 'unsafe-inline'; " +
                "base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
    )
    response.header("X-Content-Type-Options", "nosniff")
    response.header("Referrer-Policy", "no-referrer")
    response.header("X-Frame-Options", "DENY")
}
