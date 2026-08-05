package omep.near

import kotlinx.serialization.Serializable
import uesugi.common.toolkit.JSON
import uesugi.spi.annotation.useKv

@Serializable
data class GameState(
    val targetWord: String,
    val title: String = "本轮猜词",
    val hints: List<String>,
    val releasedHintIndices: Set<Int>,
    val releasedHintAtGuesses: Map<Int, Int> = emptyMap(),
    val guessRecords: List<GuessRecord>,
    val startedBy: String,
    val startedAt: Long,
)

@Serializable
data class GuessRecord(
    val userId: String,
    val nick: String,
    val guessWord: String,
    val similarity: Double,
)

@Serializable
data class GroupRankings(
    val entries: List<RankEntry>,
)

@Serializable
data class RankEntry(
    val userId: String,
    val nick: String,
    val wins: Int,
)

@Serializable
data class RecentGuesses(
    val words: List<String> = emptyList(),
)

internal suspend fun loadGame(groupId: String): GameState? {
    val raw = useKv().get(gameKey(groupId)) ?: return null
    return runCatching { JSON.decodeFromString<GameState>(raw) }.getOrNull()
}

internal suspend fun saveGame(groupId: String, game: GameState) {
    useKv().set(gameKey(groupId), JSON.encodeToString(GameState.serializer(), game))
}

internal suspend fun deleteGame(groupId: String) {
    useKv().delete(gameKey(groupId))
}

internal suspend fun loadRankings(groupId: String): GroupRankings {
    val raw = useKv().get(rankKey(groupId)) ?: return GroupRankings(emptyList())
    return runCatching { JSON.decodeFromString<GroupRankings>(raw) }.getOrDefault(GroupRankings(emptyList()))
}

internal suspend fun saveRankings(groupId: String, rankings: GroupRankings) {
    useKv().set(rankKey(groupId), JSON.encodeToString(GroupRankings.serializer(), rankings))
}

internal suspend fun loadRecentGuesses(groupId: String): RecentGuesses {
    val raw = useKv().get(recentGuessesKey(groupId)) ?: return RecentGuesses()
    return runCatching { JSON.decodeFromString<RecentGuesses>(raw) }.getOrDefault(RecentGuesses())
}

internal suspend fun recordRecentGuess(groupId: String, word: String, capacity: Int) {
    val updated = enqueueRecentGuess(loadRecentGuesses(groupId).words, word, capacity)
    useKv().set(recentGuessesKey(groupId), JSON.encodeToString(RecentGuesses.serializer(), RecentGuesses(updated)))
}

internal fun enqueueRecentGuess(words: List<String>, word: String, capacity: Int = 10): List<String> {
    val candidate = word.trim()
    if (candidate.isEmpty()) return words
    val normalizedCandidate = normalizeWord(candidate)
    return (words.filter { normalizeWord(it) != normalizedCandidate } + candidate).takeLast(capacity.coerceAtLeast(1))
}

private fun gameKey(groupId: String) = "near:game:$groupId"
private fun rankKey(groupId: String) = "near:rank:$groupId"
private fun recentGuessesKey(groupId: String) = "near:recent-guesses:$groupId"
