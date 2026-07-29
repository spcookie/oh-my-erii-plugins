package omep.image.host

enum class ThumbnailQuality(val maxWidth: Int, val maxHeight: Int, val outputQuality: Float) {
    EXTREME(512, 512, 0.5f),
    BALANCED(1024, 1024, 0.75f);

    fun dirName(): String = name.lowercase()
}
