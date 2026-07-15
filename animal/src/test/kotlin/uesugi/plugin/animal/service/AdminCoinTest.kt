package uesugi.plugin.animal.service

import kotlinx.coroutines.runBlocking
import uesugi.plugin.animal.store.AnimalStore
import uesugi.spi.ExpireStrategy
import uesugi.spi.Kv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration

class AdminCoinTest {

    private val service = AnimalService(AnimalStore(InMemoryKv()))

    @Test
    fun `add coins to specific user`() = runTest {
        service.registerUser("group", 1L, "user1")
        service.registerUser("group", 2L, "user2")

        val result = service.addCoins("group", 1L, 100)

        assertTrue(result.isSuccess)
        assertEquals(110, service.getCoins("group", 1L))
        assertEquals(10, service.getCoins("group", 2L))
    }

    @Test
    fun `deduct coins can go negative`() = runTest {
        service.registerUser("group", 1L, "user1")

        val result = service.deductCoins("group", 1L, 50)

        assertTrue(result.isSuccess)
        assertEquals(-40, service.getCoins("group", 1L))
    }

    @Test
    fun `add coins to all registered users`() = runTest {
        service.registerUser("group", 1L, "user1")
        service.registerUser("group", 2L, "user2")

        val result = service.addCoinsToAll("group", 50)

        assertTrue(result.isSuccess)
        assertEquals(60, service.getCoins("group", 1L))
        assertEquals(60, service.getCoins("group", 2L))
    }

    @Test
    fun `deduct coins from all registered users`() = runTest {
        service.registerUser("group", 1L, "user1")
        service.registerUser("group", 2L, "user2")

        val result = service.deductCoinsFromAll("group", 20)

        assertTrue(result.isSuccess)
        assertEquals(-10, service.getCoins("group", 1L))
        assertEquals(-10, service.getCoins("group", 2L))
    }

    private fun runTest(block: suspend () -> Unit) = runBlocking { block() }

    private class InMemoryKv : Kv {
        private val map = mutableMapOf<String, String>()
        override suspend fun get(key: String): String? = map[key]
        override suspend fun set(key: String, value: String) {
            map[key] = value
        }

        override suspend fun set(key: String, value: String, expire: Duration, strategy: ExpireStrategy) {
            map[key] = value
        }

        override suspend fun delete(key: String) {
            map.remove(key)
        }

        override fun close() {}
    }
}
