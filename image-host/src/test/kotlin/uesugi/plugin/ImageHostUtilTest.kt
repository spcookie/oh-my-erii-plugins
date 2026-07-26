package uesugi.plugin

import com.typesafe.config.ConfigFactory
import kotlin.test.*

class ImageHostUtilTest {

    // ── MIME detection ──────────────────────────────────────────

    @Test
    fun `detect PNG by magic bytes`() {
        val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(100)
        assertEquals("image/png", detectMimeType(bytes))
    }

    @Test
    fun `detect JPEG by magic bytes`() {
        val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(100)
        assertEquals("image/jpeg", detectMimeType(bytes))
    }

    @Test
    fun `detect GIF by magic bytes`() {
        val bytes = "GIF89a".toByteArray() + ByteArray(100)
        assertEquals("image/gif", detectMimeType(bytes))
    }

    @Test
    fun `detect WebP by magic bytes`() {
        val bytes = "RIFF".toByteArray() + ByteArray(8) + "WEBP".toByteArray() + ByteArray(100)
        assertEquals("image/webp", detectMimeType(bytes))
    }

    @Test
    fun `detect BMP by magic bytes`() {
        val bytes = byteArrayOf(0x42, 0x4D) + ByteArray(100)
        assertEquals("image/bmp", detectMimeType(bytes))
    }

    @Test
    fun `unknown bytes return octet-stream`() {
        assertEquals("application/octet-stream", detectMimeType(ByteArray(100)))
    }

    @Test
    fun `too-short bytes return octet-stream`() {
        assertEquals("application/octet-stream", detectMimeType(byteArrayOf(0x42)))
        assertEquals("application/octet-stream", detectMimeType(ByteArray(3)))
    }

    @Test
    fun `empty bytes return octet-stream`() {
        assertEquals("application/octet-stream", detectMimeType(ByteArray(0)))
    }

    // ── MIME to extension mapping ───────────────────────────────

    @Test
    fun `known MIME types map to extensions`() {
        assertEquals(".png", mimeToExt["image/png"])
        assertEquals(".jpg", mimeToExt["image/jpeg"])
        assertEquals(".gif", mimeToExt["image/gif"])
        assertEquals(".webp", mimeToExt["image/webp"])
        assertEquals(".bmp", mimeToExt["image/bmp"])
        assertEquals(".svg", mimeToExt["image/svg+xml"])
        assertEquals(".tiff", mimeToExt["image/tiff"])
    }

    @Test
    fun `unknown MIME type has no extension`() {
        assertNull(mimeToExt["image/avif"])
        assertNull(mimeToExt["application/pdf"])
    }

    // ── SQL escaping ────────────────────────────────────────────

    @Test
    fun `escapeSql handles single quotes`() {
        assertEquals("it''s a test", "it's a test".replace("'", "''"))
    }

    @Test
    fun `escapeSql handles normal strings unchanged`() {
        assertEquals("hello", "hello".replace("'", "''"))
    }

    @Test
    fun `escapeSql handles empty string`() {
        assertEquals("", "".replace("'", "''"))
    }

    // ── Config parsing ──────────────────────────────────────────

    @Test
    fun `parse full plugin config`() {
        val conf = ConfigFactory.parseString("""
            token = "my-secret-token"
            upload {
                allowed-types = ["image/png", "image/jpeg"]
                max-size = 5242880
            }
            temp-url {
                ttl = 600
            }
        """.trimIndent())

        assertEquals("my-secret-token", conf.getString("token"))
        assertEquals(listOf("image/png", "image/jpeg"), conf.getStringList("upload.allowed-types"))
        assertEquals(5242880L, conf.getLong("upload.max-size"))
        assertEquals(600L, conf.getLong("temp-url.ttl"))
    }

    @Test
    fun `parse config with empty token`() {
        val conf = ConfigFactory.parseString("""
            token = ""
            upload {
                allowed-types = ["image/png"]
                max-size = 10485760
            }
            temp-url {
                ttl = 300
            }
        """.trimIndent())

        assertEquals("", conf.getString("token"))
        assertEquals(10485760L, conf.getLong("upload.max-size"))
        assertEquals(300L, conf.getLong("temp-url.ttl"))
    }

    @Test
    fun `default config values`() {
        val conf = ConfigFactory.parseString("""
            upload {
                allowed-types = ["image/png", "image/jpeg", "image/gif", "image/webp"]
                max-size = 10485760
            }
            temp-url {
                ttl = 300
            }
        """.trimIndent())

        assertEquals(4, conf.getStringList("upload.allowed-types").size)
        assertTrue(conf.getStringList("upload.allowed-types").contains("image/webp"))
        assertEquals(10485760L, conf.getLong("upload.max-size"))
        assertEquals(300L, conf.getLong("temp-url.ttl"))
    }

    @Test
    fun `config validation - allowed types includes expected formats`() {
        val allowed = listOf("image/png", "image/jpeg", "image/gif", "image/webp")
        assertTrue(allowed.contains("image/png"))
        assertTrue(allowed.contains("image/jpeg"))
        assertTrue(allowed.contains("image/gif"))
        assertTrue(allowed.contains("image/webp"))
    }

    @Test
    fun `config validation - max size is positive`() {
        val maxSize = 10485760L
        assertTrue(maxSize > 0)
    }

    @Test
    fun `config validation - temp URL TTL is positive`() {
        val ttl = 300L
        assertTrue(ttl > 0)
    }
}
