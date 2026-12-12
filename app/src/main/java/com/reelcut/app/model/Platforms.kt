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
 * A ready-made edit style. Applying one sets pacing, look and music; everything
 * stays editable afterwards.
 */
data class Template(
    val id: String,
    val name: String,
    val blurb: String,
    /** Shown as bars on the card: relative shot lengths. */
    val rhythm: List<Int>,
    /** Longest shot in seconds before the template cuts it (0 = don't chop). */
    val maxShotSec: Float,
    /** Target length in seconds (0 = platform's). */
    val targetSec: Int,
    val cutStrength: Float,
    val beatSync: Boolean,
    val captionStyle: CaptionStyle,
    val transition: Transition,
    val punchIn: Boolean,
    /** Free-library search used to suggest a matching song. */
    val musicQuery: String,
)

object Templates {
    val all = listOf(
        Template("burst", "Fast bursts", "Half-second cuts on every beat", listOf(3, 2, 3, 2, 2, 3, 2, 3, 2, 2), 0.9f, 24, 0.9f, true, CaptionStyle.POP, Transition.NONE, false, "energetic electronic"),
        Template("mellow", "Slow & mellow", "Long takes, soft dips between shots", listOf(30, 26, 34), 0f, 45, 0.3f, false, CaptionStyle.MINIMAL, Transition.DIP, false, "lofi chill"),
        Template("punch", "Punch-in talk", "Zoom cuts that keep a talking video moving", listOf(10, 6, 12, 6, 10, 8), 6f, 50, 0.7f, false, CaptionStyle.BOLD_BOX, Transition.NONE, true, "upbeat background"),
        Template("countdown", "Top 3 countdown", "Numbered sections with a beat under them", listOf(8, 16, 16, 16), 0f, 40, 0.6f, true, CaptionStyle.OUTLINE, Transition.NONE, false, "hip hop beat"),
        Template("drop", "Beat-drop reveal", "Slow build, then quick cuts on the drop", listOf(24, 3, 3, 3, 3, 3, 3), 1.2f, 22, 0.85f, true, CaptionStyle.POP, Transition.NONE, false, "edm drop"),
        Template("vlog", "Day-in-the-life", "Easy pace with dips between moments", listOf(9, 7, 11, 8, 10, 9, 8), 4f, 55, 0.5f, false, CaptionStyle.MINIMAL, Transition.DIP, false, "acoustic happy"),
    )

    fun byId(id: String?) = all.firstOrNull { it.id == id }
}
