package omep.near

import uesugi.spi.annotation.useVector
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

private val targetEmbeddings = ConcurrentHashMap<String, FloatArray>()

internal suspend fun getOrComputeTargetEmbedding(groupId: String, targetWord: String): FloatArray {
    targetEmbeddings[groupId]?.let { return it }
    val embedding = useVector().embedding(listOf(targetWord), emptyList())
    targetEmbeddings[groupId] = embedding
    return embedding
}

internal suspend fun computeGuessEmbedding(guessWord: String): FloatArray {
    return useVector().embedding(listOf(guessWord), emptyList())
}

internal fun cosineSimilarity(a: FloatArray, b: FloatArray): Double {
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
    return if (normA == 0.0 || normB == 0.0) 0.0 else dot / (sqrt(normA) * sqrt(normB))
}

internal fun clearTargetEmbedding(groupId: String) {
    targetEmbeddings.remove(groupId)
}
