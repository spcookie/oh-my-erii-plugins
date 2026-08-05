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

@Cmd(name = "near")
suspend fun near(meta: Meta, args: List<String>) {
    val groupId = meta.groupId
    if (groupId.isBlank()) {
        meta.sendMessage(buildMessage { text("猜词游戏仅支持群聊") })
        return
    }

    val existingGame = loadGame(groupId)
    if (existingGame == null) {
        startGame(meta, args)
    } else {
        handleGuess(meta, args)
    }
}

@Cmd(name = "near-rank")
suspend fun nearRank(meta: Meta, args: List<String>) {
    val groupId = meta.groupId
    if (groupId.isBlank()) {
        meta.sendMessage(buildMessage { text("排行榜仅支持群聊") })
        return
    }

    val rankings = loadRankings(groupId)
    if (rankings.entries.isEmpty()) {
        meta.sendMessage(buildMessage { text("本群还没有人获胜过，来玩一局 /near 吧") })
        return
    }

    renderAndSendRankCard(meta, rankings)
}
