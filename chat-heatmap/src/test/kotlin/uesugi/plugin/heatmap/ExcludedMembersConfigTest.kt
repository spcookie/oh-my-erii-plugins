package uesugi.plugin.heatmap

import com.typesafe.config.ConfigFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class ExcludedMembersConfigTest {
    @Test
    fun `loads and merges excluded members for the requested group`() {
        val config = ConfigFactory.parseString(
            """
            excluded-members = [
              { group-id = "100", member-ids = ["1", "2", ""] },
              { group-id = "200", member-ids = ["3"] },
              { group-id = "100", member-ids = ["2", "4"] }
            ]
            """.trimIndent()
        )

        assertEquals(setOf("1", "2", "4"), readExcludedMemberIds(config, "100"))
        assertEquals(setOf("3"), readExcludedMemberIds(config, "200"))
        assertEquals(emptySet(), readExcludedMemberIds(config, "300"))
    }

    @Test
    fun `missing excluded members config keeps every member`() {
        val config = ConfigFactory.empty()
        val members = listOf("1", "2", "3")

        assertEquals(emptySet(), readExcludedMemberIds(config, "100"))
        assertEquals(
            members,
            members.withoutExcludedMembers(emptySet()) { it }
        )
    }

    @Test
    fun `excluded members are removed before accumulation`() {
        val members = listOf("1", "2", "1", "3", "2")

        assertEquals(
            listOf("1", "1", "3"),
            members.withoutExcludedMembers(setOf("2")) { it }
        )
    }

    @Test
    fun `cache signature is stable and changes with exclusions`() {
        assertEquals(
            exclusionCacheSignature(setOf("1", "2")),
            exclusionCacheSignature(setOf("2", "1"))
        )
        assertNotEquals(
            exclusionCacheSignature(setOf("1")),
            exclusionCacheSignature(setOf("1", "2"))
        )
    }
}
