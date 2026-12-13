package com.reelcut.app.model

/** Where the video is going: sets its shape, ideal length and how hard to cut. */
data class Platform(
    val id: String,
    val name: String,
    val spec: String,
    val aspect: Aspect,
    /** Ideal length in seconds, 0 = keep full length. */
    val targetSec: Int,
    val cutStrength: Float,
)

object Platforms {
    val all = listOf(
        Platform("reels", "Reels", "Instagram Reels · 9:16 · aim for 30–60 s, hook in the first 2 s", Aspect.VERTICAL, 58, 0.6f),
        Platform("tiktok", "TikTok", "TikTok · 9:16 · fast pace, 30–90 s", Aspect.VERTICAL, 45, 0.75f),
        Platform("shorts", "Shorts", "YouTube Shorts · 9:16 · up to 3 min, loops well", Aspect.VERTICAL, 55, 0.6f),
        Platform("youtube", "YouTube", "YouTube · 16:9 · full length, light cuts only", Aspect.WIDE, 0, 0.3f),
        Platform("feed", "IG Feed", "Instagram Feed · 4:5 · 15–60 s", Aspect.PORTRAIT, 50, 0.55f),
        Platform("square", "Square", "LinkedIn, X, Facebook · 1:1 · 30–90 s", Aspect.SQUARE, 60, 0.5f),
    )

    fun byId(id: String) = all.firstOrNull { it.id == id } ?: all.first()
}

/**
 * A ready-made edit in the style of a popular Reels/TikTok trend. Applying one
 * re-cuts the footage into shots (each shot from a different video, in turn)
 * and sets the look, transitions and music; everything stays editable.
 */
data class Template(
    val id: String,
    val name: String,
    val blurb: String,
    /** Shot lengths in seconds, repeated in order. */
    val shots: List<Float>,
    /** Playback speed per shot, repeated in order (speed ramps). */
    val speeds: List<Float> = listOf(1f),
    /** Zoom per shot, repeated in order (punch-ins). */
    val zooms: List<Float> = listOf(1f),
    /** An opening shot that's longer or slower than the rest, in seconds (0 = none). */
    val introSec: Float = 0f,
    val introSpeed: Float = 1f,
    /** Total length in seconds (0 = the platform's). */
    val targetSec: Int,
    val transition: Transition,
    val transitionMs: Int,
    val grade: Grade,
    val letterbox: Boolean = false,
    val captionStyle: CaptionStyle,
    val beatSync: Boolean,
    /** Keeps what's said (talking videos): trims to length instead of building a montage. */
    val keepSpeech: Boolean = false,
    /** Free-library search for a matching song. */
    val musicQuery: String,
) {
    /** Shot lengths for the card's rhythm preview. */
    val rhythm: List<Int> get() = (if (introSec > 0) listOf(introSec) else emptyList<Float>())
        .plus(List(8) { shots[it % shots.size] }).map { (it * 10).toInt().coerceAtLeast(1) }
}

object Templates {
    val all = listOf(
        Template("montage", "Beat Montage", "Quick cuts on every beat, white flashes, punchy colour",
            shots = listOf(0.8f, 0.6f, 0.6f, 1.0f), targetSec = 20, transition = Transition.FLASH, transitionMs = 140,
            grade = Grade.PUNCHY, captionStyle = CaptionStyle.POP, beatSync = true, musicQuery = "upbeat pop"),
        Template("velocity", "Velocity", "Speed ramps: slow-mo into fast, zoom punches",
            shots = listOf(1.4f, 1.0f, 1.8f), speeds = listOf(0.6f, 2.0f, 1.0f), targetSec = 18,
            transition = Transition.ZOOM, transitionMs = 260, grade = Grade.PUNCHY, captionStyle = CaptionStyle.POP,
            beatSync = true, musicQuery = "phonk"),
        Template("cinematic", "Cinematic", "Letterbox bars, slow motion, film colour, soft fades",
            shots = listOf(3.5f, 4.0f, 3.0f), speeds = listOf(0.8f), targetSec = 30, transition = Transition.DIP, transitionMs = 450,
            grade = Grade.CINE, letterbox = true, captionStyle = CaptionStyle.MINIMAL, beatSync = false, musicQuery = "cinematic ambient"),
        Template("dump", "Photo Dump", "A flash of every moment, faded film look",
            shots = listOf(0.45f), targetSec = 12, transition = Transition.FLASH, transitionMs = 90, grade = Grade.FILM,
            captionStyle = CaptionStyle.MINIMAL, beatSync = true, musicQuery = "indie pop"),
        Template("storytime", "Storytime", "Talking video: keeps what you say, punch-in zooms, big captions",
            shots = listOf(4f), zooms = listOf(1f, 1.15f), targetSec = 0, transition = Transition.NONE, transitionMs = 0,
            grade = Grade.NONE, captionStyle = CaptionStyle.POP, beatSync = false, keepSpeech = true, musicQuery = "lofi chill"),
        Template("dayinlife", "Day in the Life", "Easy pace, zoom-in transitions, warm colour",
            shots = listOf(1.8f, 2.4f, 2.0f), targetSec = 30, transition = Transition.ZOOM, transitionMs = 220, grade = Grade.WARM,
            captionStyle = CaptionStyle.MINIMAL, beatSync = false, musicQuery = "acoustic happy"),
        Template("mono", "Black & White", "Moody monochrome with slow fades",
            shots = listOf(2.5f, 3.0f), speeds = listOf(0.9f), targetSec = 25, transition = Transition.DIP, transitionMs = 380,
            grade = Grade.BW, captionStyle = CaptionStyle.MINIMAL, beatSync = false, musicQuery = "piano"),
        Template("drop", "Beat-Drop Reveal", "A slow build, then rapid flash cuts on the drop",
            shots = listOf(0.5f), introSec = 4f, introSpeed = 0.7f, targetSec = 16, transition = Transition.FLASH, transitionMs = 110,
            grade = Grade.PUNCHY, captionStyle = CaptionStyle.POP, beatSync = true, musicQuery = "edm drop"),
    )

    fun byId(id: String?) = all.firstOrNull { it.id == id }
}
