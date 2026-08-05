package omep.near

import ai.koog.prompt.dsl.prompt
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import uesugi.common.LLMModelChoice
import uesugi.common.toolkit.JSON
import uesugi.onebot.core.message.buildMessage
import uesugi.spi.Meta
import uesugi.spi.annotation.useConfig
import uesugi.spi.annotation.useLLM
import uesugi.spi.sendMessage
import java.util.concurrent.ConcurrentHashMap

private val log = KotlinLogging.logger {}
private val groupLocks = ConcurrentHashMap<String, Mutex>()

@Serializable
private data class WordGenResult(val target: String, val title: String, val hints: List<String>)

internal suspend fun playNear(meta: Meta, args: List<String>) {
    val groupId = meta.groupId
    groupLocks.computeIfAbsent(groupId) { Mutex() }.withLock {
        val game = loadGame(groupId)
        if (game == null) {
            startGameLocked(meta, args)
        } else {
            handleGuessLocked(meta, game, args)
        }
    }
}

internal suspend fun playNextNear(meta: Meta, topicArgs: List<String>) {
    val groupId = meta.groupId
    groupLocks.computeIfAbsent(groupId) { Mutex() }.withLock {
        deleteGame(groupId)
        clearTargetEmbedding(groupId)
        startGameLocked(meta, topicArgs)
    }
}

private suspend fun startGameLocked(meta: Meta, topicArgs: List<String>) {
    val groupId = meta.groupId
    val config = loadNearWordConfig(useConfig()())
    val topic = trimCommandInput(topicArgs)
    if (!isWithinCharacterLimit(topic, config.topicMaxLength)) {
        meta.sendMessage(buildMessage { text("主题不能超过 ${config.topicMaxLength} 字") })
        return
    }

    val llmResult = generateWord(topic, loadRecentGuesses(groupId).words, config)
    if (llmResult == null) {
        meta.sendMessage(buildMessage { text("生成题目失败，请重试") })
        return
    }

    val game = GameState(
        targetWord = llmResult.target,
        title = llmResult.title,
        hints = llmResult.hints,
        releasedHintIndices = emptySet(),
        guessRecords = emptyList(),
        startedBy = meta.senderId ?: "",
        startedAt = System.currentTimeMillis(),
    )

    try {
        clearTargetEmbedding(groupId)
        getOrComputeTargetEmbedding(groupId, game.targetWord, game.hints)
        getOrComputeTargetWordEmbedding(groupId, game.targetWord)
    } catch (e: Exception) {
        log.error(e) { "Failed to create target embedding for group $groupId" }
        meta.sendMessage(buildMessage { text("题目已生成，但相似度服务暂不可用，请稍后重试") })
        return
    }

    saveGame(groupId, game)
    log.info { "Game started in group $groupId: target=${game.targetWord}, topic=$topic" }
    renderAndSendGameCard(meta, game, won = false)
}

