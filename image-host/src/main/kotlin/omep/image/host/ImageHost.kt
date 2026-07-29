@file:Definition(pluginId = "image-host", version = "0.1.0", description = "本地图床，支持管理后台与随机图片API")

package omep.image.host

import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.*
import okio.Path.Companion.toPath
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.datetime.datetime
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import uesugi.spi.*
import uesugi.spi.annotation.*
import java.io.*
import java.util.*
import javax.imageio.ImageIO
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import io.ktor.server.routing.Route as KtorRoute

private val log = KotlinLogging.logger {}

// ── Module state ────────────────────────────────────────────────
private var authToken: String = ""
private lateinit var indexHtml: String
private lateinit var uploadHtml: String
private lateinit var db: Database
private lateinit var blob: Blob
private lateinit var mem: Mem
private lateinit var thumbnailService: ImageThumbnailService
private var uploadSemaphore = Semaphore(3)
private const val TEMP_TOKEN_PREFIX = "temp-token:"
private const val SCHEDULER_JOB_ID = "image-host.orphan-cleanup"
private const val DEFAULT_LIMIT = 24
private const val DEFAULT_UPLOAD_CONCURRENCY = 3
private const val MIME_HEADER_SIZE = 32

// ── Exposed Table ───────────────────────────────────────────────
object ImageTable : Table("image_host_images") {
    val id = varchar("id", 36)
    val filename = varchar("filename", 512)
    val originalName = varchar("original_name", 512)
    val contentType = varchar("content_type", 128)
    val size = long("size")
    val blobPath = varchar("blob_path", 1024)
    val width = integer("width").nullable()
    val height = integer("height").nullable()
    val uploadTime = datetime("upload_time")

    override val primaryKey = PrimaryKey(id)
}

// ── MIME → extension mapping ────────────────────────────────────
internal val mimeToExt = mapOf(
    "image/png" to ".png",
    "image/jpeg" to ".jpg",
    "image/gif" to ".gif",
    "image/webp" to ".webp",
    "image/bmp" to ".bmp",
    "image/svg+xml" to ".svg",
    "image/tiff" to ".tiff",
)

// ── JSON builders ───────────────────────────────────────────────
internal fun rowToJson(row: ResultRow): JsonObject = buildJsonObject {
    put("id", row[ImageTable.id])
    put("filename", row[ImageTable.filename])
    put("originalName", row[ImageTable.originalName])
    put("contentType", row[ImageTable.contentType])
    put("size", row[ImageTable.size])
    put("blobPath", row[ImageTable.blobPath])
    row[ImageTable.width]?.let { put("width", it) }
    row[ImageTable.height]?.let { put("height", it) }
    put("uploadTime", row[ImageTable.uploadTime].toString())
}

// ── Config helpers ──────────────────────────────────────────────
private data class PluginConf(
    val token: String?,
    val allowedTypes: List<String>,
    val maxSize: Long,
    val maxConcurrency: Int,
    val tempUrlTtl: Long,
)

private suspend fun loadConfig(): PluginConf {
    val config = useConfig()
    val conf = config()
    return PluginConf(
        token = config.findEnv(conf.getString("token")),
        allowedTypes = conf.getStringList("upload.allowed-types"),
        maxSize = conf.getLong("upload.max-size"),
        maxConcurrency = if (conf.hasPath("upload.max-concurrency")) {
            conf.getInt("upload.max-concurrency").coerceIn(1, 16)
        } else {
            DEFAULT_UPLOAD_CONCURRENCY
        },
        tempUrlTtl = conf.getLong("temp-url.ttl"),
    )
}

// ── Lifecycle ───────────────────────────────────────────────────

