package com.reelcut.app.media

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.reelcut.app.model.Piece
import com.reelcut.app.model.Plan
import com.reelcut.app.model.Project
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * The live preview. It plays the timeline's pieces back to back on ExoPlayer
 * (the same player most Android video apps use), with the song on a second
 * player kept in sync. Captions, the title and transitions are drawn on top
 * by the editor, so nothing has to be rendered before you can watch.
 */
@UnstableApi
class PreviewEngine(context: Context) {
    val video: ExoPlayer = ExoPlayer.Builder(context).build().apply {
        repeatMode = Player.REPEAT_MODE_ALL
    }
    private val music: ExoPlayer = ExoPlayer.Builder(context).build()

    private var pieces: List<Piece> = emptyList()
    private var signature: List<String> = emptyList()
    private var musicUri: String? = null
    private var project: Project? = null
    private var envelope: MusicEnvelope? = null

    var onError: ((String) -> Unit)? = null
    var onVideoSize: ((VideoSize) -> Unit)? = null
    var onPlayingChanged: ((Boolean) -> Unit)? = null

    init {
        video.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { applyPieceSettings() }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                onPlayingChanged?.invoke(isPlaying)
                syncMusic(force = true)
            }
            override fun onPlayerError(error: PlaybackException) { onError?.invoke(describe(error)) }
            override fun onVideoSizeChanged(videoSize: VideoSize) { onVideoSize?.invoke(videoSize) }
        })
        music.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { onError?.invoke("Music: " + describe(error)) }
        })
    }

    val isPlaying get() = video.isPlaying
    val currentPiece: Piece? get() = pieces.getOrNull(video.currentMediaItemIndex)

    /** Where the playhead is on the output timeline. */
    val outPositionMs: Long
        get() {
            val p = currentPiece ?: return 0
            return p.outStartMs + (video.currentPosition / p.speed).roundToLong()
        }

    /** Loads a new edit, keeping the playhead where it was. Unchanged pieces aren't reloaded. */
    fun load(project: Project, plan: Plan, keepOutMs: Long) {
        this.project = project
        envelope = MusicEnvelope.build(project, plan)
        val sig = plan.pieces.map { "${project.asset(it.assetId)?.uri}|${it.srcStartMs}|${it.srcEndMs}" }
        val newPieces = plan.pieces
        if (sig != signature) {
            signature = sig
            pieces = newPieces
            if (newPieces.isEmpty()) { video.clearMediaItems(); music.stop(); return }
            val items = newPieces.mapIndexed { i, p ->
                MediaItem.Builder()
                    .setMediaId(i.toString())
                    .setUri(Uri.parse(project.asset(p.assetId)!!.uri))
                    .setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder().setStartPositionMs(p.srcStartMs).setEndPositionMs(p.srcEndMs).build()
                    )
                    .build()
            }
            val (index, offset) = locate(keepOutMs)
            video.setMediaItems(items, index, offset)
            video.prepare()
        } else {
            pieces = newPieces
        }
        applyPieceSettings()

        val m = project.music
        if (m?.uri != musicUri) {
            musicUri = m?.uri
            if (m == null) music.clearMediaItems() else {
                music.setMediaItem(MediaItem.fromUri(Uri.parse(m.uri)))
                music.repeatMode = Player.REPEAT_MODE_ONE
                music.prepare()
            }
        }
        syncMusic(force = true)
    }

    fun play() { if (pieces.isNotEmpty()) { if (video.playbackState == Player.STATE_ENDED) seekOut(0); video.play() } }
    fun pause() { video.pause(); music.pause() }

    /** While scrubbing, jump to nearby keyframes so big phone videos keep up; exact when you let go. */
    fun setScrubbing(on: Boolean) {
        video.setSeekParameters(if (on) androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC else androidx.media3.exoplayer.SeekParameters.DEFAULT)
    }

    fun seekOut(outMs: Long) {
        if (pieces.isEmpty()) return
        val (index, offset) = locate(outMs)
        video.seekTo(index, offset)
        syncMusic(force = true, outMs = outMs)
    }

    /** Called ~20 times a second: music volume follows speech and fades; music stays in sync. */
    fun tick() {
        val env = envelope ?: return
        val out = outPositionMs
        music.volume = env.gainAt(out)
        syncMusic(force = false, outMs = out)
    }

    private fun syncMusic(force: Boolean, outMs: Long = outPositionMs) {
        val p = project ?: return
        val m = p.music ?: return
        if (m.durationMs <= 0 || music.mediaItemCount == 0) return
        val want = (p.songStartMs + outMs) % m.durationMs
        if (video.playWhenReady) {
            if (force || abs(music.currentPosition - want) > 250) music.seekTo(want)
            if (!music.playWhenReady) music.play()
        } else {
            if (music.playWhenReady) music.pause()
            if (force) music.seekTo(want)
        }
    }

    private fun applyPieceSettings() {
        val p = currentPiece ?: return
        val voice = (project?.voiceVolume ?: 1f) * p.volume
        video.volume = voice.coerceIn(0f, 1f)
        if (video.playbackParameters.speed != p.speed) video.playbackParameters = PlaybackParameters(p.speed)
    }

    private fun locate(outMs: Long): Pair<Int, Long> {
        if (pieces.isEmpty()) return 0 to 0L
        val i = pieces.indexOfFirst { outMs < it.outEndMs }.let { if (it < 0) pieces.size - 1 else it }
        val p = pieces[i]
        return i to ((outMs - p.outStartMs).coerceAtLeast(0) * p.speed).roundToLong()
    }

    fun release() {
        video.release()
        music.release()
    }

    private fun describe(e: PlaybackException): String {
        val cause = generateSequence(e.cause) { it.cause }.lastOrNull()
        return "${e.errorCodeName}" + (cause?.let { ": ${it.javaClass.simpleName} ${it.message ?: ""}" } ?: "")
    }
}
