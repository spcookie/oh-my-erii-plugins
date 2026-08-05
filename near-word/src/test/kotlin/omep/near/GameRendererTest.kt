package omep.near

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GameRendererTest {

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
    fun `escapeHtml handles plain text unchanged`() {
        assertEquals("hello world", escapeHtml("hello world"))
    }

    @Test
    fun `escapeHtml handles empty string`() {
        assertEquals("", escapeHtml(""))
    }

    @Test
    fun `barColor returns red for low similarity`() {
        assertEquals("#e74c3c", barColor(0))
        assertEquals("#e74c3c", barColor(29))
    }

    @Test
    fun `barColor returns orange for medium similarity`() {
        assertEquals("#f39c12", barColor(30))
        assertEquals("#f39c12", barColor(59))
    }

    @Test
    fun `barColor returns green for high similarity`() {
        assertEquals("#27ae60", barColor(60))
        assertEquals("#27ae60", barColor(79))
    }

    @Test
    fun `barColor returns deep green for very high similarity`() {
        assertEquals("#1e8449", barColor(80))
        assertEquals("#1e8449", barColor(100))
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
    fun `avatarColor distributes across multiple users`() {
        val colors = (1..50).map { avatarColor("user$it") }.toSet()
        assertTrue(colors.size > 1, "Should distribute across multiple colors")
        assertContains(colors, "#e74c3c")
    }
}