@OnLoad
suspend fun onLoad() {
    // Capture services first — must succeed before any other init
    db = useDatabase()
    blob = useBlob()
    mem = useMem()
    thumbnailService = ImageThumbnailService(db, blob)

    val pluginConf = loadConfig()
    uploadSemaphore = Semaphore(pluginConf.maxConcurrency)

    // 1. Auth token
    authToken = if (pluginConf.token.isNullOrBlank()) {
        val generated = UUID.randomUUID().toString()
        log.info { "Image-host token: $generated" }
        generated
    } else {
        pluginConf.token
    }

    // 2. Cache static pages
    val config = useConfig()
    indexHtml = config.readResource("image-host/index.html").reader().readText()
    uploadHtml = config.readResource("image-host/upload.html").reader().readText()

    // 3. Create DB schema
    useDatabase().execute {
        SchemaUtils.create(ImageTable)
    }

    val server = useServer()
    server.registerPrefix("i")
    val contextPath = server.contextUrl.build().encodedPath.trimEnd('/') + "/"

    val pluginConfig = useConfig()

    // 4. Register routes
    server.route {
        registerRoutes(pluginConf, pluginConfig, contextPath)
    }

    // 5. Schedule orphan blob cleanup (non-suspend lambda wrapping)
    useScheduler().scheduleRecurrently(SCHEDULER_JOB_ID, 30.minutes) {
        runBlocking { cleanupOrphanBlobs() }
    }

    log.info { "Image-host plugin loaded, admin: ${server.contextUrl}/image-host?token=$authToken" }
}

@OnUnload
fun pluginUnload() {
    log.info { "Image-host plugin unloading" }
}

// ── Auth check (not extension, used directly in routes) ─────────
private fun checkAuth(call: ApplicationCall): Boolean {
    var token = call.request.queryParameters["token"]
    if (token == null) {
        val header = call.request.headers["Authorization"]
        if (header != null && header.startsWith("Bearer ", ignoreCase = true)) {
            token = header.removePrefix("Bearer ").trim()
        }
    }
    return token != null && token == authToken
}

// ── Route registration ──────────────────────────────────────────

private fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1048576 -> "${"%.1f".format(bytes / 1024.0)} KB"
    else -> "${"%.1f".format(bytes / 1048576.0)} MB"
}

