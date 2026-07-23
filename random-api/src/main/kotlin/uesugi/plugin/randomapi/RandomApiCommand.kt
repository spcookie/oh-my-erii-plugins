package uesugi.plugin.randomapi

import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.params.LLMParams
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.*
import kotlinx.coroutines.CancellationException
import org.pf4j.Extension
import uesugi.common.LLMModelChoice
import uesugi.onebot.core.message.buildMessage
import uesugi.onebot.sdk.client.api.sendGroupMsg
import uesugi.spi.*
import java.util.*

private val log = KotlinLogging.logger {}

@Extension(points = [AgentExtension::class])
class RandomApiCommand : CmdExtension<Unit, ArgParserHolder.Empty, RandomApiPlugin> {
    private var config: RandomApiConfig = RandomApiConfig()

    override val cmd: String
        get() = config.cmd

    override val alias: List<String>
        get() = config.aliases

    override fun onLoad(context: PluginContext) {
        config = RandomApiConfigLoader.load(context.config())
        context.chain { meta ->
            try {
                handle(context, meta)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                try {
                    meta.sendText("$cmd 调用失败，请稍后重试")
                } catch (notificationError: CancellationException) {
                    throw notificationError
                } catch (notificationError: Throwable) {
                    error.addSuppressed(notificationError)
                }
                val actionName = runCatching {
                    CommandResolver.parse(meta.input.orEmpty(), this@RandomApiCommand.config)?.action?.name
                }.getOrNull() ?: "unknown"
                log.warn(error) {
                    "Random API invocation failed (action=$actionName, group=${meta.groupId})"
                }
                throw error
            }
        }
    }

    private suspend fun handle(context: PluginContext, meta: Meta) {
        val invocation = CommandResolver.parse(meta.input.orEmpty(), config)
        val action = invocation?.action
        if (invocation == null || action == null) {
            meta.sendText(CommandResolver.usage(config))
            return
        }

        var resolved = PlaceholderResolver.resolve(action.placeholders, invocation.args)
        if (resolved.missingLlmEnabled.isNotEmpty()) {
            val llmValues = extractPlaceholdersWithLlm(context.llm, action, invocation.args, resolved.missingLlmEnabled)
            resolved = PlaceholderResolver.mergeLlmValues(action.placeholders, resolved, llmValues)
        }

        if (resolved.missingRequired.isNotEmpty()) {
            val missing = resolved.missingRequired.joinToString(", ") { it.name }
            meta.sendText("缺少参数：$missing")
            return
        }

        val request = RequestRenderer.render(action, resolved.values)
        val client = context.selectHttpClient(action)
        val response = RandomApiHttp.execute(
            client = client,
            request = request,
            timeoutMs = config.timeoutMs,
            maxRedirects = config.maxRedirects,
            maxBodyBytes = config.maxResponseBytes,
        )
        val extracted = ResponseExtractor.extract(action.response, response)

        if (extracted.isEmpty) {
            meta.sendText(action.response.emptyMessage)
            return
        }

        sendExtracted(meta, client, action, extracted)
    }

    private fun PluginContext.selectHttpClient(action: ApiAction): HttpClient =
        if (action.request.useProxy) with(this) { http.proxy } else http

    private suspend fun extractPlaceholdersWithLlm(
        llm: PromptExecutor,
        action: ApiAction,
        args: List<String>,
        placeholders: List<PlaceholderConfig>,
    ): Map<String, String> {
        val names = placeholders.joinToString("\n") { "- ${it.name}: ${it.description}" }
        val p = prompt("random_api_placeholder_extract", LLMParams(maxTokens = 512)) {
            system(
                """
                Extract missing command arguments as strict JSON.
                Return only one JSON object whose keys are placeholder names and values are strings.
                If a value cannot be inferred, omit that key.
                Action: ${action.name}
                Description: ${action.description}
                Placeholders:
                $names
                """.trimIndent()
            )
            user(args.joinToString(" "))
        }

        val text = llm.execute(p, LLMModelChoice.Lite).textContent()
        val json = text.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        return runCatching {
            val root = randomApiObjectMapper.readTree(json)
            if (!root.isObject) return@runCatching emptyMap()
            root.properties().asSequence()
                .filter { (_, value) -> value.isValueNode && !value.isNull }
                .associate { (name, value) -> name to value.asText() }
        }.getOrDefault(emptyMap())
    }

    private suspend fun sendExtracted(
        meta: Meta,
        client: HttpClient,
        action: ApiAction,
        extracted: ExtractedResult,
    ) {
        val order = action.send.order.ifEmpty { listOf("text", "resource") }
        for (part in order) {
            when (part.lowercase()) {
                "text" -> if (action.send.text.enabled && extracted.texts.isNotEmpty()) {
                    meta.sendText(extracted.texts.joinToString("\n").truncate(config.maxTextChars))
                }

                "resource" -> if (action.send.resource.enabled) {
                    for (resource in extracted.resources.take(config.maxResources)) {
                        meta.sendImage(client, resource)
                    }
                }
            }
        }
    }

    private suspend fun Meta.sendText(message: String) {
        roledBot.refBot.sendGroupMsg(groupId.toLong(), buildMessage { text(message) })
    }

    private suspend fun Meta.sendImage(client: HttpClient, resource: ResourceValue) {
        val bytes = when (resource) {
            is ResourceValue.Base64Data -> {
                require(resource.value.estimatedDecodedSize() <= config.maxResourceBytes) {
                    "resource exceeds max-resource-bytes"
                }
                Base64.getDecoder().decode(resource.value)
            }

            is ResourceValue.Bytes -> resource.value
            is ResourceValue.Url -> {
                val response = RandomApiHttp.downloadResource(
                    client = client,
                    url = resource.value,
                    timeoutMs = config.timeoutMs,
                    maxRedirects = config.maxRedirects,
                    maxBodyBytes = config.maxResourceBytes,
                )
                require(response.contentType.orEmpty().startsWith("image/", ignoreCase = true)) {
                    "resource is not an image"
                }
                response.body
            }
        }
        require(bytes.size <= config.maxResourceBytes) { "resource exceeds max-resource-bytes" }
        val base64 = Base64.getEncoder().encodeToString(bytes)
        roledBot.refBot.sendGroupMsg(groupId.toLong(), buildMessage { image("base64://$base64") })
    }

    private fun String.truncate(maxChars: Int): String =
        if (length <= maxChars) this else take(maxChars - 1) + "…"

    private fun String.estimatedDecodedSize(): Long =
        (length.toLong() * 3 / 4) - takeLast(2).count { it == '=' }
}
