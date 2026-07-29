package omep.randomapi

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.jayway.jsonpath.DocumentContext
import com.jayway.jsonpath.JsonPath
import com.jayway.jsonpath.PathNotFoundException
import org.w3c.dom.Document
import org.w3c.dom.NodeList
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
            return Invocation(action = aliasAction, args = args)
        }

        if (!command.equals(config.cmd, ignoreCase = true)) return null
        val actionName = args.firstOrNull()
        val action = config.actions.firstOrNull { it.name.equals(actionName, ignoreCase = true) }
        return Invocation(action = action, args = if (action == null) args else args.drop(1))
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
        val placeholderNames = placeholders.map { it.name }.filter { it.isNotBlank() }.toSet()
        val named = args.mapNotNull { token ->
            val index = token.indexOf('=')
            if (index <= 0) {
                null
            } else {
                val name = token.take(index)
                if (name !in placeholderNames) null else name to token.substring(index + 1)
            }
        }.toMap()
        val positional = args.filterNot { token ->
            val index = token.indexOf('=')
            index > 0 && token.take(index) in placeholderNames
        }

        val values = mutableMapOf<String, String>()
        for (placeholder in placeholders.filter { it.name.isNotBlank() }) {
            val value = when (placeholder.source.lowercase()) {
                "named" -> named[placeholder.name]
                "position" -> placeholder.position?.let(positional::getOrNull)
                "rest" -> positional.drop(placeholder.position ?: 0).joinToString(" ").takeIf { it.isNotBlank() }
                else -> named[placeholder.name]
                    ?: placeholder.position?.let(positional::getOrNull)
                    ?: if (placeholders.size == 1) positional.joinToString(" ").takeIf { it.isNotBlank() } else null
            } ?: placeholder.default

            if (!value.isNullOrBlank()) {
                values[placeholder.name] = value
            }
        }

        val missingRequired = placeholders.filter { it.required && values[it.name].isNullOrBlank() }
        val missingLlmEnabled = missingRequired.filter { it.llm.enabled }
        return PlaceholderResolution(values, missingRequired, missingLlmEnabled)
    }

    fun mergeLlmValues(
        placeholders: List<PlaceholderConfig>,
        resolution: PlaceholderResolution,
        llmValues: Map<String, String>,
    ): PlaceholderResolution {
        val allowedNames = resolution.missingLlmEnabled.map { it.name }.toSet()
        val inferred = llmValues.filter { (name, value) -> name in allowedNames && value.isNotBlank() }
        val merged = inferred + resolution.values
        return resolution.copy(
            values = merged,
            missingRequired = placeholders.filter { it.required && merged[it.name].isNullOrBlank() },
            missingLlmEnabled = emptyList(),
        )
    }
}

object RandomApiConfigValidator {
    fun validate(config: RandomApiConfig) {
        require(config.cmd.isValidCommandName()) { "cmd must be a non-blank command name without slash or whitespace" }
        require(config.timeoutMs > 0) { "timeout-ms must be positive" }
        require(config.maxRedirects >= 0) { "max-redirects must not be negative" }
        require(config.maxResponseBytes in 1..MAX_BODY_BYTES) {
            "max-response-bytes must be between 1 and $MAX_BODY_BYTES"
        }
        require(config.maxResourceBytes in 1..MAX_BODY_BYTES) {
            "max-resource-bytes must be between 1 and $MAX_BODY_BYTES"
        }
        require(config.maxResources > 0) { "max-resources must be positive" }
        require(config.maxTextChars > 0) { "max-text-chars must be positive" }

        requireDistinct(config.actions.map { it.name }, "action names")
        val aliases = mutableSetOf<String>()
        config.actions.forEach { action ->
            require(action.name.isValidCommandName()) { "invalid action name: ${action.name}" }
            require(action.aliases.none { it.equals(config.cmd, ignoreCase = true) }) {
                "action alias must not equal primary command: ${config.cmd}"
            }
            action.aliases.forEach { alias ->
                require(alias.isValidCommandName()) { "invalid action alias: $alias" }
                require(aliases.add(alias.lowercase())) { "duplicate action alias: $alias" }
            }

            val requestUrl = action.request.url ?: action.request.baseUrl
            require(!requestUrl.isNullOrBlank()) {
                "request.url or request.base-url is required for action ${action.name}"
            }
            require(action.request.method.uppercase() in ALLOWED_METHODS) {
                "unsupported request method for action ${action.name}: ${action.request.method}"
            }

            val placeholderNames = action.placeholders.map { it.name }
            requireDistinct(placeholderNames, "placeholder names in action ${action.name}")
            action.placeholders.forEach { placeholder ->
                require(placeholder.name.matches(PLACEHOLDER_NAME)) {
                    "invalid placeholder name in action ${action.name}: ${placeholder.name}"
                }
                require(placeholder.source.lowercase() in ALLOWED_SOURCES) {
                    "unsupported placeholder source for ${placeholder.name}: ${placeholder.source}"
                }
                require(!placeholder.source.equals("position", ignoreCase = true) || placeholder.position != null) {
                    "position source requires placeholder.position: ${placeholder.name}"
                }
                require(placeholder.position == null || placeholder.position >= 0) {
                    "placeholder position must not be negative: ${placeholder.name}"
                }
                require(!placeholder.llm.enabled || placeholder.required) {
                    "LLM extraction requires a required placeholder: ${placeholder.name}"
                }
            }

            require(action.response.resourceKind.equals("image", ignoreCase = true)) {
                "unsupported resource-kind for action ${action.name}: ${action.response.resourceKind}"
            }
            require(action.send.text.enabled || action.send.resource.enabled) {
                "at least one send target must be enabled for action ${action.name}"
            }
            val order = action.send.order.map(String::lowercase)
            require(order.all { it in SEND_PARTS }) { "send.order only supports text and resource" }
            require(order.distinct().size == order.size) { "send.order must not contain duplicates" }
            require(!action.send.text.enabled || "text" in order) { "send.order must include enabled text output" }
            require(!action.send.resource.enabled || "resource" in order) {
                "send.order must include enabled resource output"
            }
        }
    }