private suspend fun handleGuessLocked(meta: Meta, current: GameState, args: List<String>) {
    val groupId = meta.groupId
    val config = loadNearWordConfig(useConfig()())
    val guessWord = trimCommandInput(args)

    if (guessWord.isEmpty()) {
        meta.sendMessage(buildMessage { text("请输入要猜的词语") })
        return
    }
    if (!isWithinCharacterLimit(guessWord, config.guessMaxLength)) {
        meta.sendMessage(buildMessage { text("猜词不能超过 ${config.guessMaxLength} 字") })
        return
    }

    val normalizedGuess = normalizeWord(guessWord)
    val isDuplicate = current.guessRecords.any { normalizeWord(it.guessWord) == normalizedGuess }
    if (isDuplicate) {
        meta.sendMessage(buildMessage { text("「${guessWord}」已经猜过了") })
        return
    }

    val isWin = normalizedGuess == normalizeWord(current.targetWord)
    // Exact lexical matches are definitive. This also lets a correct answer win
    // when the embedding service is temporarily unavailable.
    val similarity = if (isWin) {
        1.0
    } else {
        val targetContextEmb = try {
            getOrComputeTargetEmbedding(groupId, current.targetWord, current.hints)
        } catch (e: Exception) {
            log.error(e) { "Target embedding failed for group $groupId" }
            meta.sendMessage(buildMessage { text("相似度服务暂不可用，请稍后重试") })
            return
        }
        val targetWordEmb = try {
            getOrComputeTargetWordEmbedding(groupId, current.targetWord)
        } catch (e: Exception) {
            log.error(e) { "Target word embedding failed for group $groupId" }
            meta.sendMessage(buildMessage { text("相似度服务暂不可用，请稍后重试") })
            return
        }
        val guessEmb = try {
            computeGuessEmbedding(guessWord)
        } catch (e: Exception) {
            log.error(e) { "Embedding failed for guess: $guessWord" }
            meta.sendMessage(buildMessage { text("相似度计算失败，请重试") })
            return
        }
        twoStageSimilarity(
            targetWord = current.targetWord,
            guessWord = guessWord,
            wordSemanticSimilarity = cosineSimilarity(targetWordEmb, guessEmb),
            contextSemanticSimilarity = cosineSimilarity(targetContextEmb, guessEmb),
        )
    }
    val userId = meta.senderId.orEmpty()
    val nick = userId.ifBlank { "匿名玩家" }
    val newRecord = GuessRecord(
        userId = userId,
        nick = nick,
        guessWord = guessWord,
        similarity = similarity,
    )
    val updatedRecords = current.guessRecords + newRecord
    val hintRelease = computeHintRelease(
        released = current.releasedHintIndices,
        releasedAtGuesses = current.releasedHintAtGuesses,
        records = updatedRecords,
        config = config,
    )
    val updatedGame = current.copy(
        guessRecords = updatedRecords,
        releasedHintIndices = hintRelease.indices,
        releasedHintAtGuesses = hintRelease.releasedAtGuesses,
    )
    recordRecentGuess(groupId, guessWord, config.recentGuessCapacity)

    if (isWin) {
        updateRankings(groupId, userId, nick)
        deleteGame(groupId)
        clearTargetEmbedding(groupId)
        log.info { "Game won in group $groupId by ${meta.senderId}: $guessWord" }
        renderAndSendGameCard(meta, updatedGame, won = true)
    } else {
        saveGame(groupId, updatedGame)
        renderAndSendGameCard(meta, updatedGame, won = false)
    }
}

private suspend fun generateWord(topic: String, recentGuesses: List<String>, config: NearWordConfig): WordGenResult? {
    val topicLine = if (topic.isNotEmpty()) "主题提示：$topic" else ""
    val hintsJsonExample = (1..config.hintRules.size).joinToString(",") { "\"<提示$it>\"" }
    val excludedWords = recentGuesses.distinctBy(::normalizeWord)
    val excludedLine = excludedWords.takeIf { it.isNotEmpty() }
        ?.joinToString("、", prefix = "近期已猜过的词：", postfix = "。这些词禁止作为目标词。")
        .orEmpty()

    repeat(config.wordGenerationAttempts) {
        val result = try {
            val assistant = useLLM().execute(
                prompt("near-word") {
                    system {
                        text(
                            """
                            你是一个猜词游戏主持人。生成一个词语、一个范围标题和${config.hintRules.size}条提示。
                            $topicLine
                            $excludedLine

                            规则：
                            - 目标词必须是常见的中文名词（${config.targetMinLength}-${config.targetMaxLength}个字）
                            - 标题用于提示本轮猜词范围，必须是${config.gameTitleMaxLength}字以内的简短中文短语，不能直接泄露答案或名称构成
                            - 提示必须严格从模糊到具体：第1条只能给类别、场景或时间等宽泛信息；第2条只能给行为、用途或一般属性；最后一条才可给较有辨识度的特征
                            - 前两条提示都不能凭单条信息直接猜出答案；不要在第2条给出目标的典型外形、名称构成或唯一识别特征
                            - 提示不得包含目标词、别名、目标词的连续字片段，也不得拆开罗列目标词中的多个字来暗示答案
                            - 不得生成近期已猜过的词

                            只返回JSON，不要其他内容：
                            {"target":"<词语>","title":"<范围标题>","hints":[$hintsJsonExample]}
                            """.trimIndent()
                        )
                    }
                },
                LLMModelChoice.Lite,
            )
            assistant.textContent()
        } catch (e: Exception) {
            log.error(e) { "LLM word generation failed" }
            return null
        }

        parseWordGenResult(result, excludedWords, config)?.let { return it }
        log.warn { "Discarded invalid or recently guessed near-word target: $result" }
    }
    return null
}

private fun parseWordGenResult(result: String, excludedWords: List<String>, config: NearWordConfig): WordGenResult? {
    return try {
        val json = result.substringAfter('{', missingDelimiterValue = "").let { body ->
            if (body.isEmpty()) "" else "{${body.substringBeforeLast('}', missingDelimiterValue = "")}}"
        }
        val parsed = JSON.decodeFromString<WordGenResult>(json)
        parsed.takeIf { isValidWordGenResult(it, excludedWords, config) }?.let { value ->
            value.copy(target = value.target.trim(), title = value.title.trim(), hints = value.hints.map(String::trim))
        }
    } catch (e: Exception) {
        log.error(e) { "Failed to parse LLM response: $result" }
        null
    }
}

