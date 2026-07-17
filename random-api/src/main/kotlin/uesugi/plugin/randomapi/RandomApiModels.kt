package uesugi.plugin.randomapi

data class RandomApiConfig(
    val cmd: String = "random-api",
    val timeoutMs: Long = 15_000,
    val maxRedirects: Int = 5,
    val maxResponseBytes: Long = 10 * 1024 * 1024,
    val maxResourceBytes: Long = 10 * 1024 * 1024,
    val maxResources: Int = 3,
    val maxTextChars: Int = 4_000,
    val actions: List<ApiAction> = emptyList(),
) {
    val aliases: List<String>
        get() = actions.flatMap { it.aliases }.distinct()
}

data class ApiAction(
    val name: String,
    val aliases: List<String> = emptyList(),
    val description: String = "",
    val request: RequestConfig = RequestConfig(),
    val placeholders: List<PlaceholderConfig> = emptyList(),
    val response: ResponseConfig = ResponseConfig(),
    val send: SendConfig = SendConfig(),
)

data class RequestConfig(
    val method: String = "GET",
    val baseUrl: String? = null,
    val path: String? = null,
    val url: String? = null,
    val headers: Map<String, Any?> = emptyMap(),
    val query: Map<String, Any?> = emptyMap(),
    val body: Any? = null,
    val contentType: String = "application/json",
    val useProxy: Boolean = false,
)

data class PlaceholderConfig(
    val name: String,
    val description: String = "",
    val default: String? = null,
    val required: Boolean = false,
    val source: String = "auto",
    val position: Int? = null,
    val llm: LlmPlaceholderConfig = LlmPlaceholderConfig(),
)

data class LlmPlaceholderConfig(
    val enabled: Boolean = false,
)

data class ResponseConfig(
    val type: ResponseType = ResponseType.AUTO,
    val textPaths: List<String> = emptyList(),
    val resourcePaths: List<String> = emptyList(),
    val resourceKind: String = "image",
    val emptyMessage: String = "没有从 API 返回可发送内容",
)

enum class ResponseType {
    JSON,
    XML,
    TEXT,
    RESOURCE,
    AUTO;

    companion object {
        fun parse(value: String?): ResponseType =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: AUTO
    }
}

data class SendConfig(
    val text: SendSwitch = SendSwitch(),
    val resource: SendSwitch = SendSwitch(),
    val order: List<String> = listOf("text", "resource"),
)

data class SendSwitch(
    val enabled: Boolean = true,
)

data class Invocation(
    val action: ApiAction?,
    val args: List<String>,
)

data class PlaceholderResolution(
    val values: Map<String, String>,
    val missingRequired: List<PlaceholderConfig>,
    val missingLlmEnabled: List<PlaceholderConfig>,
)

data class RenderedRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val query: Map<String, String>,
    val body: Any?,
    val contentType: String,
)

data class RenderedHttpResponse(
    val status: Int,
    val finalUrl: String,
    val headers: Map<String, List<String>>,
    val contentType: String?,
    val body: ByteArray,
) {
    fun bodyText(): String = body.toString(Charsets.UTF_8)
}

data class ExtractedResult(
    val texts: List<String> = emptyList(),
    val resources: List<ResourceValue> = emptyList(),
) {
    val isEmpty: Boolean
        get() = texts.isEmpty() && resources.isEmpty()
}

sealed interface ResourceValue {
    data class Url(val value: String) : ResourceValue
    data class Base64Data(val value: String) : ResourceValue
    data class Bytes(val value: ByteArray) : ResourceValue {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Bytes) return false

            if (!value.contentEquals(other.value)) return false

            return true
        }

        override fun hashCode(): Int {
            return value.contentHashCode()
        }
    }
}