private fun KtorRoute.registerRoutes(conf: PluginConf, pluginConfig: PluginConfig, contextPath: String) {
    // Static pages
    get("/image-host") {
        if (!checkAuth(call)) {
            call.respondText("Unauthorized", status = HttpStatusCode.Unauthorized)
            return@get
        }
        call.respondText(indexHtml.replace("{{CONTEXT_PATH}}", contextPath), ContentType.Text.Html)
    }
    get("/image-host/upload") {
        if (!checkAuth(call)) {
            call.respondText("Unauthorized", status = HttpStatusCode.Unauthorized)
            return@get
        }
        call.respondText(
            uploadHtml.replace("{{CONTEXT_PATH}}", contextPath)
                .replace("{{MAX_SIZE}}", formatSize(conf.maxSize))
                .replace("{{UPLOAD_CONCURRENCY}}", conf.maxConcurrency.toString())
                .replace(
                    "{{ALLOWED_TYPES}}",
                    conf.allowedTypes.joinToString(", ") { it.removePrefix("image/").uppercase() }),
            ContentType.Text.Html
        )
    }

    // Static resources
    get("/image-host/static/{path...}") {
        val path = call.parameters.getAll("path")?.joinToString("/") ?: ""
        val resourcePath = "image-host/$path"
        val ct = when {
            path.endsWith(".css") -> ContentType.Text.CSS
            path.endsWith(".js") -> ContentType.Text.JavaScript
            path.endsWith(".woff2") -> ContentType("font", "woff2")
            path.endsWith(".woff") -> ContentType("font", "woff")
            else -> ContentType.Application.OctetStream
        }
        if (path.endsWith(".js") || path.endsWith(".css")) {
            val text = pluginConfig.readResource(resourcePath).reader().readText()
            call.respondText(text.replace("{{CONTEXT_PATH}}", contextPath), ct)
        } else {
            call.respondBytes(pluginConfig.readResource(resourcePath).readBytes(), ct)
        }
    }

    // ── API ──

    get("/api/image-host/images") {
        if (!checkAuth(call)) {
            call.respondText("Unauthorized", status = HttpStatusCode.Unauthorized); return@get
        }
        val sort = call.request.queryParameters["sort"] ?: "upload_time"
        val order = call.request.queryParameters["order"] ?: "desc"
        val search = call.request.queryParameters["search"]
        val cursor = call.request.queryParameters["cursor"]
        val limit = (call.request.queryParameters["limit"]?.toIntOrNull() ?: DEFAULT_LIMIT).coerceIn(1, 100)
        val sortOrder = if (order == "asc") SortOrder.ASC else SortOrder.DESC
        if (cursor != null && sort != "filename" && parseUploadTimeCursor(cursor) == null) {
            call.respondText(
                buildJsonObject { put("error", "Invalid upload_time cursor") }.toString(),
                ContentType.Application.Json,
                HttpStatusCode.BadRequest,
            )
            return@get
        }

        val result = try {
            db.execute {
                val sortCol: Expression<*> = when (sort) {
                    "filename" -> ImageTable.filename; else -> ImageTable.uploadTime
                }
                val rows = ImageTable.selectAll()
                    .where(buildWhere(search, cursor, sortOrder, sort))
                    .orderBy(sortCol to sortOrder)
                    .limit(limit + 1).toList()
                val hasMore = rows.size > limit
                val items = rows.take(limit).map { rowToJson(it) }
                val nextCursor: String? = if (hasMore) {
                    val lastRow = rows[limit - 1]
                    when (sort) {
                        "filename" -> lastRow[ImageTable.filename]
                        else -> lastRow[ImageTable.uploadTime].toString()
                    }
                } else {
                    null
                }
                buildJsonObject {
                    put("items", buildJsonArray { items.forEach { add(it) } })
                    if (nextCursor != null) put("nextCursor", nextCursor) else put("nextCursor", JsonNull)
                }
            }
        } catch (e: Exception) {
            log.error(e) { "Failed to list images" }
            call.respondText(
                buildJsonObject { put("error", "Failed to list images") }.toString(),
                ContentType.Application.Json,
                HttpStatusCode.InternalServerError,
            )
            return@get
        }
        call.respondText(result.toString(), ContentType.Application.Json)
    }

    // Upload
    post("/api/image-host/images") {
        if (!checkAuth(call)) {
            call.respondText("Unauthorized", status = HttpStatusCode.Unauthorized); return@post
        }
        val requestLength = call.request.header(HttpHeaders.ContentLength)?.toLongOrNull()
        if (requestLength != null && requestLength > conf.maxSize) {
            respondUploadError(call, "File exceeds size limit", HttpStatusCode.PayloadTooLarge)
            return@post
        }
        val semaphore = uploadSemaphore
        if (!semaphore.tryAcquire()) {
            call.response.header(HttpHeaders.RetryAfter, "1")
            respondUploadError(call, "Too many concurrent uploads", HttpStatusCode.TooManyRequests)
            return@post
        }

        var storedPath: String? = null
        var metadataStored = false
        try {
            val originalName = call.request.queryParameters["filename"] ?: "unknown"
            var ct = (call.request.queryParameters["contentType"] ?: call.request.contentType().toString())
                .substringBefore(';')
                .trim()
                .lowercase()

            val uuid = UUID.randomUUID().toString()
            var size = 0L
            call.receiveStream().use { incoming ->
                val header = incoming.readNBytes(MIME_HEADER_SIZE)
                if (header.isEmpty()) {
                    respondUploadError(call, "No file data", HttpStatusCode.BadRequest)
                    return@post
                }
                if (ct.isEmpty() || ct == "application/octet-stream") ct = detectMimeType(header)
                if (ct !in conf.allowedTypes) {
                    respondUploadError(call, "File type $ct not allowed", HttpStatusCode.UnsupportedMediaType)
                    return@post
                }

                val ext = mimeToExt[ct] ?: ".bin"
                val bp = "images/$uuid$ext"
                storedPath = bp
                val uploadStream = SizeLimitedInputStream(
                    SequenceInputStream(ByteArrayInputStream(header), incoming),
                    conf.maxSize
                )
                blob.set(bp.toPath(), uploadStream)
                size = uploadStream.bytesRead
            }

            val bp = checkNotNull(storedPath)
            val fn = bp.substringAfterLast('/')
            val dimensions = runCatching {
                blob.get(bp.toPath()).use(::readImageDimensions)
            }.getOrNull()
            val now = Clock.System.now()
            db.execute {
                execRaw(
                    "INSERT INTO image_host_images (id, filename, original_name, content_type, \"size\", blob_path, width, height, upload_time) " +
                            "VALUES ('$uuid', '$fn', '${
                                originalName.replace(
                                    "'",
                                    "''"
                                )
                            }', '$ct', $size, '$bp', ${dimensions?.first ?: "NULL"}, ${dimensions?.second ?: "NULL"}, '$now')"
                )
            }
            metadataStored = true
            val res = db.execute { rowToJson(ImageTable.selectAll().where { ImageTable.id eq uuid }.single()) }
            call.respondText(res.toString(), ContentType.Application.Json, HttpStatusCode.Created)
        } catch (_: UploadTooLargeException) {
            if (!metadataStored) storedPath?.let { runCatching { blob.delete(it.toPath()) } }
            respondUploadError(call, "File exceeds size limit", HttpStatusCode.PayloadTooLarge)
        } catch (e: Exception) {
            if (!metadataStored) storedPath?.let { runCatching { blob.delete(it.toPath()) } }
            log.error(e) { "Upload failed" }
            respondUploadError(call, "Internal server error", HttpStatusCode.InternalServerError)
        } finally {
            semaphore.release()
        }
    }

    // Get single
    get("/api/image-host/images/{id}") {
        if (!checkAuth(call)) {
            call.respondText("Unauthorized", status = HttpStatusCode.Unauthorized); return@get
        }
        val r = db.execute {
            ImageTable.selectAll().where { ImageTable.id eq (call.parameters["id"] ?: "") }.singleOrNull()
                ?.let { rowToJson(it) }
        }
        if (r == null) call.respondText(
            buildJsonObject { put("error", "Image not found") }.toString(),
            ContentType.Application.Json,
            HttpStatusCode.NotFound
        )
        else call.respondText(r.toString(), ContentType.Application.Json)
    }

    // Delete
    delete("/api/image-host/images/{id}") {
        if (!checkAuth(call)) {
            call.respondText("Unauthorized", status = HttpStatusCode.Unauthorized); return@delete
        }
        val imageId = call.parameters["id"] ?: ""
        val bp = db.execute {
            ImageTable.selectAll().where { ImageTable.id eq imageId }.singleOrNull()?.get(ImageTable.blobPath)
        }
        if (bp == null) {
            call.respondText(
                buildJsonObject { put("error", "Image not found") }.toString(),
                ContentType.Application.Json,
                HttpStatusCode.NotFound
            ); return@delete
        }
        try {
            blob.delete(bp.toPath())
        } catch (e: Exception) {
            log.warn { "Failed to delete blob $bp: ${e.message}" }
        }
        thumbnailService.delete(imageId)
        db.execute { execRaw("DELETE FROM image_host_images WHERE id = '$imageId'") }
        call.respond(HttpStatusCode.NoContent)
    }

    // Temp URL for a specific image
    get("/api/image-host/images/{id}/temp-url") {
        if (!checkAuth(call)) {
            call.respondText("Unauthorized", status = HttpStatusCode.Unauthorized); return@get
        }
        val imageId = call.parameters["id"] ?: ""
        findImageOr404(call, imageId) ?: return@get
        val tempUuid = UUID.randomUUID().toString()
        mem.set(
            "$TEMP_TOKEN_PREFIX$tempUuid",
            imageId,
            conf.tempUrlTtl.seconds,
            ExpireStrategy.AFTER_WRITE
        )
        call.respondText(
            buildJsonObject { put("url", "${contextPath}t/image-host/$tempUuid") }.toString(),
            ContentType.Application.Json
        )
    }

    // Download
    get("/api/image-host/images/{id}/download") {
        if (!checkAuth(call)) {
            call.respondText("Unauthorized", status = HttpStatusCode.Unauthorized); return@get
        }
        val row = findImageOr404(call, call.parameters["id"] ?: "") ?: return@get
        call.response.header(
            HttpHeaders.ContentDisposition,
            ContentDisposition.Attachment.withParameter(
                ContentDisposition.Parameters.FileName,
                row[ImageTable.originalName]
            ).toString()
        )
        respondImageBytes(call, row)
    }

    // Thumbnail
    get("/api/image-host/images/{id}/thumbnail") {
        if (!checkAuth(call)) {
            call.respondText("Unauthorized", status = HttpStatusCode.Unauthorized); return@get
        }
        val imageId = call.parameters["id"] ?: ""
        val qualityStr = call.request.queryParameters["quality"]
        val quality = if (qualityStr == null) ThumbnailQuality.EXTREME
        else try {
            ThumbnailQuality.valueOf(qualityStr.uppercase())
        } catch (_: Exception) {
            call.respondText(
                buildJsonObject { put("error", "Invalid quality parameter. Use 'extreme' or 'balanced'") }.toString(),
                ContentType.Application.Json,
                HttpStatusCode.BadRequest
            ); return@get
        }

        val thumbBytes = thumbnailService.getOrGenerate(imageId, quality)
        if (thumbBytes != null) {
            call.respondBytes(thumbBytes, ContentType.Image.JPEG)
        } else {
            // Fallback to original
            val row = findImageOr404(call, imageId) ?: return@get
            respondImageBytes(call, row)
        }
    }

    // Random — returns balanced thumbnail directly, falls back to 302 redirect
    get("/api/image-host/random") {
        if (!checkAuth(call)) {
            call.respondText("Unauthorized", status = HttpStatusCode.Unauthorized); return@get
        }
        val row = db.execute {
            val count = ImageTable.selectAll().count()
            if (count == 0L) null
            else ImageTable.selectAll().limit(1)
                .offset((Math.random() * count).toLong()).single()
        }
        if (row == null) {
            call.respondText(
                buildJsonObject { put("error", "Image library is empty") }.toString(),
                ContentType.Application.Json,
                HttpStatusCode.NotFound
            ); return@get
        }
        val imageId = row[ImageTable.id]
        val thumbBytes = thumbnailService.getOrGenerate(imageId, ThumbnailQuality.BALANCED)
        if (thumbBytes != null) {
            call.response.header(HttpHeaders.CacheControl, "no-cache")
            call.respondBytes(thumbBytes, ContentType.Image.JPEG)
        } else {
            // Fallback to temp URL redirect
            val tempUuid = UUID.randomUUID().toString()
            mem.set(
                "$TEMP_TOKEN_PREFIX$tempUuid",
                imageId,
                conf.tempUrlTtl.seconds,
                ExpireStrategy.AFTER_WRITE
            )
            call.response.header(HttpHeaders.Location, "${contextPath}t/image-host/$tempUuid")
            call.respond(HttpStatusCode.Found)
        }
    }

    // Temp URL
    get("/t/image-host/{uuid}") {
        val imageId = mem.get("$TEMP_TOKEN_PREFIX${call.parameters["uuid"]}") ?: run {
            call.respondText(
                buildJsonObject { put("error", "Token expired or invalid") }.toString(),
                ContentType.Application.Json,
                HttpStatusCode.NotFound
            ); return@get
        }
        val row = findImageOr404(call, imageId) ?: return@get
        respondImageBytes(call, row)
    }
}

