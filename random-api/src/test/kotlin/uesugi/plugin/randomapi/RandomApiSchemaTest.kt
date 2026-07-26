package uesugi.plugin.randomapi

import com.typesafe.config.ConfigFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RandomApiSchemaTest {
    @Test
    fun `schema covers every configurable model field`() {
        val schema = readSchema()
        val values = schema.getValue("__value__") as Map<*, *>
        val actualPaths = values.keys.map(Any?::toString).toSet()

        assertEquals(EXPECTED_VALUE_PATHS, actualPaths)
        assertTrue(actualPaths.all { "[]" !in it }, "array paths must use CLI wildcard syntax")
        values.values.forEach { rawConfig ->
            val config = rawConfig as Map<*, *>
            config["type"]?.toString()?.let { type ->
                assertTrue(type in SUPPORTED_VALUE_TYPES)
            }
        }
    }

    @Test
    fun `schema enums match validator choices`() {
        val schema = readSchema()
        val enums = schema.getValue("__enum__") as Map<*, *>

        assertEquals(
            listOf("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD"),
            enums["actions.*.request.method"],
        )
        assertEquals(
            listOf("auto", "named", "position", "rest"),
            enums["actions.*.placeholders.*.source"],
        )
        assertEquals(
            listOf("auto", "json", "xml", "text", "resource"),
            enums["actions.*.response.type"],
        )
        assertEquals(
            listOf("image"),
            enums["actions.*.response.resource-kind"],
        )
        val descriptions = schema.getValue("__desc__") as Map<*, *>
        assertFalse(descriptions.keys.any { "[]" in it.toString() })
    }

    private fun readSchema(): Map<String, Any?> {
        val stream = javaClass.classLoader.getResourceAsStream("schema.json")
            ?: error("schema.json not found")
        return stream.reader().use { ConfigFactory.parseReader(it).root().unwrapped() }
    }

    private companion object {
        val SUPPORTED_VALUE_TYPES = setOf("string", "number", "boolean", "array", "object")

        val EXPECTED_VALUE_PATHS = setOf(
            "cmd",
            "timeout-ms",
            "max-redirects",
            "max-response-bytes",
            "max-resource-bytes",
            "max-resources",
            "max-text-chars",
            "actions",
            "actions.*",
            "actions.*.name",
            "actions.*.aliases",
            "actions.*.description",
            "actions.*.request",
            "actions.*.request.method",
            "actions.*.request.base-url",
            "actions.*.request.path",
            "actions.*.request.url",
            "actions.*.request.headers",
            "actions.*.request.query",
            "actions.*.request.body",
            "actions.*.request.content-type",
            "actions.*.request.use-proxy",
            "actions.*.placeholders",
            "actions.*.placeholders.*",
            "actions.*.placeholders.*.name",
            "actions.*.placeholders.*.description",
            "actions.*.placeholders.*.default",
            "actions.*.placeholders.*.required",
            "actions.*.placeholders.*.source",
            "actions.*.placeholders.*.position",
            "actions.*.placeholders.*.llm",
            "actions.*.placeholders.*.llm.enabled",
            "actions.*.response",
            "actions.*.response.type",
            "actions.*.response.text-paths",
            "actions.*.response.resource-paths",
            "actions.*.response.resource-kind",
            "actions.*.response.empty-message",
            "actions.*.send",
            "actions.*.send.text",
            "actions.*.send.text.enabled",
            "actions.*.send.resource",
            "actions.*.send.resource.enabled",
            "actions.*.send.order",
        )
    }
}
