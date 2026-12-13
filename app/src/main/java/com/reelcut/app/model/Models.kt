package com.reelcut.app.model

import kotlinx.serialization.Serializable
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString().take(12)

/** Where a video came from. */
@Serializable
enum class Origin { PHONE, DRIVE, LINK, CLOUD_APP }

/** A source video available to the project. Times are in the source's own clock. */
@Serializable
data class Asset(
    val id: String = newId(),
    val name: String,
    val origin: Origin,
    /** Playable local uri (file:// or content://) once ready; empty while downloading. */
    val uri: String = "",
    /** Where it was fetched from (Drive file id, link, content uri) so a failed download can retry. */
    val remote: String = "",
    val driveAccount: String = "",
    val durationMs: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val sizeBytes: Long = 0,
    val hasAudio: Boolean = true,
) {
    val ready get() = uri.isNotEmpty() && durationMs > 0
}

/** One clip on the timeline: a trimmed, optionally sped-up window of an asset. */
@Serializable
data class ClipItem(
    val id: String = newId(),
    val assetId: String,
    val trimStartMs: Long = 0,
    /** Exclusive end in source time; 0 means "to the end of the asset". */
    val trimEndMs: Long = 0,
    val speed: Float = 1f,
    /** 0..1, applied on top of the project's voice volume. */
    val volume: Float = 1f,
    /** Extra cuts the AI or a template made, in source time. */
    val extraCuts: List<Span> = emptyList(),
    /** Slight zoom used by the punch-in template. */
    val zoom: Float = 1f,
    /** Marks a duplicate the "hook first" suggestion inserted, so it can be undone. */
    val isHook: Boolean = false,
    /** Transition into this clip; null uses the project's default. */
    val transitionIn: Transition? = null,
    /** Fit shows the whole frame (with bars); Fill crops to the output shape. */
    val fit: Boolean = false,
    /** Where the frame sits when cropped or zoomed, -1..1 on each axis. */
    val panX: Float = 0f,
    val panY: Float = 0f,
)

@Serializable
data class Span(val startMs: Long, val endMs: Long) {
    val lengthMs get() = endMs - startMs
}

@Serializable
enum class CutMode(val label: String) { OFF("Off"), DEAD("Dead moments"), PAUSES("All pauses") }

@Serializable
enum class CaptionStyle(val label: String) { BOLD_BOX("Bold box"), OUTLINE("Outline"), POP("Yellow pop"), MINIMAL("Minimal") }

@Serializable
enum class Aspect(val label: String, val w: Int, val h: Int) {
    VERTICAL("9:16", 1080, 1920),
    PORTRAIT("4:5", 1080, 1350),
    SQUARE("1:1", 1080, 1080),
    WIDE("16:9", 1920, 1080),
}

@Serializable
enum class Transition(val label: String) { NONE("None"), DIP("Fade"), FLASH("Flash"), ZOOM("Zoom in") }

/** A colour look applied to the whole video. */
@Serializable
enum class Grade(val label: String) {
    NONE("Original"), PUNCHY("Punchy"), CINE("Cinematic"), WARM("Warm"), FILM("Faded film"), BW("Black & white"),
}

@Serializable
data class MusicChoice(
    val title: String,
    /** Local file uri or content uri. */
    val uri: String,
    val credit: String = "",
    val license: String = "",
    val durationMs: Long = 0,
    /** Beat times in ms (song clock), filled in after analysis. */
    val beatsMs: List<Long> = emptyList(),
    val bpm: Float = 0f,
    /** About four loudness points a second, 0..1, for drawing. */
    val waveform: List<Float> = emptyList(),
)

@Serializable
data class ExportSettings(
    val resolution: Int = 1080, // short side: 720, 1080, 2160
    val fps: Int = 30,
    val quality: String = "high", // std, high, max
    val hevc: Boolean = false,
    val captions: String = "burn", // burn, srt, off
)

@Serializable
data class AiState(
    val trimToTarget: Boolean = false,
    val hookFirst: Boolean = false,
    val title: Boolean = false,
    val beatSync: Boolean = false,
    val claudeTitle: String = "",
)

@Serializable
data class Project(
    val id: String = newId(),
    val name: String = "Untitled",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val assets: List<Asset> = emptyList(),
    val clips: List<ClipItem> = emptyList(),
    val platform: String = "reels",
    val aspectOverride: Aspect? = null,
    val cutMode: CutMode = CutMode.PAUSES,
    val cutStrength: Float = 0.5f,
    val captionsOn: Boolean = false,
    val captionStyle: CaptionStyle = CaptionStyle.BOLD_BOX,
    /** Vertical position of captions, 0 = top, 1 = bottom. */
    val captionY: Float = 0.7f,
    val captionLanguage: String = "auto",
    /** Edited caption text keyed by "assetId@startMs"; empty string hides that line. */
    val captionEdits: Map<String, String> = emptyMap(),
    val titleText: String = "",
    val titleSeconds: Float = 2.5f,
    val music: MusicChoice? = null,
    val musicVolume: Float = 0.3f,
    val voiceVolume: Float = 1f,
    val songStartMs: Long = 0,
    val fadeIn: Boolean = true,
    val fadeOut: Boolean = true,
    val duck: Boolean = true,
    val templateId: String? = null,
    /** The clips as they were before a template re-cut them, so it can be removed. */
    val templateBase: List<ClipItem>? = null,
    /** Default transition between clips. */
    val transition: Transition = Transition.NONE,
    val transitionMs: Int = 300,
    val grade: Grade = Grade.NONE,
    /** Cinematic black bars top and bottom. */
    val letterbox: Boolean = false,
    val ai: AiState = AiState(),
    val export: ExportSettings = ExportSettings(),
) {
    fun asset(id: String) = assets.firstOrNull { it.id == id }
    val platformPreset get() = Platforms.byId(platform)
    val aspect get() = aspectOverride ?: platformPreset.aspect
}

/** Speech recognised in an asset, in source time. */
@Serializable
data class Words(val startMs: Long, val endMs: Long, val text: String)

/** Everything measured about an asset once, so edits never need re-analysis. */
@Serializable
data class Analysis(
    /** Loudness per 100 ms window, dBFS rounded (-100..0). Empty if the video has no audio. */
    val loudness: List<Int> = emptyList(),
    /** Picture change per second, 0..255. */
    val motion: List<Float> = emptyList(),
    /** Null until transcribed. */
    val words: List<Words>? = null,
    val transcribeLanguage: String = "",
    /** Source ranges already transcribed, so only new parts of an edit are processed. */
    val transcribed: List<Span> = emptyList(),
)
