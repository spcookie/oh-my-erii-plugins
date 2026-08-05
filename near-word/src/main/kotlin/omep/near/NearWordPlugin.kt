@file:Definition(
    pluginId = "near-word",
    version = "1.0.0",
    description = "猜词游戏插件 - LLM出题，群成员猜词，嵌入向量计算相似度"
)

package omep.near

import uesugi.onebot.core.message.buildMessage
import uesugi.spi.Meta
import uesugi.spi.annotation.Cmd
import uesugi.spi.annotation.Definition
import uesugi.spi.sendMessage

@Cmd(name = "near", alias = ["n", "near-rank", "nr", "near-next", "nn"])
suspend fun near(meta: Meta, args: List<String>) {
    val groupId = meta.groupId
    if (groupId.isBlank()) {
        meta.sendMessage(buildMessage { text("猜词游戏仅支持群聊") })
        return
    }

    if (isNearRankCommand(meta.input)) {
        showRankings(meta)
    } else if (isNearNextCommand(meta.input)) {
        val command = if (meta.input.orEmpty().removePrefix("/").trim().startsWith("nn")) "nn" else "near-next"
        playNextNear(meta, commandArguments(meta.input, command))
    } else {
        playNear(meta, args)
    }
}

private suspend fun showRankings(meta: Meta) {
    val rankings = loadRankings(meta.groupId)
    if (rankings.entries.isEmpty()) {
        meta.sendMessage(buildMessage { text("本群还没有人获胜过，来玩一局 /near 吧") })
        return
    }
    renderAndSendRankCard(meta, rankings)
}

internal fun isNearRankCommand(input: String?): Boolean = input.orEmpty()
    .removePrefix("/")
    .trim()
    .let {
        it == "near-rank"
                || it == "nr"
                || it.startsWith("near-rank ")
                || it.startsWith("nr ")
    }

internal fun isNearNextCommand(input: String?): Boolean = input.orEmpty()
    .removePrefix("/")
    .trim()
    .let { it == "near-next" || it == "nn" || it.startsWith("near-next ") || it.startsWith("nn ") }

internal fun commandArguments(input: String?, command: String): List<String> = input.orEmpty()
    .removePrefix("/")
    .trim()
    .removePrefix(command)
    .trim()
    .split(Regex("\\s+"))
    .filter(String::isNotBlank)
