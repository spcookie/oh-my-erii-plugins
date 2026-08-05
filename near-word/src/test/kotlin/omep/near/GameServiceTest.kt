package omep.near

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GameServiceTest {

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
    fun `computeNewHints releases hint 2 at 10 guesses`() {
        val records = List(10) { guess("word$it", 0.05) }
        val result = computeNewHints(emptySet(), records)
        assertEquals(setOf(0, 1), result)
    }

    @Test
    fun `computeNewHints releases hint 3 at 15 guesses`() {
        val records = List(15) { guess("word$it", 0.05) }
        val result = computeNewHints(emptySet(), records)
        assertEquals(setOf(0, 1, 2), result)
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
    fun `computeNewHints does not re-release already released hints`() {
        val records = List(10) { guess("word$it", 0.05) }
        val result = computeNewHints(setOf(0), records)
        assertEquals(setOf(0, 1), result) // 0 already released, 1 new
    }

    @Test
    fun `computeNewHints staggered release with improving guesses`() {
        val records = mutableListOf<GuessRecord>()
        // 5 guesses: maxSim=0.1 -> release hint 1
        repeat(5) { records.add(guess("far$it", 0.1)) }
        assertEquals(setOf(0), computeNewHints(emptySet(), records))

        // 10 guesses: maxSim still 0.2 -> release hints 1+2
        repeat(5) { records.add(guess("mid$it", 0.2)) }
        assertEquals(setOf(0, 1), computeNewHints(emptySet(), records))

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
