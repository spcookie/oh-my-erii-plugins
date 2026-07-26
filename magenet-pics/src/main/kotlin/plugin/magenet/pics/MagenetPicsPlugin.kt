@file:Definition(
    pluginId = "magenet-pics",
    version = "1.0.0",
    description = "Magnet 图片预览插件"
)

package plugin.magenet.pics

import com.typesafe.config.Config
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.*
import io.ktor.http.*
import uesugi.onebot.core.message.buildMessage
import uesugi.onebot.sdk.client.api.canSendMarkdown
import uesugi.onebot.sdk.client.api.sendGroupMsg
import uesugi.spi.Meta
import uesugi.spi.Server
import uesugi.spi.annotation.*
import uesugi.spi.getRefBot
import java.util.concurrent.atomic.AtomicBoolean

private const val TEMPLATE_RESOURCE = "magenet-pics.html"
private const val USAGE_MESSAGE = "用法：/pics <magnet 链接或 40 位 BTIH>"
private const val NOT_FOUND_MESSAGE = "未找到预览图片"
private const val SERVICE_UNAVAILABLE_MESSAGE = "预览服务暂不可用"

private val log = KotlinLogging.logger {}
private val btihRegex = Regex("^[0-9a-fA-F]{40}$")
private val magnetBtihRegex = Regex("(?i)(?:^|[?&])xt=urn:btih:([0-9a-f]{40})(?=&|\\s|$)")

private val routesReady = AtomicBoolean(false)
private val routeLock = Any()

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
        sendGroupText(meta, "插件配置错误：${error.message ?: "请检查 external-url"}")
        return
    }

    val http = useHttp()
    when (val result = MagnetPicsClient.lookupPreview(http, hash)) {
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
            ensureServerRoutes(server, http, template)
            val publicUrl = buildPublicPreviewUrl(settings.externalUrl, server.contextUrl, hash)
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
    val externalUrl = config.getString("external-url").trim()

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

    return ServiceSettings(externalUrl)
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

private fun ensureServerRoutes(
    server: Server,
    http: HttpClient,
    template: String,
) {
    if (routesReady.get()) return

    synchronized(routeLock) {
        if (routesReady.get()) return
        server.route {
            installMagenetPicsRoutes(http, template)
        }
        routesReady.set(true)
    }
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
