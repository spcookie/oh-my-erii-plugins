package omep.near

import kotlin.test.Test
import kotlin.test.assertEquals

class GameStoreTest {

    @Test
    fun `recent guesses are de-duplicated and kept as a FIFO of ten`() {
        val initial = (1..10).map { "词$it" }
        val afterDuplicate = enqueueRecentGuess(initial, " 词5 ")
        val result = enqueueRecentGuess(afterDuplicate, "词11")

        assertEquals(listOf("词2", "词3", "词4", "词6", "词7", "词8", "词9", "词10", "词5", "词11"), result)
    }
}
