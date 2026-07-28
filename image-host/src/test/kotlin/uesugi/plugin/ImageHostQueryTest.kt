package uesugi.plugin

import kotlinx.datetime.LocalDateTime
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import uesugi.plugin.ImageTable.blobPath
import uesugi.plugin.ImageTable.contentType
import uesugi.plugin.ImageTable.filename
import uesugi.plugin.ImageTable.originalName
import java.util.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ImageHostQueryTest {

    @Test
    fun `upload time cursor is parsed as datetime for the next page`() {
        val database = newDatabase()
        transaction(database) {
            SchemaUtils.create(ImageTable)
            insertImage("newer", LocalDateTime.parse("2026-07-28T10:00:00"))
            insertImage("cursor", LocalDateTime.parse("2026-07-28T09:00:00"))
            insertImage("older", LocalDateTime.parse("2026-07-28T08:00:00"))

            val rows = ImageTable.selectAll()
                .where(buildWhere(null, "2026-07-28T09:00:00", SortOrder.DESC, "upload_time"))
                .orderBy(ImageTable.uploadTime to SortOrder.DESC)
                .toList()

            assertEquals(listOf("older"), rows.map { it[ImageTable.id] })
        }
    }

    @Test
    fun `upload time cursor validation rejects malformed values`() {
        assertNotNull(parseUploadTimeCursor("2026-07-28T09:00:00"))
        assertNull(parseUploadTimeCursor("not-a-date"))
    }

    private fun newDatabase(): Database =
        Database.connect(
            url = "jdbc:h2:mem:image-host-${UUID.randomUUID()};MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
            driver = "org.h2.Driver",
        )

    private fun insertImage(id: String, uploadTime: LocalDateTime) {
        ImageTable.insert {
            it[ImageTable.id] = id
            it[filename] = "$id.png"
            it[originalName] = "$id.png"
            it[contentType] = "image/png"
            it[size] = 1L
            it[blobPath] = "images/$id.png"
            it[width] = 1
            it[height] = 1
            it[ImageTable.uploadTime] = uploadTime
        }
    }
}