// ── Query builder ───────────────────────────────────────────────
internal fun buildWhere(search: String?, cursor: String?, sortOrder: SortOrder, sort: String): Op<Boolean> {
    var op: Op<Boolean> = Op.TRUE
    if (!search.isNullOrBlank()) {
        op = op and ((ImageTable.filename like "%$search%") or (ImageTable.originalName like "%$search%"))
    }
    if (!cursor.isNullOrBlank()) {
        val cursorOp = when (sort) {
            "filename" -> if (sortOrder == SortOrder.ASC) {
                ImageTable.filename greater cursor
            } else {
                ImageTable.filename less cursor
            }

            else -> {
                val cursorTime = requireNotNull(parseUploadTimeCursor(cursor)) {
                    "Invalid upload_time cursor"
                }
                if (sortOrder == SortOrder.ASC) {
                    ImageTable.uploadTime greater cursorTime
                } else {
                    ImageTable.uploadTime less cursorTime
                }
            }
        }
        op = op and cursorOp
    }
    return op
}

internal fun parseUploadTimeCursor(cursor: String): LocalDateTime? =
    runCatching { LocalDateTime.parse(cursor) }.getOrNull()

// ── Exec wrapper ────────────────────────────────────────────────
@Suppress("USELESS_CAST")
internal fun execRaw(sql: String) {
    val tx = TransactionManager.current()
    (tx as JdbcTransaction)
        .exec(sql, emptyList(), StatementType.INSERT)
}


