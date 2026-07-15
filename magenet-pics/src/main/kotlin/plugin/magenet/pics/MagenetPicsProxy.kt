@file:Definition(
    pluginId = "magenet-pics",
    version = "1.0.0",
    description = "Magnet 图片预览插件"
)

package plugin.magenet.pics

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty
import com.typesafe.config.Config
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.routing.Route
import uesugi.onebot.core.message.buildMessage
import uesugi.onebot.sdk.client.api.canSendMarkdown
import uesugi.onebot.sdk.client.api.sendGroupMsg
import uesugi.spi.Meta
import uesugi.spi.Server
import uesugi.spi.annotation.*
import uesugi.spi.getRefBot
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private const val TEMPLATE_RESOURCE = "magenet-pics.html"
private const val USAGE_MESSAGE = "用法：/pics <magnet 链接或 40 位 BTIH>"
private const val NOT_FOUND_MESSAGE = "未找到预览图片"
private const val SERVICE_UNAVAILABLE_MESSAGE = "预览服务暂不可用"

private val log = KotlinLogging.logger {}
private val btihRegex = Regex("^[0-9a-fA-F]{40}$")
private val magnetBtihRegex = Regex("(?i)(?:^|[?&])xt=urn:btih:([0-9a-f]{40})(?=&|\\s|$)")
private val imageProxyRegex = Regex("^/api/images/([0-9a-fA-F]{32})$")
private val imageIdRegex = Regex("^[0-9a-fA-F]{32}$")

private val routesReady = AtomicBoolean(false)
private val routeLock = Any()
private val activeSettings = AtomicReference<ServiceSettings?>()

internal data class ServiceSettings(
    val host: String,
    val port: Int,
    val externalUrl: String,
)

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class MagnetPreview(
    @field:JsonProperty("hash") val hash: String = "",
    @field:JsonProperty("magnet") val magnet: String = "",
    @field:JsonProperty("title") val title: String = "",
    @field:JsonProperty("size") val size: String = "",
    @field:JsonProperty("screenshots") val screenshots: List<MagnetScreenshot> = emptyList(),
)

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class MagnetScreenshot(
    @field:JsonProperty("time") val time: Double = 0.0,
    @field:JsonProperty("url") val url: String = "",
    @field:JsonProperty("proxyUrl") val proxyUrl: String = "",
)

internal sealed interface PreviewFetchResult {
    data class Success(val preview: MagnetPreview) : PreviewFetchResult
    data object NotFound : PreviewFetchResult
    data class Failure(val detail: String) : PreviewFetchResult
}

@Cmd(name = "pics")
suspend fun pics(meta: Meta, args: List<String>) {
    val hash = extractBtih(args.joinToString(" "))
    if (hash == null) {
        sendGroupText(meta, USAGE_MESSAGE)
        return
    }

    val settings = try {
        readSettings(useConfig()())
    } catch (error: Exception) {
        log.error(error) { "Invalid magenet-pics configuration" }
        sendGroupText(meta, "插件配置错误：${error.message ?: "请检查 host、port 和 external-url"}")
        return
    }

    val http = useHttp()
    when (val result = fetchPreview(http, settings, hash)) {
        is PreviewFetchResult.NotFound -> sendGroupText(meta, NOT_FOUND_MESSAGE)
        is PreviewFetchResult.Failure -> {
            log.warn { "Preview lookup failed for $hash: ${result.detail}" }
            sendGroupText(meta, SERVICE_UNAVAILABLE_MESSAGE)
        }

        is PreviewFetchResult.Success -> {
            val server = useServer()
            val template = useConfig().readResource(TEMPLATE_RESOURCE)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            ensureServerRoutes(server, http, settings, template)
            val publicUrl = buildPublicPreviewUrl(settings.externalUrl, server.url, hash)
            sendPreviewLink(meta, publicUrl)
        }
    }
}

