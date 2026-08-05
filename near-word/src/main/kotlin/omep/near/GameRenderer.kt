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
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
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
            get("/near-assets/lucide.min.js") {
                call.respondText(loadTemplate("lucide.min.js"), ContentType.Application.JavaScript)
            }
        }
        serverReady = true
    }
}

internal suspend fun renderAndSendGameCard(meta: Meta, game: GameState, won: Boolean) {
    val template = loadTemplate("near-game-card.html")
    val avatarTemplate = loadTemplate("near-avatar.html")

    val targetSection = if (won) {
        """
        <div><span class="target-revealed">${escapeHtml(game.targetWord)}</span></div>
        <div class="win-star">
            <i data-lucide="circle-check" aria-hidden="true"></i>
            <div class="win-msg">恭喜猜中</div>
        </div>
        """.trimIndent()
    } else {
        """<span class="target-placeholder">？</span>"""
    }

    val hintSection = if (game.releasedHintIndices.isNotEmpty()) {
        val hintTemplate = loadTemplate("near-hint-row.html")
        val hints = game.releasedHintIndices.filter { it in game.hints.indices }.sorted().joinToString("\n") { idx ->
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
    val guesses = displayGuessRecords(game.guessRecords)

    val guessRows = if (guesses.isEmpty()) {
        """<tr><td class="empty-state" colspan="5">第一位玩家，来试试你的直觉</td></tr>"""
    } else {
        guesses.take(10).mapIndexed { index, record ->
            val pct = (record.similarity * 100).toInt()
            guessTemplate
                .replace("{{RANK}}", (index + 1).toString())
                .replace("{{AVATAR}}", buildAvatarHtml(avatarTemplate, record.userId, record.nick))
                .replace("{{WORD}}", escapeHtml(record.guessWord))
                .replace("{{PCT}}", pct.toString())
                .replace("{{BAR_COLOR}}", barColor(pct))
        }.joinToString("\n")
    }

    val html = template
        .replace("{{GAME_TITLE}}", escapeHtml(game.title))
        .replace("{{TARGET_SECTION}}", targetSection)
        .replace("{{HINT_SECTION}}", hintSection)
        .replace("{{GUESS_ROWS}}", guessRows)
        .replace("{{GUESS_COUNT}}", game.guessRecords.size.toString())

    val fallback = buildString {
        appendLine(if (won) "猜词游戏 · ${game.title} · 猜中啦！答案：${game.targetWord}" else "猜词游戏进行中 · ${game.title} · 答案：？")
        game.releasedHintIndices.filter { it in game.hints.indices }.sorted().forEachIndexed { index, hintIndex ->
            appendLine("提示 ${index + 1}：${game.hints[hintIndex]}")
        }
        append("已有 ${game.guessRecords.size} 次猜测")
    }
    renderAndSend(meta, html, width = 600, fallback = fallback)
}

internal suspend fun renderAndSendRankCard(meta: Meta, rankings: GroupRankings) {
    val template = loadTemplate("near-rank-card.html")
    val rowTemplate = loadTemplate("near-rank-row.html")
    val avatarTemplate = loadTemplate("near-avatar.html")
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
            .replace("{{AVATAR}}", buildAvatarHtml(avatarTemplate, entry.userId, entry.nick))
            .replace("{{NICK}}", escapeHtml(entry.nick))
            .replace("{{WINS}}", entry.wins.toString())
    }.joinToString("\n")

    val html = template
        .replace("{{RANK_ROWS}}", rows)
        .replace("{{TOTAL_COUNT}}", rankings.entries.size.toString())

    val fallback = buildString {
        appendLine("猜词排行榜")
        rankings.entries.take(10).forEachIndexed { index, entry ->
            appendLine("${index + 1}. ${entry.nick} · ${entry.wins} 胜")
        }
    }.trimEnd()
    renderAndSend(meta, html, width = 500, fallback = fallback)
}

/**
 * Each player contributes their closest guess and their most recent guess.
 * If both refer to the same record, it is rendered only once.
 */
internal fun displayGuessRecords(records: List<GuessRecord>): List<GuessRecord> = records
    .groupBy { it.userId }
    .values
    .flatMap { playerRecords ->
        val highest = playerRecords.maxBy { it.similarity }
        val latest = playerRecords.last()
        listOf(highest) + listOfNotNull(latest.takeIf { it !== highest })
    }
    .sortedByDescending { it.similarity }

private suspend fun renderAndSend(meta: Meta, html: String, width: Int, fallback: String) {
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
                width = width,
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
        meta.sendMessage(buildMessage { text(fallback) })
    }
}

private fun buildAvatarHtml(template: String, userId: String, nick: String): String {
    val bgColor = avatarColor(userId)
    val initial = nick.firstOrNull()?.toString() ?: "?"
    return template
        .replace("{{USER_ID}}", URLEncoder.encode(userId, StandardCharsets.UTF_8))
        .replace("{{BG_COLOR}}", bgColor)
        .replace("{{INITIAL}}", escapeHtml(initial))
}

internal fun avatarColor(userId: String): String {
    return "#171717"
}

internal fun barColor(pct: Int): String = when {
    pct < 30 -> "#ee0000"
    pct < 60 -> "#f5a623"
    pct < 80 -> "#0070f3"
    else -> "#171717"
}

internal fun escapeHtml(text: String): String {
    return text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")
}
