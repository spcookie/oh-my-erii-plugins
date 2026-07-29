package omep.image.host

import io.github.oshai.kotlinlogging.KotlinLogging
import net.coobird.thumbnailator.Thumbnails
import okio.Path.Companion.toPath
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import uesugi.spi.Blob
import uesugi.spi.Database
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

private val log = KotlinLogging.logger {}

class ImageThumbnailService(
    private val db: Database,
    private val blob: Blob,
) {
    suspend fun getOrGenerate(imageId: String, quality: ThumbnailQuality): ByteArray? {
        val row = db.execute {
            ImageTable.selectAll().where { ImageTable.id eq imageId }.singleOrNull()
        } ?: return null

        val thumbPath = thumbnailPath(imageId, quality)

        try {
            return blob.get(thumbPath).readBytes()
        } catch (_: Exception) {
            // Not cached, generate below
        }

        val thumbBytes = try {
            blob.get(row[ImageTable.blobPath].toPath()).use { originalStream ->
                val output = ByteArrayOutputStream()
                Thumbnails.of(originalStream)
                    .size(quality.maxWidth, quality.maxHeight)
                    .outputFormat(THUMBNAIL_FORMAT)
                    .outputQuality(quality.outputQuality)
                    .toOutputStream(output)
                output.toByteArray()
            }
        } catch (e: Exception) {
            log.warn(e) { "Thumbnail generation failed for $imageId" }
            return null
        }

        try {
            blob.set(thumbPath, ByteArrayInputStream(thumbBytes))
        } catch (e: Exception) {
            log.warn(e) { "Failed to cache thumbnail for $imageId" }
        }

        return thumbBytes
    }

    suspend fun delete(imageId: String) {
        for (quality in ThumbnailQuality.entries) {
            try {
                blob.delete(thumbnailPath(imageId, quality))
            } catch (_: Exception) {
                // Thumbnail may not exist
            }
        }
    }

    companion object {
        private const val THUMBNAIL_FORMAT = "jpg"

        private fun thumbnailPath(imageId: String, quality: ThumbnailQuality) =
            "thumbnails/${quality.dirName()}/$imageId.$THUMBNAIL_FORMAT".toPath()
    }
}
