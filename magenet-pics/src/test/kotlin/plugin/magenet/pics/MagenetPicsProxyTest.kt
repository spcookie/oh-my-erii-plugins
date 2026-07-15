package plugin.magenet.pics

import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.jackson.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import kotlin.test.*

class MagenetPicsProxyTest {

    @Test
    fun `extracts and normalizes raw btih`() {
        assertEquals(HASH, extractBtih(HASH.uppercase()))
        assertEquals(HASH, extractBtih("  $HASH  "))
    }

    @Test
    fun `extracts btih from magnet and ignores later parameters`() {
        assertEquals(
            HASH,
            extractBtih("magnet:?xt=urn:btih:${HASH.uppercase()}&dn=example&xxx=1"),
        )
        assertEquals(
            HASH,
            extractBtih("MAGNET:?dn=example&XT=URN:BTIH:${HASH.uppercase()}&tr=udp://tracker"),
        )
    }

    @Test
    fun `rejects missing malformed and base32 hashes`() {
        assertNull(extractBtih(null))
        assertNull(extractBtih(""))
        assertNull(extractBtih(HASH.dropLast(1)))
        assertNull(extractBtih("z" + HASH.drop(1)))
        assertNull(extractBtih("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"))
        assertNull(extractBtih("https://example.com/$HASH"))
    }

    @Test
    fun `builds configured and fallback public urls`() {
        assertEquals(
            "https://preview.example.com/plugin/magenet-pics_GeneratedCmd_pics/previews/$HASH",
            buildPublicPreviewUrl(
                "https://preview.example.com/",
                URLBuilder("http://ignored.invalid/plugin/magenet-pics_GeneratedCmd_pics"),
                HASH,
            ),
        )
        assertEquals(
            "https://preview.example.com/base/plugin/magenet-pics_GeneratedCmd_pics/previews/$HASH",
            buildPublicPreviewUrl(
                "https://preview.example.com/base/",
                URLBuilder("http://ignored.invalid/plugin/magenet-pics_GeneratedCmd_pics"),
                HASH,
            ),
        )
        assertEquals(
            "http://localhost:8180/plugin/magenet-pics_GeneratedCmd_pics/previews/$HASH",
            buildPublicPreviewUrl(
                "",
                URLBuilder("http://localhost:8180/plugin/magenet-pics_GeneratedCmd_pics"),
                HASH,
            ),
        )
    }

    @Test
    fun `renders escaped full-height blurred frames and ignores unsafe proxy urls`() {
        val html = renderPreviewHtml(
            template(),
            MagnetPreview(
                hash = HASH,
                title = "<script>alert('x')</script>",
                size = "3.61 GB",
                screenshots = listOf(
                    MagnetScreenshot(proxyUrl = "/api/images/$IMAGE_ID"),
                    MagnetScreenshot(proxyUrl = "https://attacker.invalid/image.jpg"),
                ),
            ),
        )

        assertContains(html, "&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;")
        assertFalse(html.contains("<script>alert('x')</script>"))
        assertContains(html, "../images/$IMAGE_ID")
        assertContains(html, "data-reveal")
        assertContains(html, "aria-pressed=\"false\"")
        assertContains(html, "height: auto")
        assertContains(html, "filter: blur(20px)")
        assertFalse(html.contains("aspect-ratio: 16 / 10"))
        assertContains(html, ">01</div>")
        assertFalse(html.contains(">SOURCE<"))
        assertFalse(html.contains("attacker.invalid"))
    }

    @Test
    fun `renders a clear empty state`() {
        val html = renderPreviewHtml(template(), MagnetPreview(hash = HASH, title = "Empty"))

        assertContains(html, "NO FRAMES")
        assertContains(html, "还没有可展示的预览")
        assertContains(html, ">00</div>")
    }

    @Test
    fun `preview route renders proxied images with security headers`() = testApplication {
        val upstream = jsonClient(
            """
            {
              "hash":"$HASH",
              "title":"Route preview",
              "size":"1 GB",
              "screenshots":[{"proxyUrl":"/api/images/$IMAGE_ID"}],
              "source":{"name":"magnet.pics","url":"https://magnet.pics/m/$HASH"}
            }
            """.trimIndent(),
        )
        application {
            routing {
                installMagenetPicsRoutes(upstream, { SETTINGS }, template())
            }
        }

        val response = client.get("/previews/$HASH")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        assertContains(response.headers["Content-Security-Policy"].orEmpty(), "img-src 'self'")
        assertContains(response.bodyAsText(), "../images/$IMAGE_ID")
    }

    @Test
    fun `preview route maps not found and invalid json`() = testApplication {
        val upstream = HttpClient(MockEngine { request ->
            if (request.url.encodedPath.endsWith(HASH)) {
                respond("{}", HttpStatusCode.NotFound, jsonHeaders())
            } else {
                respond("not-json", HttpStatusCode.OK, jsonHeaders())
            }
        }) {
            install(ContentNegotiation) { jackson() }
        }
        application {
            routing {
                installMagenetPicsRoutes(upstream, { SETTINGS }, template())
            }
        }

        val missing = client.get("/previews/$HASH")
        val broken = client.get("/previews/$OTHER_HASH")

        assertEquals(HttpStatusCode.NotFound, missing.status)
        assertContains(missing.bodyAsText(), "没有找到预览图片")
        assertEquals(HttpStatusCode.BadGateway, broken.status)
        assertContains(broken.bodyAsText(), "预览服务暂不可用")
    }

    @Test
    fun `image route validates ids and forwards image headers`() = testApplication {
        val bytes = byteArrayOf(1, 2, 3, 4)
        val upstream = HttpClient(MockEngine { request ->
            assertEquals("/api/images/$IMAGE_ID", request.url.encodedPath)
            respond(
                bytes,
                HttpStatusCode.OK,
                headersOf(
                    HttpHeaders.ContentType to listOf(ContentType.Image.JPEG.toString()),
                    HttpHeaders.CacheControl to listOf("public, max-age=86400, immutable"),
                    HttpHeaders.ETag to listOf("\"image-etag\""),
                ),
            )
        })
        application {
            routing {
                installMagenetPicsRoutes(upstream, { SETTINGS }, template())
            }
        }

        val invalid = client.get("/images/not-an-image-id")
        val image = client.get("/images/$IMAGE_ID")

        assertEquals(HttpStatusCode.BadRequest, invalid.status)
        assertEquals(HttpStatusCode.OK, image.status)
        assertEquals(ContentType.Image.JPEG, image.contentType()?.withoutParameters())
        assertEquals("public, max-age=86400, immutable", image.headers[HttpHeaders.CacheControl])
        assertEquals("\"image-etag\"", image.headers[HttpHeaders.ETag])
        assertEquals(bytes.toList(), image.body<ByteArray>().toList())
    }

    private fun jsonClient(body: String): HttpClient = HttpClient(MockEngine {
        respond(body, HttpStatusCode.OK, jsonHeaders())
    }) {
        install(ContentNegotiation) { jackson() }
    }

    private fun template(): String = requireNotNull(
        javaClass.classLoader.getResource("magenet-pics.html"),
    ).readText()

    private companion object {
        const val HASH = "8a306fede64f96a02f7ccfdae778f9e91fa6f276"
        const val OTHER_HASH = "ce2242fd0afe62421f8644ccef4f3e0ad3e89875"
        const val IMAGE_ID = "3456f00ce768d4e28f7bf4ba7b15e88e"
        val SETTINGS = ServiceSettings("localhost", 3100, "")

        fun jsonHeaders() = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
    }
}
