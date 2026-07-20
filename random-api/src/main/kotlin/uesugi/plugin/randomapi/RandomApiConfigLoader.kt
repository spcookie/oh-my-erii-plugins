package uesugi.plugin.randomapi

import com.typesafe.config.Config
import com.typesafe.config.ConfigObject
import com.typesafe.config.ConfigValue

object RandomApiConfigLoader {
    fun load(config: Config): RandomApiConfig {
        return RandomApiConfig(
            cmd = config.optString("cmd") ?: "random-api",
            timeoutMs = config.optLong("timeout-ms") ?: 15_000,
            maxRedirects = config.optInt("max-redirects") ?: 5,
            maxResponseBytes = config.optLong("max-response-bytes") ?: (10 * 1024 * 1024),
            maxResourceBytes = config.optLong("max-resource-bytes") ?: (10 * 1024 * 1024),
            maxResources = config.optInt("max-resources") ?: 3,
            maxTextChars = config.optInt("max-text-chars") ?: 4_000,
            actions = config.optConfigList("actions").map(::parseAction),
        ).also(RandomApiConfigValidator::validate)
    }

    private fun parseAction(config: Config): ApiAction =
        ApiAction(
            name = config.optString("name").orEmpty(),
            aliases = config.optStringList("aliases"),
            description = config.optString("description").orEmpty(),
            request = config.optConfig("request")?.let(::parseRequest) ?: RequestConfig(),
            placeholders = config.optConfigList("placeholders").map(::parsePlaceholder),
            response = config.optConfig("response")?.let(::parseResponse) ?: ResponseConfig(),
            send = config.optConfig("send")?.let(::parseSend) ?: SendConfig(),
        )

    private fun parseRequest(config: Config): RequestConfig =
        RequestConfig(
            method = config.optString("method") ?: "GET",
            baseUrl = config.optString("base-url"),
            path = config.optString("path"),
            url = config.optString("url"),
            headers = config.optObject("headers"),
            query = config.optObject("query"),
            body = config.optValue("body")?.toPlainValue(),
            contentType = config.optString("content-type") ?: "application/json",
            useProxy = config.optBoolean("use-proxy") ?: false,
        )

    private fun parsePlaceholder(config: Config): PlaceholderConfig =
        PlaceholderConfig(
            name = config.optString("name").orEmpty(),
            description = config.optString("description").orEmpty(),
            default = config.optString("default"),
            required = config.optBoolean("required") ?: false,
            source = config.optString("source") ?: "auto",
            position = config.optInt("position"),
            llm = LlmPlaceholderConfig(
                enabled = config.optBoolean("llm.enabled") ?: false,
            ),
        )

    private fun parseResponse(config: Config): ResponseConfig =
        ResponseConfig(
            type = ResponseType.parse(config.optString("type")),
            textPaths = config.optStringList("text-paths"),
            resourcePaths = config.optStringList("resource-paths"),
            resourceKind = config.optString("resource-kind") ?: "image",
            emptyMessage = config.optString("empty-message") ?: "没有从 API 返回可发送内容",
        )

    private fun parseSend(config: Config): SendConfig =
        SendConfig(
            text = SendSwitch(config.optBoolean("text.enabled") ?: true),
            resource = SendSwitch(config.optBoolean("resource.enabled") ?: true),
            order = config.optStringList("order").ifEmpty { listOf("text", "resource") },
        )

    private fun Config.optString(path: String): String? =
        if (hasPath(path)) getString(path).takeIf { it.isNotBlank() } else null

    private fun Config.optInt(path: String): Int? =
        if (hasPath(path)) getInt(path) else null

    private fun Config.optLong(path: String): Long? =
        if (hasPath(path)) getLong(path) else null

    private fun Config.optBoolean(path: String): Boolean? =
        if (hasPath(path)) getBoolean(path) else null

    private fun Config.optConfig(path: String): Config? =
        if (hasPath(path)) getConfig(path) else null

    private fun Config.optConfigList(path: String): List<Config> =
        if (hasPath(path)) getConfigList(path) else emptyList()

    private fun Config.optStringList(path: String): List<String> =
        if (hasPath(path)) getStringList(path).filter { it.isNotBlank() } else emptyList()

    private fun Config.optValue(path: String): ConfigValue? =
        if (hasPath(path)) getValue(path) else null

    private fun Config.optObject(path: String): Map<String, Any?> =
        if (hasPath(path)) getObject(path).toPlainMap() else emptyMap()

    private fun ConfigObject.toPlainMap(): Map<String, Any?> =
        entries.associate { (key, value) -> key to value.toPlainValue() }

    private fun ConfigValue.toPlainValue(): Any? {
        return when (val raw = unwrapped()) {
            is Map<*, *> -> raw.entries.associate { (key, value) -> key.toString() to normalize(value) }
            is List<*> -> raw.map(::normalize)
            else -> raw
        }
    }

    private fun normalize(value: Any?): Any? =
        when (value) {
            is Map<*, *> -> value.entries.associate { (key, nested) -> key.toString() to normalize(nested) }
            is List<*> -> value.map(::normalize)
            else -> value
        }
}
