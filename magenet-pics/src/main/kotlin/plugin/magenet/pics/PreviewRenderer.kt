package plugin.magenet.pics

internal fun renderPreviewHtml(template: String, preview: MagnetPreview): String {
    val imageIdRegex = Regex("^/api/images/([0-9a-fA-F]{32})$")
    val validScreenshots = preview.screenshots.mapNotNull { screenshot ->
        imageIdRegex.matchEntire(screenshot.proxyUrl)?.groupValues?.get(1)?.lowercase()
    }

    val gallery = if (validScreenshots.isEmpty()) {
        statePanel("NO FRAMES", "还没有可展示的预览", "上游返回了条目，但没有有效的代理图片。")
    } else {
        validScreenshots.mapIndexed { index, imageId -> frameHtml(index, imageId) }.joinToString("\n")
    }

    return fillTemplate(
        template,
        mapOf(
            "PAGE_TITLE" to htmlEscape(preview.title.ifBlank { "Magnet 图片预览" }),
            "PAGE_CLASS" to "",
            "EYEBROW" to "MAGNET CONTACT SHEET",
            "TITLE" to htmlEscape(preview.title.ifBlank { "未命名条目" }),
            "SIZE" to htmlEscape(preview.size.ifBlank { "大小未知" }),
            "HASH" to htmlEscape(preview.hash),
            "COUNT" to validScreenshots.size.toString().padStart(2, '0'),
            "GALLERY" to gallery,
        ),
    )
}

internal fun renderErrorHtml(
    template: String,
    eyebrow: String,
    title: String,
    detail: String,
): String = fillTemplate(
    template,
    mapOf(
        "PAGE_TITLE" to htmlEscape(title),
        "PAGE_CLASS" to "is-error",
        "EYEBROW" to htmlEscape(eyebrow),
        "TITLE" to htmlEscape(title),
        "SIZE" to "暂无数据",
        "HASH" to "—",
        "COUNT" to "00",
        "GALLERY" to statePanel(eyebrow, title, detail),
    ),
)

internal fun htmlEscape(value: String): String = value
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")
    .replace("'", "&#39;")

private fun fillTemplate(template: String, values: Map<String, String>): String =
    values.entries.fold(template) { html, (key, value) -> html.replace("@@$key@@", value) }

private fun frameHtml(index: Int, imageId: String): String {
    val frameNumber = (index + 1).toString().padStart(2, '0')
    return """
        <article class="frame" data-frame>
          <div class="frame-media">
            <img src="../images/$imageId" alt="预览图片 ${index + 1}" loading="lazy" decoding="async">
            <div class="load-error" role="status">图片加载失败</div>
          </div>
          <button class="reveal" type="button" data-reveal aria-pressed="false" aria-label="显示第 ${index + 1} 张原图">
            <svg class="icon icon-eye" aria-hidden="true"><use href="#icon-eye"></use></svg>
            <svg class="icon icon-eye-off" aria-hidden="true"><use href="#icon-eye-off"></use></svg>
          </button>
          <div class="frame-caption"><span>FRAME $frameNumber</span><span>HIDDEN</span></div>
        </article>
    """.trimIndent()
}

private fun statePanel(code: String, title: String, detail: String): String = """
    <section class="state-panel" role="status">
      <span class="state-code">${htmlEscape(code)}</span>
      <h2>${htmlEscape(title)}</h2>
      <p>${htmlEscape(detail)}</p>
    </section>
""".trimIndent()