internal fun extractBtih(input: String?): String? {
    val candidate = input?.trim().orEmpty()
    if (candidate.isEmpty()) return null
    if (btihRegex.matches(candidate)) return candidate.lowercase()
    if (!candidate.startsWith("magnet:?", ignoreCase = true)) return null
    return magnetBtihRegex.find(candidate)?.groupValues?.get(1)?.lowercase()
}

internal fun readSettings(config: Config): ServiceSettings {
    val host = config.getString("host").trim()
    val port = config.getInt("port")
    val externalUrl = config.getString("external-url").trim()

    require(host.isNotEmpty()) { "host 不能为空" }
    require("://" !in host) { "host 不能包含协议" }
    require(port in 1..65535) { "port 必须在 1..65535 之间" }

    if (externalUrl.isNotEmpty()) {
        val url = runCatching { Url(externalUrl) }
            .getOrElse { throw IllegalArgumentException("external-url 不是有效 URL", it) }
        require(url.protocol == URLProtocol.HTTP || url.protocol == URLProtocol.HTTPS) {
            "external-url 仅支持 HTTP 或 HTTPS"
        }
        require(url.host.isNotEmpty()) { "external-url 必须包含主机名" }
        require(url.parameters.isEmpty() && url.fragment.isEmpty()) {
            "external-url 不能包含查询参数或片段"
        }
    }

    return ServiceSettings(host, port, externalUrl)
}

internal fun buildPublicPreviewUrl(externalUrl: String, serverUrl: URLBuilder, hash: String): String {
    val serverPath = serverUrl.pathSegments.filter { it.isNotEmpty() }
    val builder = URLBuilder().apply {
        if (externalUrl.isBlank()) {
            takeFrom(serverUrl.buildString())
        } else {
            takeFrom(externalUrl.trim())
            appendPathSegments(*serverPath.toTypedArray())
        }
        appendPathSegments("previews", hash)
    }
    return builder.buildString()
}

internal fun upstreamPreviewUrl(settings: ServiceSettings, hash: String): String =
    upstreamUrl(settings, "api", "previews", hash)

internal fun upstreamImageUrl(settings: ServiceSettings, imageId: String): String =
    upstreamUrl(settings, "api", "images", imageId)

private fun upstreamUrl(settings: ServiceSettings, vararg segments: String): String =
    URLBuilder().apply {
        protocol = URLProtocol.HTTP
        host = settings.host
        port = settings.port
        appendPathSegments(*segments)
    }.buildString()

internal suspend fun fetchPreview(
    http: HttpClient,
    settings: ServiceSettings,
    hash: String,
): PreviewFetchResult = try {
    val response = http.get(upstreamPreviewUrl(settings, hash))
    when {
        response.status == HttpStatusCode.NotFound -> PreviewFetchResult.NotFound
        !response.status.isSuccess() -> PreviewFetchResult.Failure("upstream returned ${response.status}")
        else -> {
            val preview = response.body<MagnetPreview>()
            PreviewFetchResult.Success(preview.copy(hash = hash))
        }
    }
} catch (error: Exception) {
    PreviewFetchResult.Failure(error.message ?: error::class.simpleName.orEmpty())
}

private fun ensureServerRoutes(
    server: Server,
    http: HttpClient,
    settings: ServiceSettings,
    template: String,
) {
    activeSettings.set(settings)
    if (routesReady.get()) return

    synchronized(routeLock) {
        if (routesReady.get()) return
        server.route {
            installMagenetPicsRoutes(
                http = http,
                settingsProvider = { activeSettings.get() ?: settings },
                template = template,
            )
        }
        routesReady.set(true)
    }
}