    private fun requireDistinct(values: List<String>, description: String) {
        val normalized = values.map(String::lowercase)
        require(normalized.distinct().size == normalized.size) { "duplicate $description" }
    }

    private fun String.isValidCommandName(): Boolean =
        isNotBlank() && '/' !in this && none(Char::isWhitespace)

    private val ALLOWED_METHODS = setOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")
    private val ALLOWED_SOURCES = setOf("auto", "named", "position", "rest")
    private val SEND_PARTS = setOf("text", "resource")
    private val PLACEHOLDER_NAME = Regex("[A-Za-z_][A-Za-z0-9_-]*")
    private const val MAX_BODY_BYTES = 100L * 1024 * 1024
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
            val name = match.groupValues[1]
            val raw = requireNotNull(values[name]) { "missing value for placeholder: $name" }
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

    private fun extractStructured(config: ResponseConfig, body: String, type: StructuredType): ExtractedResult {
        val extract: (String) -> List<Any?> = when (type) {
            StructuredType.JSON -> {
                val document = JsonPath.parse(body)
                val extractor = { path: String -> extractJsonPath(document, path) }
                extractor
            }

            StructuredType.XML -> {
                val document = parseXml(body)
                val extractor = { path: String -> extractXPath(document, path) }
                extractor
            }

            StructuredType.TEXT -> {
                { path -> if (path.isBlank() || path == "$") listOf(body) else emptyList() }
            }
        }
        return ExtractedResult(
            texts = config.textPaths.flatMap(extract).map { it.toString() }.filter(String::isNotBlank),
            resources = config.resourcePaths.flatMap(extract).mapNotNull { it?.toString()?.toResourceValue() },
        )
    }

    private fun extractResourceValues(config: ResponseConfig, response: RenderedHttpResponse): List<ResourceValue> =
        if (config.resourcePaths.isEmpty()) {
            listOf(ResourceValue.Bytes(response.body))
        } else {
            config.resourcePaths.flatMap { path ->
                if (path.isBlank() || path == "$") listOf(response.bodyText()) else emptyList()
            }
                .mapNotNull { it.toResourceValue() }
        }

    private fun extractJsonPath(document: DocumentContext, path: String): List<Any?> =
        try {
            flatten(document.read<Any?>(path))
        } catch (_: PathNotFoundException) {
            emptyList()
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
        factory.isXIncludeAware = false
        factory.isExpandEntityReferences = false
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(body.toByteArray(Charsets.UTF_8)))
    }

    private fun extractXPath(document: Document, path: String): List<String> {
        val result = XPathFactory.newInstance().newXPath().evaluate(path, document, XPathConstants.NODESET)
        val nodes = result as? NodeList ?: return emptyList()
        return (0 until nodes.length).mapNotNull { nodes.item(it)?.textContent?.trim()?.takeIf(String::isNotBlank) }
    }

    private fun String.toResourceValue(): ResourceValue? {
        val trimmed = trim()
        return when {
            trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true) ->
                ResourceValue.Url(trimmed)
            trimmed.startsWith("base64://", ignoreCase = true) ->
                ResourceValue.Base64Data(trimmed.substringAfter("://"))

            trimmed.startsWith("data:", ignoreCase = true) -> {
                val markerIndex = trimmed.indexOf(";base64,", ignoreCase = true)
                if (markerIndex < 0) null else ResourceValue.Base64Data(trimmed.substring(markerIndex + 8))
            }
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
