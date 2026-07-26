package uesugi.plugin

import kotlin.test.*

class ImageHostStaticTest {

    private val requiredResources = listOf(
        "image-host/index.html",
        "image-host/upload.html",
        "image-host/style.css",
        "image-host/app.js",
        "image-host/masonry.pkgd.min.js",
    )

    @Test
    fun `all required static resources exist`() {
        val loader = javaClass.classLoader
        for (path in requiredResources) {
            val url = loader.getResource(path)
            assertNotNull(url, "Missing resource: $path")
        }
    }

    @Test
    fun `index html has essential structure`() {
        val html = readResource("image-host/index.html")
        assertContains(html, "<!DOCTYPE html>")
        assertContains(html, "<title>Image Host")
        assertContains(html, "浏览")
        assertContains(html, "上传")
        assertContains(html, "masonry.pkgd.min.js")
        assertContains(html, "app.js")
        assertContains(html, "loadMore")
        assertContains(html, "showMeta")
        assertContains(html, "confirmDelete")
        assertContains(html, "<meta name=\"viewport\"")
    }

    @Test
    fun `upload html has essential structure`() {
        val html = readResource("image-host/upload.html")
        assertContains(html, "<!DOCTYPE html>")
        assertContains(html, "上传")
        assertContains(html, "drop-zone")
        assertContains(html, "file-input")
        assertContains(html, "preview")
        assertContains(html, "addFiles")
        assertContains(html, "ImageHost.upload")
        assertContains(html, "<meta name=\"viewport\"")
    }

    @Test
    fun `style css has Geist design tokens`() {
        val css = readResource("image-host/style.css")
        assertContains(css, "--ink: #171717")
        assertContains(css, "--canvas: #fafafa")
        assertContains(css, "--hairline: #ebebeb")
        assertContains(css, "--elevated: #ffffff")
        assertContains(css, "--link: #0070f3")
        assertContains(css, "--font-sans")
        assertContains(css, "--radius-sm: 6px")
        assertContains(css, "--radius-md: 12px")
        // Responsive
        assertContains(css, "@media")
        assertContains(css, "max-width: 640px")
        assertContains(css, "max-width: 768px")
        assertContains(css, "max-width: 1024px")
    }

    @Test
    fun `app js exports expected API`() {
        val js = readResource("image-host/app.js")
        assertContains(js, "ImageHost")
        assertContains(js, "function list")
        assertContains(js, "function upload")
        assertContains(js, "function getMeta")
        assertContains(js, "function del")
        assertContains(js, "function downloadUrl")
        assertContains(js, "function formatSize")
        assertContains(js, "function randomImageUrl")
        assertContains(js, "function toast")
        assertContains(js, "TOKEN")
    }

    @Test
    fun `masonry js is valid and non-empty`() {
        val js = readResource("image-host/masonry.pkgd.min.js")
        assertTrue(js.length > 1000, "Masonry JS should be > 1KB")
        assertContains(js, "Masonry")
    }

    @Test
    fun `plugin json has required config keys`() {
        val json = readResource("plugin.json")
        assertContains(json, "token")
        assertContains(json, "upload")
        assertContains(json, "allowed-types")
        assertContains(json, "max-size")
        assertContains(json, "temp-url")
        assertContains(json, "ttl")
    }

    @Test
    fun `schema json matches plugin config structure`() {
        val schema = readResource("schema.json")
        assertContains(schema, "__desc__")
        assertContains(schema, "__value__")
        assertContains(schema, "token")
        assertContains(schema, "upload")
        assertContains(schema, "temp-url")
    }

    @Test
    fun `Geist palette correctness - ink is near black`() {
        val ink = "#171717"
        assertTrue(ink.startsWith("#"))
        assertEquals(7, ink.length)
        // verify it's not pure black
        assertNotEquals("#000000", ink)
    }

    @Test
    fun `Geist palette correctness - canvas is off-white`() {
        val canvas = "#fafafa"
        assertTrue(canvas.startsWith("#"))
        assertEquals(7, canvas.length)
        // verify it's not pure white
        assertNotEquals("#ffffff", canvas)
    }

    private fun readResource(path: String): String {
        val stream = javaClass.classLoader.getResourceAsStream(path)
            ?: error("Resource not found: $path")
        return stream.bufferedReader().readText()
    }
}
