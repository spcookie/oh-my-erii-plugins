package uesugi.plugin.randomapi

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.jayway.jsonpath.JsonPath
import org.w3c.dom.Document
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.URLEncoder
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.xpath.XPathConstants
import javax.xml.xpath.XPathFactory

object CommandResolver {
    fun parse(input: String, config: RandomApiConfig): Invocation? {
        val withoutSlash = input.trim().removePrefix("/")
        if (withoutSlash.isBlank()) return null

        val tokens = withoutSlash.split(Regex("\\s+")).filter { it.isNotBlank() }
        val command = tokens.firstOrNull() ?: return null
        val args = tokens.drop(1)

        val aliasAction = config.actions.firstOrNull { action ->
            action.aliases.any { it.equals(command, ignoreCase = true) }
        }
        if (aliasAction != null) {
            return Invocation(command = command, action = aliasAction, args = args)
        }

        if (!command.equals(config.cmd, ignoreCase = true)) return null
        val actionName = args.firstOrNull()
        val action = config.actions.firstOrNull { it.name.equals(actionName, ignoreCase = true) }
        return Invocation(command = command, action = action, args = if (action == null) args else args.drop(1))
    }

    fun usage(config: RandomApiConfig): String {
        val actions = config.actions
            .filter { it.name.isNotBlank() }
            .joinToString("\n") { action ->
                val aliases = action.aliases.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = " /") ?: ""
                "- ${action.name}$aliases ${action.description}".trimEnd()
            }
            .ifBlank { "- 暂无已配置 action" }
        return "用法：/${config.cmd} <action> [参数]\n可用 action：\n$actions"
    }
}

object PlaceholderResolver {
    fun resolve(placeholders: List<PlaceholderConfig>, args: List<String>): PlaceholderResolution {
        val named = args.mapNotNull { token ->
            val index = token.indexOf('=')
            if (index <= 0) null else token.substring(0, index) to token.substring(index + 1)
        }.toMap()

        val values = mutableMapOf<String, String>()
        for (placeholder in placeholders.filter { it.name.isNotBlank() }) {
            val value = when (placeholder.source.lowercase()) {
                "named" -> named[placeholder.name]
                "position" -> placeholder.position?.let(args::getOrNull)
                "rest" -> args.drop(placeholder.position ?: 0).joinToString(" ").takeIf { it.isNotBlank() }
                else -> named[placeholder.name]
                    ?: placeholder.position?.let(args::getOrNull)
                    ?: if (placeholders.size == 1) args.joinToString(" ").takeIf { it.isNotBlank() } else null
            } ?: placeholder.default

            if (!value.isNullOrBlank()) {
                values[placeholder.name] = value
            }
        }

        val missingRequired = placeholders.filter { it.required && values[it.name].isNullOrBlank() }
        val missingLlmEnabled = missingRequired.filter { it.llm.enabled }
        return PlaceholderResolution(values, missingRequired, missingLlmEnabled)
    }
}

object RequestRenderer {
    fun render(action: ApiAction, values: Map<String, String>): RenderedRequest {
        val request = action.request
        val baseUrl = request.url ?: joinUrl(request.baseUrl.orEmpty(), request.path.orEmpty())
        require(baseUrl.isNotBlank()) { "request.url or request.base-url is required for action ${action.name}" }

        return RenderedRequest(
            method = request.method.uppercase(),
            url = renderTemplate(baseUrl, values, encodePath = true),
            headers = request.headers.mapValues { (_, value) -> renderValue(value, values).toString() },
            query = request.query.mapValues { (_, value) -> renderValue(value, values).toString() },
            body = request.body?.let { renderValue(it, values) },
            contentType = request.contentType,
        )
    }

    private fun joinUrl(baseUrl: String, path: String): String =
        when {
            baseUrl.isBlank() -> path
            path.isBlank() -> baseUrl
            baseUrl.endsWith("/") && path.startsWith("/") -> baseUrl + path.drop(1)
            !baseUrl.endsWith("/") && !path.startsWith("/") -> "$baseUrl/$path"
            else -> baseUrl + path
        }

    fun renderValue(value: Any?, values: Map<String, String>): Any? =
        when (value) {
            is String -> renderTemplate(value, values)
            is Map<*, *> -> value.entries.associate { (key, nested) -> key.toString() to renderValue(nested, values) }
            is List<*> -> value.map { renderValue(it, values) }
            else -> value
        }

    private fun renderTemplate(value: String, values: Map<String, String>, encodePath: Boolean = false): String =
        PLACEHOLDER.replace(value) { match ->
            val raw = values[match.groupValues[1]] ?: match.value
            if (encodePath) encodePathPart(raw) else raw
        }

