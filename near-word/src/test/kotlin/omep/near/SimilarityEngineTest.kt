package omep.near

import kotlin.test.Test
import kotlin.test.assertEquals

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
    fun `cosineSimilarity opposite vectors is clamped to zero`() {
        val a = floatArrayOf(1f, 0f)
        val b = floatArrayOf(-1f, 0f)
        assertEquals(0.0, cosineSimilarity(a, b), 0.0001)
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

    @Test
    fun `cosineSimilarity mismatched vector dimensions returns zero`() {
        assertEquals(0.0, cosineSimilarity(floatArrayOf(1f), floatArrayOf(1f, 2f)), 0.0001)
    }

    @Test
    fun `target semantic text includes the word and hints`() {
        assertEquals(
            "词语：大象。语义线索：有长鼻子；生活在陆地",
            targetSemanticText(" 大象 ", listOf("有长鼻子", "生活在陆地"))
        )
    }

    @Test
    fun `two stage similarity prioritizes word semantics and lightly boosts shared characters`() {
        assertEquals(1.0, twoStageSimilarity("大象", " 大 象 ", 0.4, 0.2), 0.0001)
        assertEquals(0.5, characterOverlapSimilarity("大象", "象牙"), 0.0001)
        assertEquals(
            0.8 * 0.76 + 0.5 * 0.12 + 0.5 * 0.12,
            twoStageSimilarity("大象", "象牙", 0.8, 0.5),
            0.0001,
        )
    }
}
