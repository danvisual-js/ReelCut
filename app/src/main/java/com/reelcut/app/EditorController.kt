package com.reelcut.app

import android.view.SurfaceView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.CompositionPlayer
import com.reelcut.app.ai.Claude
import com.reelcut.app.ai.ClaudeAdvice
import com.reelcut.app.ai.Suggestions
import com.reelcut.app.media.CompositionFactory
import com.reelcut.app.model.Plan
import com.reelcut.app.model.Project
import com.reelcut.app.model.Templates
import com.reelcut.app.model.Timeline
import com.reelcut.app.work.Jobs
import com.reelcut.app.work.MusicJob
import com.reelcut.app.work.TranscribeJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Selection {
    data object None : Selection
    data class Clip(val index: Int) : Selection
    data object Music : Selection
}

enum class Tool(val title: String) {
    PLATFORM("Made for"), TEMPLATES("Templates"), AI("AI suggestions"), CAPTIONS("Captions"), TEXT("Text"),
    AUDIO("Audio"), CUTS("Auto-cut"), FORMAT("Format"), CLIP("Clip"), MUSIC_EDIT("Music"),
}

/**
 * State and actions for one open project: the live preview player, undo
 * history, selection and every edit. Edits go through the shared repo, so
 * background analysis results flow straight into the preview.
 */
@UnstableApi
@OptIn(FlowPreview::class)
class EditorController(private val app: App, val projectId: String, private val scope: CoroutineScope) {
    private val repo = app.repo

    val project: StateFlow<Project?> = repo.projects.map { it[projectId] }
        .stateIn(scope, SharingStarted.Eagerly, repo.get(projectId))

    val plan: StateFlow<Plan?> = combine(project.filterNotNull(), repo.analyses) { p, a -> Timeline.plan(p, a) }
        .flowOn(Dispatchers.Default)
        .stateIn(scope, SharingStarted.Eagerly, null)

