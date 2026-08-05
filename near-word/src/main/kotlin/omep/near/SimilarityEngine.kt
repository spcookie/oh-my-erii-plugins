package omep.near

import uesugi.spi.annotation.useVector
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

private val targetEmbeddings = ConcurrentHashMap<String, FloatArray>()

private const val WORD_SEMANTIC_WEIGHT = 0.76
private const val CONTEXT_SEMANTIC_WEIGHT = 0.12
private const val LEXICAL_WEIGHT = 0.12

internal suspend fun getOrComputeTargetEmbedding(
    groupId: String,
    targetWord: String,
    hints: List<String>,
): FloatArray {
    val semanticText = targetSemanticText(targetWord, hints)
    val cacheKey = "$groupId:context:$semanticText"
    targetEmbeddings[cacheKey]?.let { return it }
    val embedding = useVector().embedding(listOf(semanticText), emptyList())
    targetEmbeddings[cacheKey] = embedding
    return embedding
}

internal suspend fun getOrComputeTargetWordEmbedding(groupId: String, targetWord: String): FloatArray {
    val normalizedTarget = normalizeWord(targetWord)
    val cacheKey = "$groupId:word:$normalizedTarget"
    targetEmbeddings[cacheKey]?.let { return it }
    val embedding = useVector().embedding(listOf(normalizedTarget), emptyList())
    targetEmbeddings[cacheKey] = embedding
    return embedding
}

internal suspend fun computeGuessEmbedding(guessWord: String): FloatArray {
    return useVector().embedding(listOf(normalizeWord(guessWord)), emptyList())
}

/** Builds a richer target representation without another LLM call per guess. */
internal fun targetSemanticText(targetWord: String, hints: List<String>): String = buildString {
    append("词语：")
    append(normalizeWord(targetWord))
    hints.filter(String::isNotBlank).take(3).takeIf { it.isNotEmpty() }?.let {
        append("。语义线索：")
        append(it.joinToString("；"))
    }
}

internal fun cosineSimilarity(a: FloatArray, b: FloatArray): Double {
    if (a.isEmpty() || a.size != b.size) return 0.0
    var dot = 0.0
    var normA = 0.0
    var normB = 0.0
    for (i in a.indices) {
        val va = a[i].toDouble()
        val vb = b[i].toDouble()
        dot += va * vb
        normA += va * va
        normB += vb * vb
    }
    return if (normA == 0.0 || normB == 0.0) 0.0
    else (dot / (sqrt(normA) * sqrt(normB))).coerceIn(0.0, 1.0)
}

/**
 * The short-word semantic score is the principal signal. Contextual semantics
 * resolves ambiguous words, while character overlap supplies a small correction
 * for closely spelled Chinese words and abbreviations.
 */
internal fun twoStageSimilarity(
    targetWord: String,
    guessWord: String,
    wordSemanticSimilarity: Double,
    contextSemanticSimilarity: Double,
): Double {
    val target = normalizeWord(targetWord)
    val guess = normalizeWord(guessWord)
    if (target.isEmpty() || guess.isEmpty()) return 0.0
    if (target == guess) return 1.0
    return (wordSemanticSimilarity.coerceIn(0.0, 1.0) * WORD_SEMANTIC_WEIGHT +
            contextSemanticSimilarity.coerceIn(0.0, 1.0) * CONTEXT_SEMANTIC_WEIGHT +
            characterOverlapSimilarity(target, guess) * LEXICAL_WEIGHT)
        .coerceIn(0.0, 1.0)
}

internal fun characterOverlapSimilarity(a: String, b: String): Double {
    val charsA = a.toSet()
    val charsB = b.toSet()
    if (charsA.isEmpty() || charsB.isEmpty()) return 0.0
    return (2.0 * charsA.intersect(charsB).size) / (charsA.size + charsB.size)
}

internal fun clearTargetEmbedding(groupId: String) {
    targetEmbeddings.keys.removeIf { it.startsWith("$groupId:") }
}
