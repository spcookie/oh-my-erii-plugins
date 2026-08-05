package omep.near

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NearWordPluginTest {

    @Test
    fun `near rank command is recognized without matching near prefixes`() {
        assertTrue(isNearRankCommand("/near-rank"))
        assertTrue(isNearRankCommand("/near-rank anything"))
        assertFalse(isNearRankCommand("/near"))
        assertFalse(isNearRankCommand("/near-ranking"))
    }

    @Test
    fun `near next command is recognized and preserves its optional topic`() {
        assertTrue(isNearNextCommand("/near-next 动物"))
        assertTrue(isNearNextCommand("/nn 动物"))
        assertFalse(isNearNextCommand("/near-nexting"))
        assertEquals(listOf("夜行", "动物"), commandArguments("/near-next  夜行 动物 ", "near-next"))
    }
}
