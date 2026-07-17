package uesugi.plugin.randomapi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RandomApiCoreTest {
    @Test
    fun `parses primary command action and alias command`() {
        val action = ApiAction(name = "cat", aliases = listOf("cat"))
        val config = RandomApiConfig(actions = listOf(action))

        val primary = CommandResolver.parse("/random-api cat size=large", config)
        assertEquals(action, primary?.action)
        assertEquals(listOf("size=large"), primary?.args)

        val alias = CommandResolver.parse("/cat size=small", config)
        assertEquals(action, alias?.action)
        assertEquals(listOf("size=small"), alias?.args)
    }

    @Test
    fun `unknown action returns invocation without action`() {
        val config = RandomApiConfig(actions = listOf(ApiAction(name = "cat")))
        val invocation = CommandResolver.parse("/random-api dog", config)
        assertNull(invocation?.action)
        assertEquals(listOf("dog"), invocation?.args)
    }

    @Test
    fun `placeholder resolution handles named position default and required`() {
        val placeholders = listOf(
            PlaceholderConfig(name = "keyword", position = 0, required = true),
            PlaceholderConfig(name = "style", default = "cute"),
            PlaceholderConfig(name = "token", source = "named", required = true),
        )

        val resolved = PlaceholderResolver.resolve(placeholders, listOf("cat", "token=abc"))
        assertEquals("cat", resolved.values["keyword"])
        assertEquals("cute", resolved.values["style"])
        assertEquals("abc", resolved.values["token"])
        assertTrue(resolved.missingRequired.isEmpty())

        val missing = PlaceholderResolver.resolve(placeholders, listOf("cat"))
        assertEquals(listOf("token"), missing.missingRequired.map { it.name })
    }

    @Test
    fun `renders url query headers and body placeholders`() {
        val action = ApiAction(
            name = "search",
            request = RequestConfig(
                method = "POST",
                baseUrl = "https://example.test/api",
                path = "/search/{keyword}",
                headers = mapOf("Authorization" to "Bearer {token}"),
                query = mapOf("q" to "{keyword}"),
                body = mapOf("prompt" to "{keyword}", "count" to 1),
            ),
        )

        val request = RequestRenderer.render(action, mapOf("keyword" to "white cat", "token" to "abc"))
        assertEquals("https://example.test/api/search/white%20cat", request.url)
        assertEquals("white cat", request.query["q"])
        assertEquals("Bearer abc", request.headers["Authorization"])
        assertEquals(mapOf("prompt" to "white cat", "count" to 1), request.body)
    }

    @Test
    fun `extracts jsonpath text and resource`() {
        val response = RenderedHttpResponse(
            status = 200,
            finalUrl = "https://example.test",
            headers = emptyMap(),
            contentType = "application/json",
            body = """{"title":"hello","images":[{"url":"https://cdn.test/a.png"}]}""".toByteArray(),
        )

        val result = ResponseExtractor.extract(
            ResponseConfig(
                type = ResponseType.JSON,
                textPaths = listOf("$.title"),
                resourcePaths = listOf("$.images[*].url"),
            ),
            response,
        )

        assertEquals(listOf("hello"), result.texts)
        assertEquals(ResourceValue.Url("https://cdn.test/a.png"), result.resources.single())
    }

    @Test
    fun `extracts xpath text and resource`() {
        val response = RenderedHttpResponse(
            status = 200,
            finalUrl = "https://example.test",
            headers = emptyMap(),
            contentType = "application/xml",
            body = "<root><title>hello</title><image>https://cdn.test/a.png</image></root>".toByteArray(),
        )

        val result = ResponseExtractor.extract(
            ResponseConfig(
                type = ResponseType.XML,
                textPaths = listOf("/root/title"),
                resourcePaths = listOf("/root/image"),
            ),
            response,
        )

        assertEquals(listOf("hello"), result.texts)
        assertEquals(ResourceValue.Url("https://cdn.test/a.png"), result.resources.single())
    }

    @Test
    fun `resolves relative redirect location`() {
        assertEquals(
            "https://example.test/new/path",
            RedirectResolver.nextUrl("https://example.test/old/path", 302, "/new/path"),
        )
        assertNull(RedirectResolver.nextUrl("https://example.test/old/path", 200, "/new/path"))
    }
}