// ── Helpers ─────────────────────────────────────────────────────
internal fun detectMimeType(bytes: ByteArray): String {
    if (bytes.size < 4) return "application/octet-stream"
    return when {
        bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
        bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() -> "image/png"
        bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte() -> "image/gif"
        bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte() && bytes[3] == 0x46.toByte() -> "image/webp"
        bytes[0] == 0x42.toByte() && bytes[1] == 0x4D.toByte() -> "image/bmp"
        else -> "application/octet-stream"
    }
}

private class UploadTooLargeException : IOException("Upload exceeds configured size limit")

internal class SizeLimitedInputStream(
    input: InputStream,
    private val maxBytes: Long
) : FilterInputStream(input) {
    var bytesRead: Long = 0
        private set

    override fun read(): Int {
        val value = super.read()
        if (value >= 0) recordRead(1)
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = super.read(buffer, offset, length)
        if (count > 0) recordRead(count.toLong())
        return count
    }

    private fun recordRead(count: Long) {
        bytesRead += count
        if (bytesRead > maxBytes) throw UploadTooLargeException()
    }
}

internal fun readImageDimensions(input: InputStream): Pair<Int, Int>? {
    val imageInput = ImageIO.createImageInputStream(input) ?: return null
    imageInput.use {
        val readers = ImageIO.getImageReaders(it)
        if (!readers.hasNext()) return null
        val reader = readers.next()
        return try {
            reader.input = it
            reader.getWidth(0) to reader.getHeight(0)
        } finally {
            reader.dispose()
        }
    }
}

