package omep.near

import io.ktor.http.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uesugi.common.toolkit.BrowserScraper
import uesugi.common.toolkit.BrowserScraperHolder
import uesugi.onebot.core.message.buildMessage
import uesugi.spi.Meta
import uesugi.spi.annotation.useConfig
import uesugi.spi.annotation.useServer
import uesugi.spi.sendMessage
import java.util.*
import java.util.concurrent.ConcurrentHashMap

private val htmlCache = ConcurrentHashMap<String, String>()
private val templateCache = ConcurrentHashMap<String, String>()

@Volatile
private var serverReady = false
private val serverLock = Any()

private suspend fun loadTemplate(name: String): String {
    templateCache[name]?.let { return it }
    val content = withContext(Dispatchers.IO) {
        useConfig().readResource(name).readAllBytes()
    }.decodeToString()
    templateCache[name] = content
    return content
}

private suspend fun ensureServer() {
    if (serverReady) return
    val server = useServer()
    synchronized(serverLock) {
        if (serverReady) return
        server.route {
            get("/near-game/{id}") {
                val id = call.parameters["id"]!!
                val html = htmlCache.remove(id)
                if (html != null) call.respondText(html, ContentType.Text.Html)
                else call.respondText("Not found", ContentType.Text.Plain)
            }
        }
        serverReady = true
    }
}

internal suspend fun renderAndSendGameCard(meta: Meta, game: GameState, won: Boolean) {
    val template = loadTemplate("near-game-card.html")

    val targetSection = if (won) {
        """
        <span class="target-revealed">${escapeHtml(game.targetWord)}</span>
        <div class="win-star">
            <svg width="40" height="40" viewBox="0 0 24 24" fill="#f1c40f" stroke="#e67e22" stroke-width="1">
                <polygon points="12,2 15.09,8.26 22,9.27 17,14.14 18.18,21.02 12,17.77 5.82,21.02 7,14.14 2,9.27 8.91,8.26"/>
            </svg>
            <div class="win-msg">恭喜猜中！</div>
        </div>
        """.trimIndent()
    } else {
        """<span class="target-placeholder">？</span>"""
    }

    val hintSection = if (game.releasedHintIndices.isNotEmpty()) {
        val hintTemplate = loadTemplate("near-hint-row.html")
        val hints = game.releasedHintIndices.sorted().joinToString("\n") { idx ->
            hintTemplate
                .replace("{{INDEX}}", (idx + 1).toString())
                .replace("{{HINT}}", escapeHtml(game.hints[idx]))
        }
        """
        <div class="hint-section">
            <div class="hint-title">提示</div>
            $hints
        </div>
        """.trimIndent()
    } else ""

    val guessTemplate = loadTemplate("near-guess-row.html")
    val guesses = game.guessRecords
        .groupBy { it.userId }
        .mapValues { it.value.maxBy { r -> r.similarity } }
        .values
        .sortedByDescending { it.similarity }

    val guessRows = guesses.joinToString("\n") { record ->
        val pct = (record.similarity * 100).toInt()
        guessTemplate
            .replace("{{AVATAR}}", buildAvatarHtml(record.userId, record.nick))
            .replace("{{WORD}}", escapeHtml(record.guessWord))
            .replace("{{PCT}}", pct.toString())
            .replace("{{BAR_COLOR}}", barColor(pct))
    }

    val html = template
        .replace("{{TARGET_SECTION}}", targetSection)
        .replace("{{HINT_SECTION}}", hintSection)
        .replace("{{GUESS_ROWS}}", guessRows)
        .replace("{{GUESS_COUNT}}", game.guessRecords.size.toString())

    renderAndSend(meta, html)
}

internal suspend fun renderAndSendRankCard(meta: Meta, rankings: GroupRankings) {
    val template = loadTemplate("near-rank-card.html")
    val rowTemplate = loadTemplate("near-rank-row.html")
    val currentUserId = meta.senderId

    val rows = rankings.entries.mapIndexed { index, entry ->
        val rank = index + 1
        val badgeClass = when (rank) {
            1 -> "rank-badge-1"
            2 -> "rank-badge-2"
            3 -> "rank-badge-3"
            else -> ""
        }
        val rowClass = if (entry.userId == currentUserId) "row-self" else ""
        rowTemplate
            .replace("{{ROW_CLASS}}", rowClass)
            .replace("{{BADGE_CLASS}}", badgeClass)
            .replace("{{RANK}}", rank.toString())
            .replace("{{AVATAR}}", buildAvatarHtml(entry.userId, entry.nick))
            .replace("{{NICK}}", escapeHtml(entry.nick))
            .replace("{{WINS}}", entry.wins.toString())
    }.joinToString("\n")

    val html = template
        .replace("{{RANK_ROWS}}", rows)
        .replace("{{TOTAL_COUNT}}", rankings.entries.size.toString())

    renderAndSend(meta, html)
}

private suspend fun renderAndSend(meta: Meta, html: String) {
    ensureServer()
    val id = UUID.randomUUID().toString()
    htmlCache[id] = html

    val server = useServer()
    val url = URLBuilder().takeFrom(server.contextUrl.buildString()).apply {
        appendPathSegments("near-game", id)
    }.buildString()

    val screenshot = withContext(Dispatchers.IO) {
        try {
            BrowserScraperHolder.getInstance().takeFullScreenshot(
                url = url,
                width = 600,
                height = 800,
                quality = 90,
                type = BrowserScraper.ScreenshotType.PNG,
                waitForNetworkIdle = true,
                fitContent = true,
            )
        } catch (_: Exception) {
            null
        }
    }

    htmlCache.remove(id)

    if (screenshot != null) {
        val base64 = Base64.getEncoder().encodeToString(screenshot)
        meta.sendMessage(buildMessage { image("base64://$base64") })
    } else {
        meta.sendMessage(buildMessage { text("游戏卡片生成失败，请重试") })
    }
}

private fun buildAvatarHtml(userId: String, nick: String): String {
    val template = templateCache["near-avatar.html"]
        ?: return """<span class="avatar-fallback" style="display:inline-flex;background:${avatarColor(userId)};">${
            escapeHtml(
                nick.firstOrNull()?.toString() ?: "?"
            )
        }</span>"""
    val bgColor = avatarColor(userId)
    val initial = nick.firstOrNull()?.toString() ?: "?"
    return template
        .replace("{{USER_ID}}", userId)
        .replace("{{BG_COLOR}}", bgColor)
        .replace("{{INITIAL}}", escapeHtml(initial))
}

internal fun avatarColor(userId: String): String {
    val colors = listOf(
        "#e74c3c", "#3498db", "#2ecc71", "#9b59b6", "#1abc9c",
        "#e67e22", "#f39c12", "#2980b9", "#27ae60", "#8e44ad",
        "#16a085", "#d35400", "#c0392b", "#7f8c8d", "#2c3e50",
    )
    val hash = userId.fold(0) { acc, c -> acc * 31 + c.code }
    return colors[((hash % colors.size) + colors.size) % colors.size]
}

internal fun barColor(pct: Int): String = when {
    pct < 30 -> "#e74c3c"
    pct < 60 -> "#f39c12"
    pct < 80 -> "#27ae60"
    else -> "#1e8449"
}

internal fun escapeHtml(text: String): String {
    return text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
}
