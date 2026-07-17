package uesugi.plugin.randomapi

import ai.koog.prompt.dsl.prompt
import ai.koog.prompt.executor.model.PromptExecutor
import ai.koog.prompt.params.LLMParams
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.pf4j.Extension
import uesugi.common.LLMModelChoice
import uesugi.onebot.core.message.buildMessage
import uesugi.onebot.sdk.client.api.sendGroupMsg
import uesugi.spi.AgentExtension
import uesugi.spi.ArgParserHolder
import uesugi.spi.CmdExtension
import uesugi.spi.Meta
import uesugi.spi.PluginContext
import java.util.Base64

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
            runCatching {
                handle(context, meta)
            }.onFailure { error ->
                log.warn(error) { "random-api command failed" }
                meta.sendText("random-api 调用失败：${error.message ?: error::class.simpleName}")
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
            resolved = PlaceholderResolver.resolve(action.placeholders, invocation.args).let { current ->
                val merged = current.values + llmValues.filterValues { it.isNotBlank() }
                current.copy(
                    values = merged,
                    missingRequired = action.placeholders.filter { it.required && merged[it.name].isNullOrBlank() },
                    missingLlmEnabled = emptyList(),
                )
            }
        }

        if (resolved.missingRequired.isNotEmpty()) {
            val missing = resolved.missingRequired.joinToString(", ") { it.name }
            meta.sendText("缺少参数：$missing")
            return
        }

        val request = RequestRenderer.render(action, resolved.values)
        val client = context.selectHttpClient(action)
        val response = RandomApiHttp.execute(client, request, config.timeoutMs, config.maxRedirects)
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
        val p = prompt("random_api_placeholder_extract", LLMParams(maxTokens = 2048)) {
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
        val json = text.substringAfter('{', "").substringBeforeLast('}', "")
        if (json.isBlank()) return emptyMap()
        return runCatching {
            randomApiObjectMapper.readValue("{$json}", Map::class.java)
                .mapKeys { it.key.toString() }
                .mapValues { it.value?.toString().orEmpty() }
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
                    meta.sendText(extracted.texts.joinToString("\n"))
                }

                "resource" -> if (action.send.resource.enabled) {
                    for (resource in extracted.resources) {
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
        val base64 = when (resource) {
            is ResourceValue.Base64Data -> resource.value
            is ResourceValue.Bytes -> Base64.getEncoder().encodeToString(resource.value)
            is ResourceValue.Url -> withContext(Dispatchers.IO) {
                val bytes = RandomApiHttp.downloadResource(client, resource.value, config.timeoutMs, config.maxRedirects)
                Base64.getEncoder().encodeToString(bytes)
            }
        }
        roledBot.refBot.sendGroupMsg(groupId.toLong(), buildMessage { image("base64://$base64") })
    }
}
