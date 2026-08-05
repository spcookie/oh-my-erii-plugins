package omep.near

import kotlinx.serialization.Serializable
import uesugi.common.toolkit.JSON
import uesugi.spi.annotation.useKv

@Serializable
data class GameState(
    val targetWord: String,
    val hints: List<String>,
    val releasedHintIndices: Set<Int>,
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

private fun gameKey(groupId: String) = "near:game:$groupId"
private fun rankKey(groupId: String) = "near:rank:$groupId"
