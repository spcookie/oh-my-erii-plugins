package omep.near

import com.typesafe.config.Config

internal data class HintRuleConfig(
    val minGuesses: Int,
    val maxSimilarity: Double,
)

internal data class NearWordConfig(
    val recentGuessCapacity: Int = 10,
    val topicMaxLength: Int = 20,
    val guessMaxLength: Int = 4,
    val targetMinLength: Int = 2,
    val targetMaxLength: Int = 4,
    val gameTitleMaxLength: Int = 10,
    val hintAnswerCharacterLeakRatio: Double = 0.5,
    val hintRules: List<HintRuleConfig> = defaultHintRules,
    val fallbackHintInterval: Int = 5,
    val wordGenerationAttempts: Int = 3,
)

internal fun loadNearWordConfig(config: Config): NearWordConfig {
    val targetMinLength = config.positiveInt("target-min-length", 2)
    val hintRules = if (config.hasPath("hint-rules")) {
        config.getConfigList("hint-rules").mapNotNull { rule ->
            val guesses = rule.takeIf { it.hasPath("min-guesses") }?.getInt("min-guesses")
            val similarity = rule.takeIf { it.hasPath("max-similarity") }?.getDouble("max-similarity")
            if (guesses != null && guesses > 0 && similarity != null && similarity in 0.0..1.0) {
                HintRuleConfig(guesses, similarity)
            } else {
                null
            }
        }.takeIf { it.isNotEmpty() } ?: defaultHintRules
    } else {
        defaultHintRules
    }
    return NearWordConfig(
        recentGuessCapacity = config.positiveInt("recent-guess-capacity", 10),
        topicMaxLength = config.positiveInt("topic-max-length", 20),
        guessMaxLength = config.positiveInt("guess-max-length", 4),
        targetMinLength = targetMinLength,
        targetMaxLength = maxOf(targetMinLength, config.positiveInt("target-max-length", 4)),
        gameTitleMaxLength = config.positiveInt("game-title-max-length", 10),
        hintAnswerCharacterLeakRatio = config.unitInterval("hint-answer-character-leak-ratio", 0.5),
        hintRules = hintRules,
        fallbackHintInterval = config.positiveInt("fallback-hint-interval", 5),
        wordGenerationAttempts = config.positiveInt("word-generation-attempts", 3),
    )
}

private fun Config.positiveInt(path: String, default: Int): Int =
    takeIf { hasPath(path) }?.getInt(path)?.takeIf { it > 0 } ?: default

private fun Config.unitInterval(path: String, default: Double): Double =
    takeIf { hasPath(path) }?.getDouble(path)?.takeIf { it > 0.0 && it <= 1.0 } ?: default

private val defaultHintRules = listOf(
    HintRuleConfig(minGuesses = 5, maxSimilarity = 0.30),
    HintRuleConfig(minGuesses = 10, maxSimilarity = 0.50),
    HintRuleConfig(minGuesses = 15, maxSimilarity = 0.70),
)
