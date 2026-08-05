package omep.near

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GameRendererTest {

    @Test
    fun `displayGuessRecords keeps each player's highest and latest guesses`() {
        val records = listOf(
            GuessRecord("u1", "玩家一", "低", 0.10),
            GuessRecord("u1", "玩家一", "中", 0.40),
            GuessRecord("u1", "玩家一", "高", 0.80),
            GuessRecord("u1", "玩家一", "次高", 0.70),
            GuessRecord("u2", "玩家二", "另一条", 0.60),
        )

        val visible = displayGuessRecords(records)

        assertEquals(listOf("高", "次高", "另一条"), visible.map { it.guessWord })
        assertEquals(2, visible.count { it.userId == "u1" })
    }

    @Test
    fun `escapeHtml escapes angle brackets`() {
        assertEquals("&lt;script&gt;", escapeHtml("<script>"))
    }

    @Test
    fun `escapeHtml escapes ampersand`() {
        assertEquals("a&amp;b", escapeHtml("a&b"))
    }

    @Test
    fun `escapeHtml escapes double quote`() {
        assertEquals("&quot;hello&quot;", escapeHtml("\"hello\""))
    }

    @Test
    fun `escapeHtml escapes single quote`() {
        assertEquals("it&#39;s", escapeHtml("it's"))
    }

    @Test
    fun `escapeHtml handles plain text unchanged`() {
        assertEquals("hello world", escapeHtml("hello world"))
    }

    @Test
    fun `escapeHtml handles empty string`() {
        assertEquals("", escapeHtml(""))
    }

    @Test
    fun `barColor uses the expected similarity thresholds`() {
        assertEquals("#ee0000", barColor(29))
        assertEquals("#f5a623", barColor(30))
        assertEquals("#0070f3", barColor(60))
        assertEquals("#171717", barColor(80))
    }

    @Test
    fun `avatarColor returns consistent result for same userId`() {
        val color1 = avatarColor("user123")
        val color2 = avatarColor("user123")
        assertEquals(color1, color2)
    }

    @Test
    fun `avatarColor returns valid hex color`() {
        val color = avatarColor("user456")
        assertTrue(color.startsWith("#"))
        assertEquals(7, color.length)
    }

    @Test
    fun `avatarColor uses the shared ink tone`() {
        assertEquals("#171717", avatarColor("user1"))
        assertEquals("#171717", avatarColor("user2"))
    }
}
