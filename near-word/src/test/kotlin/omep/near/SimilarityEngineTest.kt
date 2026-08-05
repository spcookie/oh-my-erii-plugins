package omep.near

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SimilarityEngineTest {

    @Test
    fun `cosineSimilarity identical vectors returns 1`() {
        val a = floatArrayOf(1f, 2f, 3f)
        val b = floatArrayOf(1f, 2f, 3f)
        assertEquals(1.0, cosineSimilarity(a, b), 0.0001)
    }

    @Test
    fun `cosineSimilarity orthogonal vectors returns 0`() {
        val a = floatArrayOf(1f, 0f, 0f)
        val b = floatArrayOf(0f, 1f, 0f)
        assertEquals(0.0, cosineSimilarity(a, b), 0.0001)
    }

    @Test
    fun `cosineSimilarity opposite vectors returns negative`() {
        val a = floatArrayOf(1f, 0f)
        val b = floatArrayOf(-1f, 0f)
        assertTrue(cosineSimilarity(a, b) < 0)
    }

    @Test
    fun `cosineSimilarity zero vector returns 0`() {
        val a = floatArrayOf(0f, 0f, 0f)
        val b = floatArrayOf(1f, 2f, 3f)
        assertEquals(0.0, cosineSimilarity(a, b), 0.0001)
    }

    @Test
    fun `cosineSimilarity partial similarity`() {
        val a = floatArrayOf(3f, 4f)
        val b = floatArrayOf(3f, 0f)
        assertEquals(0.6, cosineSimilarity(a, b), 0.0001)
    }
}
