package omep.near

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GameServiceTest {

    @Test
    fun `normalizeWord ignores case and whitespace for duplicate detection`() {
        assertEquals("helloworld", normalizeWord("  Hello World  "))
        assertEquals(normalizeWord("猫 "), normalizeWord("猫"))
    }

    @Test
    fun `normalized exact answer remains an exact match`() {
        assertEquals(normalizeWord("答案"), normalizeWord(" 答 案 "))
    }

    @Test
    fun `command input trims leading and trailing whitespace`() {
        assertEquals("主题 提示", trimCommandInput(listOf("  主题", "提示  ")))
    }

    @Test
    fun `hint validation rejects answer fragments and split answer characters`() {
        assertTrue(!isSafeHint("猫头鹰", "面部类似猫，头部似鹰"))
        assertTrue(!isSafeHint("猫头鹰", "这是一种猫头鹰"))
        assertTrue(isSafeHint("猫头鹰", "常在夜间活动"))
        assertTrue(isSafeHint("猫头鹰", "一种会飞的夜行动物"))
    }

    @Test
    fun `hint character leakage is checked as a configurable ratio`() {
        assertTrue(isSafeHint("四字答案", "提到四", characterLeakRatio = 0.5))
        assertTrue(!isSafeHint("四字答案", "提到四和字", characterLeakRatio = 0.5))
        assertTrue(isSafeHint("猫头鹰", "猫与鹰都很灵活", characterLeakRatio = 0.75))
    }

    @Test
    fun `game title is short and cannot leak the answer`() {
        val config = NearWordConfig(gameTitleMaxLength = 10)
        assertTrue(isValidGameTitle("夜行鸟类", "猫头鹰", config))
        assertTrue(!isValidGameTitle("猫头鹰相关鸟类", "猫头鹰", config))
        assertTrue(!isValidGameTitle("这是一个超过十个字的标题", "猫头鹰", config))
    }

    @Test
    fun `character limits accept their boundary and reject overflow`() {
        assertTrue(isWithinCharacterLimit("一".repeat(20), 20))
        assertTrue(!isWithinCharacterLimit("一".repeat(21), 20))
        assertTrue(isWithinCharacterLimit("猜词游戏", 4))
        assertTrue(!isWithinCharacterLimit("猜词游戏啊", 4))
    }

    @Test
    fun `computeNewHints no release when guess count below threshold`() {
        val records = listOf(
            guess("猫", 0.1),
            guess("狗", 0.15),
        )
        val result = computeNewHints(emptySet(), records)
        assertTrue(result.isEmpty())
    }

    @Test
    fun `computeNewHints releases hint 1 at 5 guesses with low similarity`() {
        val records = List(5) { guess("word$it", 0.05) }
        val result = computeNewHints(emptySet(), records)
        assertEquals(setOf(0), result)
    }

    @Test
    fun `computeNewHints no release when similarity above threshold`() {
        val records = List(5) { guess("word$it", 0.5) }
        val result = computeNewHints(emptySet(), records)
        assertTrue(result.isEmpty())
    }

    @Test
    fun `computeHintRelease uses a later configured tier for the first clue`() {
        val records = List(17) { guess("word$it", 0.43) }

        assertEquals(setOf(0), computeNewHints(emptySet(), records))
    }

    @Test
    fun `computeNewHints uses the last matching tier but only releases hint 1`() {
        val records = List(15) { guess("word$it", 0.68) }

        assertEquals(setOf(0), computeNewHints(emptySet(), records))
    }

    @Test
    fun `computeNewHints releases only the first hint at 10 guesses`() {
        val records = List(10) { guess("word$it", 0.05) }
        val result = computeNewHints(emptySet(), records)
        assertEquals(setOf(0), result)
    }

    @Test
    fun `computeNewHints releases only the first hint at 15 guesses`() {
        val records = List(15) { guess("word$it", 0.05) }
        val result = computeNewHints(emptySet(), records)
        assertEquals(setOf(0), result)
    }

    @Test
    fun `computeNewHints all hints blocked when max sim is high`() {
        val records = mutableListOf<GuessRecord>()
        repeat(5) { records.add(guess("low$it", 0.05)) }
        records.add(guess("close", 0.55))       // 6 guesses, maxSim = 0.55
        val result = computeNewHints(emptySet(), records)
        // hint 0: 6 >= 5 but 0.55 > 0.30 -> blocked
        // hint 1: 6 < 10 -> not eligible
        assertTrue(result.isEmpty())
    }

    @Test
    fun `computeHintRelease releases the next clue five guesses after the prior clue`() {
        val records = List(10) { guess("word$it", 0.05) }
        val result = computeHintRelease(setOf(0), mapOf(0 to 5), records)
        assertEquals(setOf(0, 1), result.indices)
        assertEquals(10, result.releasedAtGuesses[1])
    }

    @Test
    fun `computeHintRelease continues after a high similarity once first clue exists`() {
        val second = computeHintRelease(
            released = setOf(0),
            releasedAtGuesses = mapOf(0 to 15),
            records = List(20) { guess("word$it", 0.68) },
        )
        val third = computeHintRelease(
            released = second.indices,
            releasedAtGuesses = second.releasedAtGuesses,
            records = List(25) { guess("word$it", 0.68) },
        )

        assertEquals(setOf(0, 1), second.indices)
        assertEquals(setOf(0, 1, 2), third.indices)
    }

    @Test
    fun `computeNewHints staggered release with improving guesses`() {
        val records = mutableListOf<GuessRecord>()
        // 5 guesses: maxSim=0.1 -> release hint 1
        repeat(5) { records.add(guess("far$it", 0.1)) }
        assertEquals(setOf(0), computeNewHints(emptySet(), records))

        // 10 guesses: without the first release timestamp, legacy state waits
        // for five more guesses before releasing the next clue.
        repeat(5) { records.add(guess("mid$it", 0.2)) }
        assertEquals(setOf(0), computeNewHints(emptySet(), records))

        // 15 guesses: maxSim 0.75 -> all blocked, none newly released
        repeat(5) { records.add(guess("close$it", 0.75)) }
        assertTrue(computeNewHints(emptySet(), records).isEmpty())
    }

    private fun guess(word: String, sim: Double) = GuessRecord(
        userId = "test",
        nick = "test",
        guessWord = word,
        similarity = sim,
    )
}
