package uesugi.plugin.animal.domain

import uesugi.plugin.animal.core.PersonaType
import uesugi.plugin.animal.domain.request.VisibleChangeType
import java.time.Year
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class UserLevelTest {

    @Test
    fun `level up uses total contribution not only current year`() {
        val currentYear = Year.now(ZoneId.of("UTC")).value
        val user = User.newUser(
            id = 1L,
            name = "test",
            contributions = mapOf(currentYear - 1 to 500)
        )

        user.updateContribution(100)

        // total = 600, CONTRIBUTION_PER_LEVEL = 20 -> 30 levels
        assertEquals(30, user.personas.sumOf { it.level.value })
    }

    @Test
    fun `levels are distributed to lowest level persona first`() {
        // 500 initial contribution creates 5 personas
        val user = User.newUser(id = 2L, name = "test", contributions = mapOf(2020 to 500))
        user.updateContribution(1)

        val maxLevel = user.personas.maxOf { it.level.value }
        val minLevel = user.personas.minOf { it.level.value }

        assertTrue(
            maxLevel - minLevel <= 1,
            "Levels should be balanced, but got max=$maxLevel min=$minLevel"
        )
    }

    @Test
    fun `inactive penalty reduces a random persona level by one`() {
        val currentYear = Year.now(ZoneId.of("UTC")).value
        val user = User.newUser(
            id = 3L,
            name = "test",
            contributions = mapOf(currentYear to 500)
        )
        user.updateContribution(1)

        val totalLevelBefore = user.personas.sumOf { it.level.value }
        user.deductRandomPersonaLevel()
        val totalLevelAfter = user.personas.sumOf { it.level.value }

        assertEquals(totalLevelBefore - 1, totalLevelAfter)
    }

    @Test
    fun `inactive penalty does not reduce contribution count`() {
        val currentYear = Year.now(ZoneId.of("UTC")).value
        val user = User.newUser(
            id = 4L,
            name = "test",
            contributions = mapOf(currentYear to 500)
        )
        user.updateContribution(1)
        val totalBefore = user.contributionCount()

        user.deductRandomPersonaLevel()

        assertEquals(totalBefore, user.contributionCount())
    }

    @Test
    fun `cannot hide the last visible persona`() {
        val user = User.newUser(id = 6L, name = "test")

        assertFailsWith<IllegalArgumentException> {
            user.changePersonaVisible(user.personas.first().id, false, VisibleChangeType.DEFAULT)
        }
    }

    @Test
    fun `can hide persona when at least one other is visible`() {
        val user = User.newUser(id = 7L, name = "test", contributions = mapOf(2020 to 500))
        val first = user.personas.first()

        // 隐藏其他所有宠物，只剩第一只可见
        user.personas.drop(1).forEach {
            user.changePersonaVisible(it.id, false, VisibleChangeType.DEFAULT)
        }

        // 再隐藏最后一只可见的，应该失败
        assertFailsWith<IllegalArgumentException> {
            user.changePersonaVisible(first.id, false, VisibleChangeType.DEFAULT)
        }
    }

    @Test
    fun `auto merge does not remove the last visible persona`() {
        val user = User.newUser(id = 8L, name = "test")
        val typeA = user.personas.first().getType()

        // 再添加 3 只 typeA，自动合并后剩余 3 只可见的 typeA
        repeat(3) {
            user.addPersona(typeA)
        }

        // 找一种不同的类型，添加 27 只，把总数撑到 30
        val typeB = PersonaType.entries.first { it != typeA }
        repeat(27) {
            user.addPersona(typeB)
        }

        // 隐藏所有 typeB 和 2 只 typeA，只剩 1 只 typeA 可见
        user.personas.filter { it.getType() == typeB }.forEach {
            user.changePersonaVisible(it.id, false, VisibleChangeType.DEFAULT)
        }
        user.personas.filter { it.getType() == typeA }.drop(1).forEach {
            user.changePersonaVisible(it.id, false, VisibleChangeType.DEFAULT)
        }
        assertEquals(1, user.personas.count { it.visible })

        // 再添加一只 typeA（因为总数已达 30，新宠物默认隐藏），触发合并
        user.addPersona(typeA)

        // 合并后仍应至少保留 1 只可见
        assertTrue(
            user.personas.any { it.visible },
            "At least one pet should remain visible after auto-merge"
        )
    }

    @Test
    fun `level up only applies to visible personas`() {
        // 500 初始贡献创建 5 只宠物
        val user = User.newUser(id = 5L, name = "test", contributions = mapOf(2020 to 500))
        user.updateContribution(1)

        // 隐藏除第一只外的所有宠物
        val visiblePersona = user.personas.first()
        user.personas.drop(1).forEach {
            user.changePersonaVisible(it.id, false, VisibleChangeType.DEFAULT)
        }

        val hiddenLevelsBefore = user.personas.drop(1).sumOf { it.level.value }
        val visibleLevelBefore = visiblePersona.level.value

        // 继续加贡献，触发升级
        user.updateContribution(200)

        // 隐藏的宠物等级不应变化
        val hiddenLevelsAfter = user.personas.drop(1).sumOf { it.level.value }
        assertEquals(hiddenLevelsBefore, hiddenLevelsAfter)

        // 可见的宠物应该获得等级
        assertTrue(visiblePersona.level.value > visibleLevelBefore)
    }
}