internal fun Route.installMagenetPicsRoutes(
    http: HttpClient,
    settingsProvider: () -> ServiceSettings,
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

        when (val result = fetchPreview(http, settingsProvider(), hash)) {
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
        if (imageId == null || !imageIdRegex.matches(imageId)) {
            call.respondText("Invalid image id", ContentType.Text.Plain, HttpStatusCode.BadRequest)
            return@get
        }

        try {
            val response = http.get(upstreamImageUrl(settingsProvider(), imageId))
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

internal fun renderPreviewHtml(template: String, preview: MagnetPreview): String {
    val validScreenshots = preview.screenshots.mapNotNull { screenshot ->
        imageProxyRegex.matchEntire(screenshot.proxyUrl)?.groupValues?.get(1)?.lowercase()
    }

    val gallery = if (validScreenshots.isEmpty()) {
        statePanel("NO FRAMES", "还没有可展示的预览", "上游返回了条目，但没有有效的代理图片。")
    } else {
        validScreenshots.mapIndexed { index, imageId -> frameHtml(index, imageId) }.joinToString("\n")
    }

    return fillTemplate(
        template,
        mapOf(
            "PAGE_TITLE" to htmlEscape(preview.title.ifBlank { "Magnet 图片预览" }),
            "PAGE_CLASS" to "",
            "EYEBROW" to "MAGNET CONTACT SHEET",
            "TITLE" to htmlEscape(preview.title.ifBlank { "未命名条目" }),
            "SIZE" to htmlEscape(preview.size.ifBlank { "大小未知" }),
            "HASH" to htmlEscape(preview.hash),
            "COUNT" to validScreenshots.size.toString().padStart(2, '0'),
            "GALLERY" to gallery,
        ),
    )
}

internal fun renderErrorHtml(
    template: String,
    eyebrow: String,
    title: String,
    detail: String,
): String = fillTemplate(
    template,
    mapOf(
        "PAGE_TITLE" to htmlEscape(title),
        "PAGE_CLASS" to "is-error",
        "EYEBROW" to htmlEscape(eyebrow),
        "TITLE" to htmlEscape(title),
        "SIZE" to "暂无数据",
        "HASH" to "—",
        "COUNT" to "00",
        "GALLERY" to statePanel(eyebrow, title, detail),
    ),
)

private fun fillTemplate(template: String, values: Map<String, String>): String =
    values.entries.fold(template) { html, (key, value) -> html.replace("@@$key@@", value) }

private fun frameHtml(index: Int, imageId: String): String {
    val frameNumber = (index + 1).toString().padStart(2, '0')
    return """
        <article class="frame" data-frame>
          <div class="frame-media">
            <img src="../images/$imageId" alt="预览图片 ${index + 1}" loading="lazy" decoding="async">
            <div class="load-error" role="status">图片加载失败</div>
          </div>
          <button class="reveal" type="button" data-reveal aria-pressed="false" aria-label="显示第 ${index + 1} 张原图">
            <svg class="icon icon-eye" aria-hidden="true"><use href="#icon-eye"></use></svg>
            <svg class="icon icon-eye-off" aria-hidden="true"><use href="#icon-eye-off"></use></svg>
          </button>
          <div class="frame-caption"><span>FRAME $frameNumber</span><span>HIDDEN</span></div>
        </article>
    """.trimIndent()
}

private fun statePanel(code: String, title: String, detail: String): String = """
    <section class="state-panel" role="status">
      <span class="state-code">${htmlEscape(code)}</span>
      <h2>${htmlEscape(title)}</h2>
      <p>${htmlEscape(detail)}</p>
    </section>
""".trimIndent()

internal fun htmlEscape(value: String): String = value
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")
    .replace("'", "&#39;")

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

private suspend fun sendGroupText(meta: Meta, message: String) {
    meta.getRefBot().sendGroupMsg(
        meta.groupId.toLong(),
        buildMessage { text(message) },
    )
}

private suspend fun sendPreviewLink(meta: Meta, publicUrl: String) {
    val bot = meta.getRefBot()
    val supportsMarkdown = try {
        bot.canSendMarkdown()
    } catch (error: Exception) {
        log.debug(error) { "Markdown capability check failed, falling back to plain text" }
        false
    }

    val message = if (supportsMarkdown) {
        buildMessage { markdown("[图片预览]($publicUrl)") }
    } else {
        buildMessage { text("图片预览：$publicUrl") }
    }
    bot.sendGroupMsg(meta.groupId.toLong(), message)
}
