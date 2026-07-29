@file:Definition(
    pluginId = "zine",
    version = "1.0.0",
    description = "zine 风格卡片生成"
)

package omep.zine

import ai.koog.prompt.dsl.prompt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uesugi.common.LLMModelChoice
import uesugi.spi.Meta
import uesugi.spi.annotation.Cmd
import uesugi.spi.annotation.Definition
import uesugi.spi.annotation.useConfig
import uesugi.spi.annotation.useLLM
import uesugi.spi.callLLMRoute

@Cmd("zine")
suspend fun execute(mate: Meta, args: List<String>) {
    val zineSystemPrompt = withContext(Dispatchers.IO) {
        useConfig().readResource("zine-prompt.md").readAllBytes().decodeToString()
    }
    val prompt = prompt("zine") {
        system {
            text(zineSystemPrompt)
        }
        user {
            text("请生成一张 zine 风格的卡片提示词，内容如下：${args.joinToString(" ")}")
        }
    }
    val assistantMessage = useLLM().execute(prompt, LLMModelChoice.Pro)
    val result = assistantMessage.textContent()

    mate.callLLMRoute("create_image", input = result)
}