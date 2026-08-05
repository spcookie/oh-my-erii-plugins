package omep.near

import ai.koog.prompt.dsl.prompt
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uesugi.common.LLMModelChoice
import uesugi.common.toolkit.JSON
import uesugi.onebot.core.message.buildMessage
import uesugi.spi.Meta
import uesugi.spi.annotation.useLLM
import uesugi.spi.sendMessage
import java.util.concurrent.ConcurrentHashMap

private val log = KotlinLogging.logger {}
private val groupLocks = ConcurrentHashMap<String, Mutex>()

private data class WordGenResult(val target: String, val hints: List<String>)

internal suspend fun startGame(meta: Meta, topicArgs: List<String>) {
    val groupId = meta.groupId
    val topic = topicArgs.joinToString(" ").trim()

    val llmResult = generateWord(topic)
    if (llmResult == null) {
        meta.sendMessage(buildMessage { text("生成题目失败，请重试") })
        return
    }

    val game = GameState(
        targetWord = llmResult.target,
        hints = llmResult.hints,
        releasedHintIndices = emptySet(),
        guessRecords = emptyList(),
        startedBy = meta.senderId ?: "",
        startedAt = System.currentTimeMillis(),
    )

    saveGame(groupId, game)
    getOrComputeTargetEmbedding(groupId, game.targetWord)

    log.info { "Game started in group $groupId: target=${game.targetWord}, topic=$topic" }
    renderAndSendGameCard(meta, game, won = false)
}

internal suspend fun handleGuess(meta: Meta, args: List<String>) {
    val groupId = meta.groupId
    val guessWord = args.joinToString(" ").trim()

    if (guessWord.isEmpty()) {
        meta.sendMessage(buildMessage { text("请输入要猜的词语") })
        return
    }

    val lock = groupLocks.computeIfAbsent(groupId) { Mutex() }

    lock.withLock {
        val current = loadGame(groupId)
        if (current == null) {
            meta.sendMessage(buildMessage { text("游戏已结束，发送 /near 开始新游戏") })
            return@withLock
        }

        val lower = guessWord.lowercase()
        val isDuplicate = current.guessRecords.any { it.guessWord.lowercase() == lower }
        if (isDuplicate) {
            meta.sendMessage(buildMessage { text("「${guessWord}」已经猜过了") })
            return@withLock
        }

        val targetEmb = getOrComputeTargetEmbedding(groupId, current.targetWord)
        val guessEmb = try {
            computeGuessEmbedding(guessWord)
        } catch (e: Exception) {
            log.error(e) { "Embedding failed for guess: $guessWord" }
            meta.sendMessage(buildMessage { text("相似度计算失败，请重试") })
            return@withLock
        }

        val similarity = cosineSimilarity(targetEmb, guessEmb)

        val nick = meta.senderId ?: ""
        val newRecord = GuessRecord(
            userId = meta.senderId ?: "",
            nick = nick,
            guessWord = guessWord,
            similarity = similarity,
        )
        val updatedRecords = current.guessRecords + newRecord

        val updatedHints = computeNewHints(
            current.releasedHintIndices,
            updatedRecords,
        )

        val updatedGame = current.copy(
            guessRecords = updatedRecords,
            releasedHintIndices = updatedHints,
        )

        saveGame(groupId, updatedGame)

        val isWin = guessWord.equals(current.targetWord, ignoreCase = true) || similarity >= 0.999

        if (isWin) {
            updateRankings(groupId, meta.senderId ?: "", nick)
            deleteGame(groupId)
            clearTargetEmbedding(groupId)
            log.info { "Game won in group $groupId by ${meta.senderId}: $guessWord" }
            renderAndSendGameCard(meta, updatedGame, won = true)
        } else {
            renderAndSendGameCard(meta, updatedGame, won = false)
        }
    }
}

private suspend fun generateWord(topic: String): WordGenResult? {
    val topicLine = if (topic.isNotEmpty()) "主题提示：$topic" else ""
    val result = try {
        val assistant = useLLM().execute(
            prompt("near-word") {
                system {
                    text(
                        """
                        你是一个猜词游戏主持人。生成一个词语和3条提示。
                        $topicLine
                        
                        规则：
                        - 目标词必须是常见的中文名词（2-4个字）
                        - 生成3条提示，从模糊到具体
                        - 提示不能包含目标词本身
                        
                        只返回JSON，不要其他内容：
                        {"target":"<词语>","hints":["<模糊提示>","<中等提示>","<具体提示>"]}
                        """.trimIndent()
                    )
                }
            },
            LLMModelChoice.Flash,
        )
        assistant.textContent()
    } catch (e: Exception) {
        log.error(e) { "LLM word generation failed" }
        return null
    }

    return try {
        val parsed = JSON.decodeFromString<WordGenResult>(result)
        if (parsed.target.isBlank() || parsed.hints.size != 3) null
        else parsed
    } catch (e: Exception) {
        log.error(e) { "Failed to parse LLM response: $result" }
        null
    }
}

internal fun computeNewHints(
    released: Set<Int>,
    records: List<GuessRecord>,
): Set<Int> {
    val count = records.size
    val maxSim = records.maxOfOrNull { it.similarity } ?: 0.0
    val thresholds = listOf(5 to 0.30, 10 to 0.50, 15 to 0.70)

    val newSet = released.toMutableSet()
    thresholds.forEachIndexed { i, (minGuesses, simCap) ->
        if (count >= minGuesses && maxSim < simCap && i !in newSet) {
            newSet.add(i)
        }
    }
    return newSet
}

private suspend fun updateRankings(groupId: String, userId: String, nick: String) {
    val rankings = loadRankings(groupId)
    val entries = rankings.entries.toMutableList()
    val idx = entries.indexOfFirst { it.userId == userId }
    if (idx >= 0) {
        entries[idx] = entries[idx].copy(wins = entries[idx].wins + 1, nick = nick)
    } else {
        entries.add(RankEntry(userId = userId, nick = nick, wins = 1))
    }
    entries.sortByDescending { it.wins }
    saveRankings(groupId, GroupRankings(entries))
}
