package uesugi.plugin.randomapi

import kotlin.test.*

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
    fun `named arguments do not consume positional argument indexes`() {
        val placeholders = listOf(
            PlaceholderConfig(name = "keyword", source = "position", position = 0, required = true),
            PlaceholderConfig(name = "token", source = "named", required = true),
        )

        val resolved = PlaceholderResolver.resolve(placeholders, listOf("token=abc", "white cat"))

        assertEquals("white cat", resolved.values["keyword"])
        assertEquals("abc", resolved.values["token"])
    }

    @Test
    fun `LLM merge only fills allowed missing values and preserves user input`() {
        val placeholders = listOf(
            PlaceholderConfig(name = "keyword", required = true),
            PlaceholderConfig(name = "style", required = true, llm = LlmPlaceholderConfig(enabled = true)),
        )
        val initial = PlaceholderResolver.resolve(placeholders, listOf("keyword=cat"))

        val merged = PlaceholderResolver.mergeLlmValues(
            placeholders,
            initial,
            mapOf("keyword" to "dog", "style" to "watercolor", "unknown" to "ignored"),
        )

        assertEquals(mapOf("keyword" to "cat", "style" to "watercolor"), merged.values)
        assertTrue(merged.missingRequired.isEmpty())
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
    fun `rendering fails instead of sending unresolved placeholders`() {
        val action = ApiAction(
            name = "search",
            request = RequestConfig(url = "https://example.test/{keyword}"),
        )

        assertFailsWith<IllegalArgumentException> {
            RequestRenderer.render(action, emptyMap())
        }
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
    fun `missing jsonpath is treated as an empty optional value`() {
        val response = RenderedHttpResponse(
            status = 200,
            finalUrl = "https://example.test",
            headers = emptyMap(),
            contentType = "application/json",
            body = """{"title":"hello"}""".toByteArray(),
        )

        val result = ResponseExtractor.extract(
            ResponseConfig(type = ResponseType.JSON, textPaths = listOf("$.missing", "$.title")),
            response,
        )

        assertEquals(listOf("hello"), result.texts)
    }

    @Test
    fun `resource prefixes are parsed case insensitively`() {
        val response = RenderedHttpResponse(
            status = 200,
            finalUrl = "https://example.test",
            headers = emptyMap(),
            contentType = "application/json",
            body = """{"image":"BASE64://YWJj"}""".toByteArray(),
        )

        val result = ResponseExtractor.extract(
            ResponseConfig(type = ResponseType.JSON, resourcePaths = listOf("$.image")),
            response,
        )

        assertEquals(ResourceValue.Base64Data("YWJj"), result.resources.single())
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

    @Test
    fun `config validation rejects ambiguous aliases and unsafe limits`() {
        val request = RequestConfig(url = "https://example.test")
        val duplicateAliases = RandomApiConfig(
            actions = listOf(
                ApiAction(name = "cat", aliases = listOf("pic"), request = request),
                ApiAction(name = "dog", aliases = listOf("PIC"), request = request),
            ),
        )

        assertFailsWith<IllegalArgumentException> {
            RandomApiConfigValidator.validate(duplicateAliases)
        }
        assertFailsWith<IllegalArgumentException> {
            RandomApiConfigValidator.validate(RandomApiConfig(maxResponseBytes = 0))
        }
    }
}
