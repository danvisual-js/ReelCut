package com.reelcut.app

import android.net.Uri

/** One video the user picked. Sizes are as displayed (rotation already applied). */
data class Clip(
    val uri: Uri,
    val name: String,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val sizeBytes: Long,
)

/** A half-open time range [startMs, endMs). */
data class Range(val startMs: Long, val endMs: Long) {
    val lengthMs get() = endMs - startMs
}

enum class CutMode(val label: String, val hint: String) {
    OFF("Off", "Keep everything"),
    DEAD("Dead moments", "Cut stretches that are quiet and still"),
    SILENCE("All pauses", "Cut every quiet stretch, best for talking videos"),
}

enum class OutputFormat(val label: String, val width: Int, val height: Int) {
    VERTICAL("9:16 Reels/TikTok", 1080, 1920),
    SQUARE("1:1 Feed", 1080, 1080),
    PORTRAIT("4:5 Feed", 1080, 1350),
    WIDE("16:9 YouTube", 1920, 1080),
    ORIGINAL("Original", 0, 0),
}

enum class CaptionStyle(val label: String) {
    BOLD_BOX("Bold box"),
    OUTLINE("Outline"),
    HIGHLIGHT("Yellow pop"),
}

data class Settings(
    val cutMode: CutMode = CutMode.SILENCE,
    /** 0 = cut only obvious silence, 1 = cut aggressively. */
    val cutStrength: Float = 0.5f,
    val format: OutputFormat = OutputFormat.VERTICAL,
    val captions: Boolean = true,
    val captionStyle: CaptionStyle = CaptionStyle.BOLD_BOX,
    val captionLanguage: String = "auto",
    val titleText: String = "",
    val titleSeconds: Float = 2.5f,
    val musicUri: Uri? = null,
    val musicName: String = "",
    val musicVolume: Float = 0.25f,
    val originalVolume: Float = 1.0f,
)

data class Caption(val startMs: Long, val endMs: Long, val text: String)

/** What the app is doing right now; drives which screen is shown. */
sealed interface Stage {
    data object Editing : Stage
    data class Working(val step: String, val progress: Float?, val detail: String = "") : Stage
    data class ReviewCaptions(val captions: List<Caption>) : Stage
    data class Done(val outputPath: String, val summary: String, val savedUri: Uri?) : Stage
    data class Failed(val message: String) : Stage
}