private suspend fun findImageOr404(call: ApplicationCall, imageId: String): ResultRow? {
    val row = db.execute {
        ImageTable.selectAll().where { ImageTable.id eq imageId }.singleOrNull()
    }
    if (row == null) {
        call.respondText(
            buildJsonObject { put("error", "Image not found") }.toString(),
            ContentType.Application.Json,
            HttpStatusCode.NotFound
        )
    }
    return row
}

private suspend fun respondImageBytes(call: ApplicationCall, row: ResultRow) {
    try {
        call.respondBytes(
            blob.get(row[ImageTable.blobPath].toPath()).readBytes(),
            ContentType.parse(row[ImageTable.contentType])
        )
    } catch (_: Exception) {
        log.warn { "Blob missing: ${row[ImageTable.blobPath]}" }
        call.respondText(
            buildJsonObject { put("error", "Image file not found") }.toString(),
            ContentType.Application.Json,
            HttpStatusCode.NotFound
        )
    }
}

private suspend fun respondUploadError(call: ApplicationCall, message: String, status: HttpStatusCode) {
    call.respondText(
        buildJsonObject { put("error", message) }.toString(),
        ContentType.Application.Json,
        status
    )
}

private suspend fun cleanupOrphanBlobs() {
    try {
        val dbPaths = db.execute { ImageTable.selectAll().map { it[ImageTable.blobPath] }.toSet() }
        log.debug { "Orphan blob check: ${dbPaths.size} paths in DB" }
    } catch (e: Exception) {
        log.warn { "Orphan blob cleanup failed: ${e.message}" }
    }
}
