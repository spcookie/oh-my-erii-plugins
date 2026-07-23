package uesugi.plugin.heatmap

import com.typesafe.config.Config
import java.security.MessageDigest

private const val EXCLUDED_MEMBERS_PATH = "excluded-members"

internal fun readExcludedMemberIds(config: Config, groupId: String): Set<String> {
    if (!config.hasPath(EXCLUDED_MEMBERS_PATH)) return emptySet()

    return config.getConfigList(EXCLUDED_MEMBERS_PATH)
        .asSequence()
        .filter { entry ->
            entry.hasPath("group-id") && entry.getString("group-id").trim() == groupId
        }
        .flatMap { entry ->
            if (entry.hasPath("member-ids")) {
                entry.getStringList("member-ids").asSequence()
            } else {
                emptySequence()
            }
        }
        .map(String::trim)
        .filter(String::isNotEmpty)
        .toSet()
}

internal fun <T> Iterable<T>.withoutExcludedMembers(
    excludedMemberIds: Set<String>,
    memberId: (T) -> String
): List<T> {
    if (excludedMemberIds.isEmpty()) return toList()
    return filterNot { memberId(it) in excludedMemberIds }
}

internal fun exclusionCacheSignature(excludedMemberIds: Set<String>): String {
    val canonicalValue = excludedMemberIds
        .sorted()
        .joinToString("|") { memberId -> "${memberId.length}:$memberId" }
    return MessageDigest.getInstance("SHA-256")
        .digest(canonicalValue.toByteArray(Charsets.UTF_8))
        .take(6)
        .joinToString("") { byte -> "%02x".format(byte) }
}