    private fun encodePathPart(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    private val PLACEHOLDER = Regex("\\{([A-Za-z_][A-Za-z0-9_-]*)}")
}

object ResponseExtractor {
    fun extract(config: ResponseConfig, response: RenderedHttpResponse): ExtractedResult {
        val type = resolveType(config.type, response.contentType)
        return when (type) {
            ResponseType.JSON -> extractStructured(config, response.bodyText(), StructuredType.JSON)
            ResponseType.XML -> extractStructured(config, response.bodyText(), StructuredType.XML)
            ResponseType.TEXT -> ExtractedResult(
                texts = config.textPaths.takeIf { it.isNotEmpty() }
                    ?.let { extractStructured(config, response.bodyText(), StructuredType.TEXT).texts }
                    ?: listOf(response.bodyText()).filter { it.isNotBlank() }
            )
            ResponseType.RESOURCE -> ExtractedResult(resources = extractResourceValues(config, response))
            ResponseType.AUTO -> error("AUTO response type should have been resolved")
        }
    }

    private fun resolveType(type: ResponseType, contentType: String?): ResponseType {
        if (type != ResponseType.AUTO) return type
        val normalized = contentType.orEmpty().lowercase()
        return when {
            "json" in normalized -> ResponseType.JSON
            "xml" in normalized || "html" in normalized -> ResponseType.XML
            normalized.startsWith("image/") || normalized.startsWith("application/octet-stream") -> ResponseType.RESOURCE
            else -> ResponseType.TEXT
        }
    }

    private fun extractStructured(config: ResponseConfig, body: String, type: StructuredType): ExtractedResult =
        ExtractedResult(
            texts = config.textPaths.flatMap { extractPath(body, it, type) }.map { it.toString() }.filter { it.isNotBlank() },
            resources = config.resourcePaths.flatMap { extractPath(body, it, type) }.mapNotNull { it?.toString()?.toResourceValue() },
        )

    private fun extractResourceValues(config: ResponseConfig, response: RenderedHttpResponse): List<ResourceValue> =
        if (config.resourcePaths.isEmpty()) {
            listOf(ResourceValue.Bytes(response.body))
        } else {
            config.resourcePaths.flatMap { extractPath(response.bodyText(), it, StructuredType.TEXT) }
                .mapNotNull { it?.toString()?.toResourceValue() }
        }

    private fun extractPath(body: String, path: String, type: StructuredType): List<Any?> =
        when (type) {
            StructuredType.JSON -> flatten(JsonPath.parse(body).read<Any?>(path))
            StructuredType.XML -> extractXPath(parseXml(body), path)
            StructuredType.TEXT -> if (path.isBlank() || path == "$") listOf(body) else emptyList()
        }

    private fun flatten(value: Any?): List<Any?> =
        when (value) {
            null -> emptyList()
            is Iterable<*> -> value.flatMap(::flatten)
            is Array<*> -> value.flatMap(::flatten)
            else -> listOf(value)
        }

    private fun parseXml(body: String): Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(body.toByteArray(Charsets.UTF_8)))
    }

    private fun extractXPath(document: Document, path: String): List<String> {
        val result = XPathFactory.newInstance().newXPath().evaluate(path, document, XPathConstants.NODESET)
        val nodes = result as? org.w3c.dom.NodeList ?: return emptyList()
        return (0 until nodes.length).mapNotNull { nodes.item(it)?.textContent?.trim()?.takeIf(String::isNotBlank) }
    }

    private fun String.toResourceValue(): ResourceValue? {
        val trimmed = trim()
        return when {
            trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) ->
                ResourceValue.Url(trimmed)
            trimmed.startsWith("base64://", ignoreCase = true) ->
                ResourceValue.Base64Data(trimmed.removePrefix("base64://"))
            trimmed.startsWith("data:", ignoreCase = true) && ";base64," in trimmed ->
                ResourceValue.Base64Data(trimmed.substringAfter(";base64,"))
            trimmed.isNotBlank() -> ResourceValue.Base64Data(trimmed)
            else -> null
        }
    }

    private enum class StructuredType {
        JSON,
        XML,
        TEXT
    }
}

object RedirectResolver {
    fun nextUrl(currentUrl: String, status: Int, location: String?): String? {
        if (status !in REDIRECT_STATUSES || location.isNullOrBlank()) return null
        return URI(currentUrl).resolve(location).toString()
    }

    private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
}

internal val randomApiObjectMapper = jacksonObjectMapper()
