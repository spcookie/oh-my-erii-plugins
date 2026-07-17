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
    fun `parseRsc extracts screenshots from rsc response`() {
        val rsc = """
            {"time":10,"screenshot":"https://whatslink.info/image/${IMAGE_ID}"}
            {"time":20,"screenshot":"https://whatslink.info/image/${IMAGE_ID}_2"}
        """.trimIndent()

        val preview = MagnetPicsClient.parseRsc(HASH, rsc)

        assertEquals(HASH, preview.hash)
        assertEquals(2, preview.screenshots.size)
        assertEquals("/api/images/$IMAGE_ID", preview.screenshots[0].proxyUrl)
        assertEquals(10.0, preview.screenshots[0].time)
        assertEquals(20.0, preview.screenshots[1].time)
    }

    @Test
    fun `parseRsc deduplicates screenshot urls`() {
        val rsc = """
            {"time":10,"screenshot":"https://whatslink.info/image/${IMAGE_ID}"}
            {"time":20,"screenshot":"https://whatslink.info/image/${IMAGE_ID}"}
        """.trimIndent()

        val preview = MagnetPicsClient.parseRsc(HASH, rsc)

        assertEquals(1, preview.screenshots.size)
    }

    @Test
    fun `extractImageProxyPath handles whatslink urls`() {
        assertEquals(
            "/api/images/$IMAGE_ID",
            MagnetPicsClient.extractImageProxyPath("https://whatslink.info/image/$IMAGE_ID"),
        )
        assertEquals(
            "/api/images/${IMAGE_ID.lowercase()}",
            MagnetPicsClient.extractImageProxyPath("https://whatslink.info/image/${IMAGE_ID.uppercase()}"),
        )
        assertEquals(
            "https://other.example.com/image.jpg",
            MagnetPicsClient.extractImageProxyPath("https://other.example.com/image.jpg"),
        )
    }

    @Test
    fun `preview route renders proxied images with security headers`() = testApplication {
        val rscBody = """{"time":5,"screenshot":"https://whatslink.info/image/$IMAGE_ID"}"""
        val mockClient = mockClient { request ->
            when (request.url.host) {
                "magnet.pics" -> respond(rscBody, HttpStatusCode.OK, jsonHeaders())
                else -> respond("{}", HttpStatusCode.NotFound, jsonHeaders())
            }
        }
        application {
            routing {
                installMagenetPicsRoutes(mockClient, template())
            }
        }

        val response = client.get("/previews/$HASH")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        assertContains(response.headers["Content-Security-Policy"].orEmpty(), "img-src 'self'")
        assertContains(response.bodyAsText(), "../images/$IMAGE_ID")
    }

    @Test
    fun `preview route maps not found for missing hash`() = testApplication {
        val mockClient = mockClient { request ->
            when {
                request.url.encodedPath.endsWith(HASH) ->
                    respond("", HttpStatusCode.NotFound, jsonHeaders())

                else ->
                    respond("no-screenshots", HttpStatusCode.OK, jsonHeaders())
            }
        }
        application {
            routing {
                installMagenetPicsRoutes(mockClient, template())
            }
        }

        val missing = client.get("/previews/$HASH")
        val noScreenshots = client.get("/previews/$OTHER_HASH")

        assertEquals(HttpStatusCode.NotFound, missing.status)
        assertContains(missing.bodyAsText(), "没有找到预览图片")
        assertEquals(HttpStatusCode.NotFound, noScreenshots.status)
        assertContains(noScreenshots.bodyAsText(), "没有找到预览图片")
    }

    @Test
    fun `preview route returns bad gateway on upstream failure`() = testApplication {
        val mockClient = mockClient { request ->
            respond("", HttpStatusCode.InternalServerError, jsonHeaders())
        }
        application {
            routing {
                installMagenetPicsRoutes(mockClient, template())
            }
        }

        val response = client.get("/previews/$HASH")

        assertEquals(HttpStatusCode.BadGateway, response.status)
        assertContains(response.bodyAsText(), "预览服务暂不可用")
    }

    @Test
    fun `image route validates ids and forwards image headers`() = testApplication {
        val bytes = byteArrayOf(1, 2, 3, 4)
        val mockClient = mockClient { request ->
            if (request.url.host == "whatslink.info") {
                respond(
                    bytes,
                    HttpStatusCode.OK,
                    headersOf(
                        HttpHeaders.ContentType to listOf(ContentType.Image.JPEG.toString()),
                        HttpHeaders.CacheControl to listOf("public, max-age=86400, immutable"),
                        HttpHeaders.ETag to listOf("\"image-etag\""),
                    ),
                )
            } else {
                respond("{}", HttpStatusCode.NotFound, jsonHeaders())
            }
        }
        application {
            routing {
                installMagenetPicsRoutes(mockClient, template())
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

    private fun template(): String = requireNotNull(
        javaClass.classLoader.getResource("magenet-pics.html"),
    ).readText()

    private companion object {
        const val HASH = "8a306fede64f96a02f7ccfdae778f9e91fa6f276"
        const val OTHER_HASH = "ce2242fd0afe62421f8644ccef4f3e0ad3e89875"
        const val IMAGE_ID = "3456f00ce768d4e28f7bf4ba7b15e88e"

        fun jsonHeaders() = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

        fun mockClient(handler: MockRequestHandler): HttpClient =
            HttpClient(MockEngine(handler)) {
                install(ContentNegotiation) { jackson() }
            }
    }
}
