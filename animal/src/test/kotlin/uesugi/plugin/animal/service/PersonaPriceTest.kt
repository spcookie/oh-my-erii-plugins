package uesugi.plugin.animal.service

import uesugi.plugin.animal.core.PersonaGrade
import uesugi.plugin.animal.core.PersonaType
import uesugi.plugin.animal.domain.Persona
import uesugi.plugin.animal.domain.value.Level
import uesugi.plugin.animal.store.AnimalStore
import uesugi.spi.ExpireStrategy
import uesugi.spi.Kv
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration

class PersonaPriceTest {

    private val service = AnimalService(AnimalStore(object : Kv {
        override suspend fun get(key: String): String? = null
        override suspend fun set(key: String, value: String) {}
        override suspend fun set(key: String, value: String, expire: Duration, strategy: ExpireStrategy) {}
        override suspend fun delete(key: String) {}
        override fun close() {}
    }))

    @Test
    fun `evolved persona at level 0 sells for more than a level 100 normal persona`() {
        val evolvedType = PersonaType.entries.first { it.grade == PersonaGrade.EVOLUTION }
        val evolvedPet = Persona(
            id = 1L,
            type = evolvedType,
            level = Level(0),
            visible = true,
        )

        val evolvedPrice = service.calculatePetPrice(evolvedPet)

        // 普通宠物100级售价约为 base + 500，进化宠至少不应低于这个价值
        assertTrue(
            evolvedPrice > 500,
            "Evolved pet should be worth more than 500 gold at level 0, got $evolvedPrice"
        )
    }
}
