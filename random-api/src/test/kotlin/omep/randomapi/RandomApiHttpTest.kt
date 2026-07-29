package omep.randomapi

import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull

class RandomApiHttpTest {
    @Test
    fun `manual redirects enforce the configured limit`() {
        val calls = AtomicInteger()
        val client = HttpClient(MockEngine {
            calls.incrementAndGet()
            respond(
                content = byteArrayOf(),
                status = HttpStatusCode.Found,
                headers = headersOf(HttpHeaders.Location, "/again"),
            )
        })

        assertFails {
            runSuspend {
                RandomApiHttp.execute(client, request(), timeoutMs = 1_000, maxRedirects = 1, maxBodyBytes = 1_024)
            }
        }
        assertEquals(2, calls.get())
    }

    @Test
    fun `cross-origin redirect removes credentials and converts post on 302`() {
        val calls = AtomicInteger()
        val client = HttpClient(MockEngine { request ->
            when (calls.getAndIncrement()) {
                0 -> respond(
                    content = byteArrayOf(),
                    status = HttpStatusCode.Found,
                    headers = headersOf(HttpHeaders.Location, "https://cdn.test/image"),
                )

                else -> {
                    assertEquals("GET", request.method.value)
                    assertNull(request.headers[HttpHeaders.Authorization])
                    respond(
                        content = byteArrayOf(1, 2, 3),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "image/png"),
                    )
                }
            }
        })

        val response = runSuspend {
            RandomApiHttp.execute(
                client = client,
                request = request(
                    method = "POST",
                    headers = mapOf(HttpHeaders.Authorization to "Bearer secret"),
                    body = mapOf("prompt" to "cat"),
                ),
                timeoutMs = 1_000,
                maxRedirects = 2,
                maxBodyBytes = 1_024,
            )
        }

        assertEquals("https://cdn.test/image", response.finalUrl)
        assertEquals(listOf<Byte>(1, 2, 3), response.body.toList())
    }

    @Test
    fun `response body and status are bounded`() {
        val oversized = HttpClient(MockEngine {
            respond(byteArrayOf(1, 2, 3, 4), HttpStatusCode.OK)
        })
        val failed = HttpClient(MockEngine {
            respond("nope", HttpStatusCode.InternalServerError)
        })

        assertFails {
            runSuspend {
                RandomApiHttp.execute(oversized, request(), 1_000, 0, 3)
            }
        }
        assertFails {
            runSuspend {
                RandomApiHttp.execute(failed, request(), 1_000, 0, 1_024)
            }
        }
    }

    @Test
    fun `closing a per-request client keeps the shared engine usable`() {
        val calls = AtomicInteger()
        val client = HttpClient(MockEngine {
            calls.incrementAndGet()
            respond("ok", HttpStatusCode.OK)
        })

        repeat(2) {
            runSuspend {
                RandomApiHttp.execute(client, request(), 1_000, 0, 1_024)
            }
        }

        assertEquals(2, calls.get())
    }

    private fun request(
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: Any? = null,
    ) = RenderedRequest(
        method = method,
        url = "https://api.test/start",
        headers = headers,
        query = emptyMap(),
        body = body,
        contentType = "application/json",
    )

    private fun <T> runSuspend(block: suspend () -> T): T =
        runBlocking { block() }
}
