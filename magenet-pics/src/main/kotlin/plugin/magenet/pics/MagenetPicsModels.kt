package plugin.magenet.pics

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.annotation.JsonProperty

internal data class ServiceSettings(
    val externalUrl: String,
)

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class MagnetPreview(
    @field:JsonProperty("hash") val hash: String = "",
    @field:JsonProperty("magnet") val magnet: String = "",
    @field:JsonProperty("title") val title: String = "",
    @field:JsonProperty("size") val size: String = "",
    @field:JsonProperty("screenshots") val screenshots: List<MagnetScreenshot> = emptyList(),
)

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class MagnetScreenshot(
    @field:JsonProperty("time") val time: Double = 0.0,
    @field:JsonProperty("url") val url: String = "",
    @field:JsonProperty("proxyUrl") val proxyUrl: String = "",
)

internal sealed interface PreviewFetchResult {
    data class Success(val preview: MagnetPreview) : PreviewFetchResult
    data object NotFound : PreviewFetchResult
    data class Failure(val detail: String) : PreviewFetchResult
}