private fun isValidWordGenResult(result: WordGenResult, excludedWords: List<String>, config: NearWordConfig): Boolean {
    val target = result.target.trim()
    return target.length in config.targetMinLength..config.targetMaxLength && target.none(Char::isWhitespace) &&
            isValidGameTitle(result.title, target, config) &&
            result.hints.size == config.hintRules.size &&
            result.hints.all { hint -> isSafeHint(target, hint, config.hintAnswerCharacterLeakRatio) } &&
            excludedWords.none { normalizeWord(it) == normalizeWord(target) }
}

internal fun isValidGameTitle(title: String, targetWord: String, config: NearWordConfig): Boolean =
    title.count { !it.isWhitespace() } in 1..config.gameTitleMaxLength &&
            isSafeHint(targetWord, title, config.hintAnswerCharacterLeakRatio)

/** Reject literal answer leakage that a simple prompt instruction may miss. */
internal fun isSafeHint(targetWord: String, hint: String, characterLeakRatio: Double = 0.5): Boolean {
    val target = normalizeWord(targetWord)
    val normalizedHint = normalizeWord(hint)
    if (normalizedHint.isEmpty() || normalizedHint.contains(target)) return false

    val hasTargetFragment = target.windowed(size = 2, step = 1).any(normalizedHint::contains)
    if (hasTargetFragment) return false

    // Reject answer-character leakage proportionally, so the rule adapts when
    // the configured target-word length changes.
    val targetChars = target.toSet()
    val leakedRatio = targetChars.count(normalizedHint::contains).toDouble() / targetChars.size
    return leakedRatio < characterLeakRatio.coerceIn(Double.MIN_VALUE, 1.0)
}

internal fun normalizeWord(word: String): String = word
    .trim()
    .lowercase()
    .filterNot(Char::isWhitespace)

internal fun trimCommandInput(args: List<String>): String = args
    .map(String::trim)
    .filter(String::isNotEmpty)
    .joinToString(" ")

internal fun isWithinCharacterLimit(text: String, maxLength: Int): Boolean =
    text.count { !it.isWhitespace() } <= maxLength

internal data class HintRelease(
    val indices: Set<Int>,
    val releasedAtGuesses: Map<Int, Int>,
)

internal fun computeHintRelease(
    released: Set<Int>,
    releasedAtGuesses: Map<Int, Int>,
    records: List<GuessRecord>,
    config: NearWordConfig = NearWordConfig(),
): HintRelease {
    val count = records.size
    val maxSim = records.maxOfOrNull { it.similarity } ?: 0.0
    val nextHintIndex = config.hintRules.indices.firstOrNull { it !in released }
        ?: return HintRelease(released, releasedAtGuesses)

    val shouldRelease = when (nextHintIndex) {
        // The configured tiers are fallbacks for the first clue: a player who
        // is close to the answer should not be left without any clue forever.
        // Even if a later tier matches, only clue 1 is released here.
        0 -> config.hintRules.any { rule ->
            count >= rule.minGuesses && maxSim < rule.maxSimilarity
        }

        else -> {
            // Once the first clue is out, a close semantic hit must not lock
            // the rest of the clue sequence forever. Release one more clue
            // every five subsequent guesses.
            val previousReleasedAt = releasedAtGuesses[nextHintIndex - 1] ?: count
            count >= previousReleasedAt + config.fallbackHintInterval
        }
    }
    if (!shouldRelease) return HintRelease(released, releasedAtGuesses)

    return HintRelease(
        indices = released + nextHintIndex,
        releasedAtGuesses = releasedAtGuesses + (nextHintIndex to count),
    )
}

internal fun computeNewHints(released: Set<Int>, records: List<GuessRecord>): Set<Int> =
    computeHintRelease(released, emptyMap(), records).indices

private suspend fun updateRankings(groupId: String, userId: String, nick: String) {
    val rankings = loadRankings(groupId)
    val entries = rankings.entries.toMutableList()
    val idx = entries.indexOfFirst { it.userId == userId }
    if (idx >= 0) {
        entries[idx] = entries[idx].copy(wins = entries[idx].wins + 1, nick = nick)
    } else {
        entries.add(RankEntry(userId = userId, nick = nick, wins = 1))
    }
    entries.sortWith(compareByDescending<RankEntry> { it.wins }.thenBy { it.userId })
    saveRankings(groupId, GroupRankings(entries))
}
