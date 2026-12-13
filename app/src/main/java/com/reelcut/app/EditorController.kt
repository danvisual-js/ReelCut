package com.reelcut.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import com.reelcut.app.ai.Claude
import com.reelcut.app.ai.ClaudeAdvice
import com.reelcut.app.ai.Suggestions
import com.reelcut.app.media.PreviewEngine
import com.reelcut.app.captions.CaptionQuality
import com.reelcut.app.model.Plan
import com.reelcut.app.model.Project
import com.reelcut.app.model.Templates
import com.reelcut.app.model.Timeline
import com.reelcut.app.work.Jobs
import com.reelcut.app.work.MusicJob
import com.reelcut.app.work.CaptionsJob
import com.reelcut.app.work.MotionJob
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
    TRANSITIONS("Transitions"), LOOK("Look"), REPLACE("Replace footage"), FRAME("Frame"), CLIP_TRANSITION("Transition into this clip"),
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

    val engine = PreviewEngine(app)
    var playing by mutableStateOf(false)
        private set
    var previewError by mutableStateOf<String?>(null)
    var videoW by mutableStateOf(0)
        private set
    var videoH by mutableStateOf(0)
        private set
    /** The piece under the playhead (for its framing in the preview). */
    var piece by mutableStateOf<com.reelcut.app.model.Piece?>(null)
        private set
    val position = MutableStateFlow(0L)
    private var ticker: Job? = null

    init {
        repo.warm(project.value?.assets?.map { it.id }.orEmpty())
        engine.onError = { previewError = it }
        engine.onPlayingChanged = { playing = it }
        engine.onVideoSize = { v -> if (v.width > 0) { videoW = v.width; videoH = v.height } }
        scope.launch {
            plan.filterNotNull().map { it to project.value }.distinctUntilChanged().debounce(150).collect { (pl, p) ->
                if (p != null) {
                    previewError = null
                    runCatching { engine.load(p, pl, position.value) }.onFailure { previewError = it.message }
                }
            }
        }
        ticker = scope.launch {
            while (true) {
                if (engine.isPlaying) {
                    position.value = engine.outPositionMs
                    engine.tick()
                }
                val cur = engine.currentPiece
                if (cur != piece) piece = cur
                delay(if (engine.isPlaying) 30 else 60)
            }
        }
        project.value?.music?.let { m -> if (m.beatsMs.isEmpty() && m.uri.isNotEmpty()) Jobs.enqueue(app, MusicJob(projectId)) }
    }

    fun togglePlay() { if (engine.isPlaying) engine.pause() else engine.play() }

    fun pause() = engine.pause()

    fun skip(deltaMs: Long) {
        val d = plan.value?.durationMs ?: return
        val t = (position.value + deltaMs).coerceIn(0, (d - 1).coerceAtLeast(0))
        position.value = t
        engine.seekOut(t)
    }

    private var scrubbing = false

    /** Seeks the preview. While scrubbing it jumps to keyframes; it lands exactly when scrubbing stops. */
    fun seek(ms: Long, fromScrub: Boolean = false) {
        val d = plan.value?.durationMs ?: 0
        val t = ms.coerceIn(0, (d - 1).coerceAtLeast(0))
        position.value = t
        if (fromScrub != scrubbing) { scrubbing = fromScrub; engine.setScrubbing(fromScrub) }
        engine.seekOut(t)
    }

    /** Shows a frame without moving the playhead or the timeline (used while trimming). */
    fun previewFrame(outMs: Long) {
        engine.setScrubbing(true)
        engine.seekOut(outMs.coerceAtLeast(0))
    }

    fun endTrim() {
        engine.setScrubbing(false)
        engine.seekOut(position.value)
    }

    fun endScrub() {
        if (scrubbing) { scrubbing = false; engine.setScrubbing(false); engine.seekOut(position.value) }
    }

    fun release() {
        ticker?.cancel()
        runCatching { engine.release() }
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

    /**
     * A manual change to the clips. If a template re-cut them, its cut is kept as
     * the new starting point, so switching templates never brings back clips
     * you deleted or undoes trims you made.
     */
    fun editClips(change: (Project) -> Project) = edit { p ->
        val n = change(p)
        if (n.clips != p.clips && n.templateBase != null) n.copy(templateBase = null) else n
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

    fun selectClip(i: Int) {
        selection = Selection.Clip(i); tool = Tool.CLIP; pause()
        // Show the selected clip in the preview.
        val b = plan.value?.blocks?.firstOrNull { it.clipIndex == i } ?: return
        if (position.value !in b.outStartMs until b.outEndMs) seek(b.outStartMs + 30)
    }
    fun selectMusic() { selection = Selection.Music; tool = Tool.MUSIC_EDIT; pause() }
    fun deselect() {
        selection = Selection.None
        if (tool in setOf(Tool.CLIP, Tool.MUSIC_EDIT, Tool.REPLACE, Tool.FRAME, Tool.CLIP_TRANSITION)) tool = null
    }

    // ---- Clip actions --------------------------------------------------------

    private fun clipIndex() = (selection as? Selection.Clip)?.index

    fun splitAtPlayhead() {
        val pl = plan.value ?: return
        val (index, srcMs) = Timeline.locate(pl, position.value) ?: return
        editClips { p ->
            val c = p.clips.getOrNull(index) ?: return@editClips p
            val asset = p.asset(c.assetId) ?: return@editClips p
            val end = if (c.trimEndMs > 0) c.trimEndMs else asset.durationMs
            if (srcMs - c.trimStartMs < 200 || end - srcMs < 200) return@editClips p
            val first = c.copy(trimEndMs = srcMs)
            val second = c.copy(id = com.reelcut.app.model.newId(), trimStartMs = srcMs, isHook = false)
            p.copy(clips = p.clips.toMutableList().apply { set(index, first); add(index + 1, second) })
        }
        selection = Selection.Clip(index + 1)
    }

    fun trim(index: Int, startMs: Long? = null, endMs: Long? = null) = editClips { p ->
        val c = p.clips.getOrNull(index) ?: return@editClips p
        val asset = p.asset(c.assetId) ?: return@editClips p
        val curEnd = if (c.trimEndMs > 0) c.trimEndMs else asset.durationMs
        val s = (startMs ?: c.trimStartMs).coerceIn(0, curEnd - 300)
        val e = (endMs ?: curEnd).coerceIn(s + 300, asset.durationMs)
        p.copy(clips = p.clips.toMutableList().apply { set(index, c.copy(trimStartMs = s, trimEndMs = if (e >= asset.durationMs) 0 else e)) })
    }

    /** Moves one edge of a clip by an output-time amount, from its latest state (used by live dragging). */
    fun trimBy(index: Int, startEdge: Boolean, deltaOutMs: Long) {
        val p = project.value ?: return
        val c = p.clips.getOrNull(index) ?: return
        val asset = p.asset(c.assetId) ?: return
        val deltaSrc = (deltaOutMs * c.speed).toLong()
        val end = if (c.trimEndMs > 0) c.trimEndMs else asset.durationMs
        if (startEdge) trim(index, startMs = c.trimStartMs + deltaSrc) else trim(index, endMs = end + deltaSrc)
        // Show the frame at the edge being dragged.
        val block = plan.value?.blocks?.firstOrNull { it.clipIndex == index } ?: return
        previewFrame(if (startEdge) block.outStartMs else block.outEndMs + deltaOutMs - 40)
    }

    /** Puts different footage in a clip's slot, keeping the slot's length. */
    fun replaceClip(index: Int, assetId: String) = editClips { p ->
        val c = p.clips.getOrNull(index) ?: return@editClips p
        val old = p.asset(c.assetId)
        val asset = p.asset(assetId)?.takeIf { it.ready } ?: return@editClips p
        val oldEnd = if (c.trimEndMs > 0) c.trimEndMs else old?.durationMs ?: 0
        val len = (oldEnd - c.trimStartMs).coerceIn(500, asset.durationMs)
        // Start at the liveliest moment of the new video that fits.
        val a = repo.analysis(asset.id)
        var bestStart = 0L
        var best = Float.NEGATIVE_INFINITY
        var t = 0L
        while (t + len <= asset.durationMs) {
            val score = (a?.motion?.getOrNull((t / 1000).toInt()) ?: 0f) + ((a?.loudness?.getOrNull((t / 100).toInt()) ?: -60) + 60) / 10f
            if (score > best) { best = score; bestStart = t }
            t += 500
        }
        p.copy(clips = p.clips.toMutableList().apply {
            set(index, c.copy(assetId = asset.id, trimStartMs = bestStart, trimEndMs = bestStart + len, panX = 0f, panY = 0f, extraCuts = emptyList()))
        })
    }

    fun updateClip(index: Int, change: (com.reelcut.app.model.ClipItem) -> com.reelcut.app.model.ClipItem) = editClips { p ->
        p.copy(clips = p.clips.mapIndexed { k, c -> if (k == index) change(c) else c })
    }

    fun setSpeed(speed: Float) = clipIndex()?.let { i -> editClips { p -> p.copy(clips = p.clips.mapIndexed { k, c -> if (k == i) c.copy(speed = speed) else c }) } }
    fun setClipVolume(v: Float) = clipIndex()?.let { i -> editClips { p -> p.copy(clips = p.clips.mapIndexed { k, c -> if (k == i) c.copy(volume = v) else c }) } }

    fun duplicate() = clipIndex()?.let { i ->
        editClips { p -> p.copy(clips = p.clips.toMutableList().apply { add(i + 1, p.clips[i].copy(id = com.reelcut.app.model.newId(), isHook = false)) }) }
        selection = Selection.Clip(i + 1)
    }

    fun move(by: Int) = clipIndex()?.let { i ->
        val to = i + by
        val count = project.value?.clips?.size ?: 0
        if (to !in 0 until count) return@let
        editClips { p -> p.copy(clips = p.clips.toMutableList().apply { add(to, removeAt(i)) }) }
        selection = Selection.Clip(to)
    }

    fun deleteClip() = clipIndex()?.let { i ->
        editClips { p -> p.copy(clips = p.clips.filterIndexed { k, _ -> k != i }) }
        deselect()
    }

    // ---- Project-wide actions --------------------------------------------------

    fun setPlatform(id: String) {
        val wasTrimmed = project.value?.ai?.trimToTarget == true
        edit { p ->
            val preset = com.reelcut.app.model.Platforms.byId(id)
            p.copy(platform = id, aspectOverride = null, cutStrength = if (p.templateId == null) preset.cutStrength else p.cutStrength)
        }
        // Keep "trim to length" in step with the new platform's ideal length.
        if (wasTrimmed) {
            val p = project.value ?: return
            scope.launch {
                val next = withContext(Dispatchers.Default) { Suggestions.trimToTarget(p, repo.analyses.value, p.platformPreset.targetSec) }
                edit { next.copy(ai = next.ai.copy(trimToTarget = p.platformPreset.targetSec > 0)) }
            }
        }
    }

    /** Trims to the platform's ideal length if it isn't already. */
    fun trimForPlatform() { if (project.value?.ai?.trimToTarget != true) toggleTrim() }

    fun setCaptionsOn(on: Boolean) = edit { it.copy(captionsOn = on) }

    fun setCaptionLanguage(lang: String) = edit { it.copy(captionLanguage = lang) }

    /** Parts of the edit that have no captions yet (new clips, a new language). */
    fun untranscribedMs(): Long {
        val p = project.value ?: return 0
        val pl = plan.value ?: return 0
        return pl.pieces.sumOf { piece ->
            val a = repo.analyses.value[piece.assetId]
            val covered = if (a?.transcribeLanguage == p.captionLanguage) a.transcribed else emptyList()
            Timeline.subtract(listOf(com.reelcut.app.model.Span(piece.srcStartMs, piece.srcEndMs)), covered).sumOf { it.lengthMs }
        }
    }

    fun generateCaptions(quality: CaptionQuality) {
        edit { it.copy(captionsOn = true) }
        pause()
        Jobs.dismiss("tx:$projectId")
        Jobs.enqueue(app, CaptionsJob(projectId, quality))
    }

    fun setCutMode(mode: com.reelcut.app.model.CutMode) {
        edit { it.copy(cutMode = mode) }
        if (mode == com.reelcut.app.model.CutMode.DEAD) {
            project.value?.assets?.filter { it.ready && repo.analysis(it.id)?.motion.isNullOrEmpty() }?.forEach {
                Jobs.enqueue(app, MotionJob(projectId, it.id, it.name))
            }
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
            edit {
                base.copy(
                    templateId = null, templateBase = null, transition = com.reelcut.app.model.Transition.NONE,
                    grade = com.reelcut.app.model.Grade.NONE, letterbox = false,
                    cutMode = if (base.cutMode == com.reelcut.app.model.CutMode.OFF) com.reelcut.app.model.CutMode.PAUSES else base.cutMode,
                )
            }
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