    var selection by mutableStateOf<Selection>(Selection.None)
    var tool by mutableStateOf<Tool?>(Tool.AI)
    var busyText by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)

    private val undoStack = ArrayDeque<Project>()
    private val redoStack = ArrayDeque<Project>()
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    // ---- Preview ---------------------------------------------------------

    val player: CompositionPlayer = CompositionPlayer.Builder(app).build().apply {
        repeatMode = Player.REPEAT_MODE_ALL
        addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlayerError(e: PlaybackException) { previewError = "Preview problem: ${e.errorCodeName}" }
        })
    }
    var playing by mutableStateOf(false)
        private set
    var previewError by mutableStateOf<String?>(null)
    val position = MutableStateFlow(0L)
    private var ticker: Job? = null
    private var surface: SurfaceView? = null

    init {
        repo.warm(project.value?.assets?.map { it.id }.orEmpty())
        scope.launch {
            plan.filterNotNull().map { it to project.value }.distinctUntilChanged().debounce(250).collect { (pl, p) ->
                if (p != null) rebuildPreview(p, pl)
            }
        }
        ticker = scope.launch {
            while (true) {
                if (playing) position.value = player.currentPosition
                delay(33)
            }
        }
        project.value?.music?.let { m -> if (m.beatsMs.isEmpty() && m.uri.isNotEmpty()) Jobs.enqueue(app, MusicJob(projectId)) }
    }

    private fun rebuildPreview(p: Project, pl: Plan) {
        if (pl.pieces.isEmpty()) { player.stop(); return }
        try {
            val out = CompositionFactory.build(p, pl, shortSide = 720)
            val at = position.value.coerceIn(0, (pl.durationMs - 1).coerceAtLeast(0))
            val wasPlaying = player.playWhenReady
            player.setComposition(out.composition, at)
            player.prepare()
            player.playWhenReady = wasPlaying
            previewError = null
        } catch (e: Throwable) {
            previewError = e.message
        }
    }

    fun attach(view: SurfaceView) {
        if (surface === view) return
        surface = view
        player.setVideoSurfaceView(view)
    }

    fun detach(view: SurfaceView) {
        if (surface === view) { player.clearVideoSurfaceView(view); surface = null }
    }

    fun togglePlay() {
        if (player.playWhenReady) player.pause() else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }

    fun pause() { if (player.playWhenReady) player.pause() }

    private var lastSeekAt = 0L
    private var pendingSeek: Job? = null

    /** Seeks the preview; rapid scrubbing is thinned out so the decoder keeps up. */
    fun seek(ms: Long) {
        val d = plan.value?.durationMs ?: 0
        val t = ms.coerceIn(0, (d - 1).coerceAtLeast(0))
        position.value = t
        val now = System.currentTimeMillis()
        pendingSeek?.cancel()
        if (now - lastSeekAt > 90) {
            lastSeekAt = now
            player.seekTo(t)
        } else {
            pendingSeek = scope.launch { delay(100); lastSeekAt = System.currentTimeMillis(); player.seekTo(position.value) }
        }
    }

    fun release() {
        ticker?.cancel()
        runCatching { player.release() }
    }

    // ---- Editing -----------------------------------------------------------

    private var lastEditAt = 0L

    /** Applies a change, remembering the previous state for undo. Rapid changes (a slider drag) undo as one. */
    fun edit(change: (Project) -> Project) {
        val before = project.value ?: return
        val after = repo.update(projectId) { change(it) } ?: return
        if (after != before) {
            val now = System.currentTimeMillis()
            val coalesce = now - lastEditAt < 700 && undoStack.isNotEmpty()
            lastEditAt = now
            if (!coalesce) undoStack.addLast(before)
            if (undoStack.size > 60) undoStack.removeFirst()
            redoStack.clear()
            canUndo = true; canRedo = false
        }
    }

    fun undo() {
        val prev = undoStack.removeLastOrNull() ?: return
        project.value?.let { redoStack.addLast(it) }
        repo.update(projectId) { prev }
        canUndo = undoStack.isNotEmpty(); canRedo = true
        selection = Selection.None
    }

    fun redo() {
        val next = redoStack.removeLastOrNull() ?: return
        project.value?.let { undoStack.addLast(it) }
        repo.update(projectId) { next }
        canUndo = true; canRedo = redoStack.isNotEmpty()
        selection = Selection.None
    }

    fun selectClip(i: Int) { selection = Selection.Clip(i); tool = Tool.CLIP; pause() }
    fun selectMusic() { selection = Selection.Music; tool = Tool.MUSIC_EDIT; pause() }
    fun deselect() { selection = Selection.None; if (tool == Tool.CLIP || tool == Tool.MUSIC_EDIT) tool = null }

    // ---- Clip actions --------------------------------------------------------

    private fun clipIndex() = (selection as? Selection.Clip)?.index

    fun splitAtPlayhead() {
        val pl = plan.value ?: return
        val (index, srcMs) = Timeline.locate(pl, position.value) ?: return
        edit { p ->
            val c = p.clips.getOrNull(index) ?: return@edit p
            val asset = p.asset(c.assetId) ?: return@edit p
            val end = if (c.trimEndMs > 0) c.trimEndMs else asset.durationMs
            if (srcMs - c.trimStartMs < 200 || end - srcMs < 200) return@edit p
            val first = c.copy(trimEndMs = srcMs)
            val second = c.copy(id = com.reelcut.app.model.newId(), trimStartMs = srcMs, isHook = false)
            p.copy(clips = p.clips.toMutableList().apply { set(index, first); add(index + 1, second) })
        }
        selection = Selection.Clip(index + 1)
    }

    fun trim(index: Int, startMs: Long? = null, endMs: Long? = null) = edit { p ->
        val c = p.clips.getOrNull(index) ?: return@edit p
        val asset = p.asset(c.assetId) ?: return@edit p
        val curEnd = if (c.trimEndMs > 0) c.trimEndMs else asset.durationMs
        val s = (startMs ?: c.trimStartMs).coerceIn(0, curEnd - 300)
        val e = (endMs ?: curEnd).coerceIn(s + 300, asset.durationMs)
        p.copy(clips = p.clips.toMutableList().apply { set(index, c.copy(trimStartMs = s, trimEndMs = if (e >= asset.durationMs) 0 else e)) })
    }

    fun setSpeed(speed: Float) = clipIndex()?.let { i -> edit { p -> p.copy(clips = p.clips.mapIndexed { k, c -> if (k == i) c.copy(speed = speed) else c }) } }
    fun setClipVolume(v: Float) = clipIndex()?.let { i -> edit { p -> p.copy(clips = p.clips.mapIndexed { k, c -> if (k == i) c.copy(volume = v) else c }) } }

    fun duplicate() = clipIndex()?.let { i ->
        edit { p -> p.copy(clips = p.clips.toMutableList().apply { add(i + 1, p.clips[i].copy(id = com.reelcut.app.model.newId(), isHook = false)) }) }
        selection = Selection.Clip(i + 1)
    }

    fun move(by: Int) = clipIndex()?.let { i ->
        val to = i + by
        val count = project.value?.clips?.size ?: 0
        if (to !in 0 until count) return@let
        edit { p -> p.copy(clips = p.clips.toMutableList().apply { add(to, removeAt(i)) }) }
        selection = Selection.Clip(to)
    }

    fun deleteClip() = clipIndex()?.let { i ->
        edit { p -> p.copy(clips = p.clips.filterIndexed { k, _ -> k != i }) }
        deselect()
    }

    // ---- Project-wide actions --------------------------------------------------

    fun setPlatform(id: String) = edit { p ->
        val preset = com.reelcut.app.model.Platforms.byId(id)
        p.copy(platform = id, aspectOverride = null, cutStrength = if (p.templateId == null) preset.cutStrength else p.cutStrength)
    }

    fun setCaptionsOn(on: Boolean) {
        edit { it.copy(captionsOn = on) }
        if (on) transcribeAll()
    }

    fun setCaptionLanguage(lang: String) {
        edit { it.copy(captionLanguage = lang) }
        transcribeAll(force = true)
    }

    fun transcribeAll(force: Boolean = false) {
        val p = project.value ?: return
        for (a in p.assets) {
            if (!a.ready || !a.hasAudio) continue
            val existing = repo.analysis(a.id)
            if (!force && existing?.words != null && existing.transcribeLanguage == p.captionLanguage) continue
            if (force) repo.updateAnalysis(a.id) { it.copy(words = null) }
            Jobs.enqueue(app, TranscribeJob(projectId, a.id, a.name))
        }
    }

    fun editCaption(key: String, text: String) = edit { it.copy(captionEdits = it.captionEdits + (key to text)) }

    fun setMusic(m: com.reelcut.app.model.MusicChoice?) {
        edit { it.copy(music = m, songStartMs = 0) }
        if (m != null) Jobs.enqueue(app, MusicJob(projectId))
    }

    // ---- AI and templates ---------------------------------------------------

    private suspend fun adviceOrNull(): ClaudeAdvice? {
        val key = app.prefs.claudeKey
        val p = project.value ?: return null
        val pl = plan.value ?: return null
        if (key.isBlank() || pl.captions.isEmpty()) return null
        return try {
            busyText = "Asking Claude…"
            Claude.advise(key, pl, p.platformPreset)
        } catch (e: Throwable) {
            error = e.message
            null
        } finally {
            busyText = null
        }
    }

    fun toggleTrim() {
        val p = project.value ?: return
        if (p.ai.trimToTarget) { edit { q -> q.copy(clips = q.clips.map { it.copy(extraCuts = emptyList()) }, ai = q.ai.copy(trimToTarget = false)) }; return }
        scope.launch {
            val advice = adviceOrNull()
            val analyses = repo.analyses.value
            val next = withContext(Dispatchers.Default) { Suggestions.trimToTarget(p, analyses, p.platformPreset.targetSec, advice) }
            edit { next.copy(ai = next.ai.copy(trimToTarget = true)) }
        }
    }

    fun toggleHook() {
        val p = project.value ?: return
        if (p.ai.hookFirst) { edit { Suggestions.removeHook(it).copy(ai = it.ai.copy(hookFirst = false)) }; return }
        scope.launch {
            val advice = adviceOrNull()
            val next = withContext(Dispatchers.Default) { Suggestions.hookFirst(p, repo.analyses.value, advice) }
            if (next.clips.none { it.isHook }) error = "Couldn't find a clear hook line yet. Captions help: turn them on and wait for them to finish."
            else edit { next.copy(ai = next.ai.copy(hookFirst = true)) }
        }
    }

    fun toggleTitle() {
        val p = project.value ?: return
        if (p.ai.title) { edit { it.copy(titleText = "", ai = it.ai.copy(title = false)) }; return }
        scope.launch {
            val advice = adviceOrNull()
            val title = advice?.title ?: Suggestions.title(p, repo.analyses.value)
            if (title.isBlank()) error = "No title idea yet: add captions or type one under Text."
            else edit { it.copy(titleText = title, ai = it.ai.copy(title = true)) }
        }
    }

    fun toggleBeat() = edit { it.copy(ai = it.ai.copy(beatSync = !it.ai.beatSync)) }

    fun applyTemplate(id: String?) {
        val p = project.value ?: return
        val base = p.templateBase?.let { p.copy(clips = it) } ?: p
        if (id == null || id == p.templateId) {
            edit { base.copy(templateId = null, templateBase = null, transition = com.reelcut.app.model.Transition.NONE) }
            return
        }
        val t = Templates.byId(id) ?: return
        scope.launch {
            val next = withContext(Dispatchers.Default) {
                Suggestions.applyTemplate(base, t, repo.analyses.value, base.platformPreset.targetSec)
            }
            edit { next.copy(templateBase = base.clips) }
        }
    }
}
