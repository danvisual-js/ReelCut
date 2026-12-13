package com.reelcut.app.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import com.reelcut.app.AppViewModel
import com.reelcut.app.EditorController
import com.reelcut.app.Selection
import com.reelcut.app.Tool
import com.reelcut.app.media.Importer
import com.reelcut.app.model.Aspect
import com.reelcut.app.model.CaptionStyle
import com.reelcut.app.model.CutMode
import com.reelcut.app.model.MusicChoice
import com.reelcut.app.model.Plan
import com.reelcut.app.model.Platforms
import com.reelcut.app.model.Project
import com.reelcut.app.model.Templates
import com.reelcut.app.music.FreeTrack
import com.reelcut.app.music.Openverse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val languages = listOf(
    "auto" to "Auto", "en" to "English", "es" to "Español", "fr" to "Français", "pt" to "Português",
    "de" to "Deutsch", "it" to "Italiano", "hi" to "हिन्दी", "ja" to "日本語", "ko" to "한국어", "zh" to "中文",
)

@UnstableApi
@Composable
fun ToolSheet(vm: AppViewModel, ed: EditorController, p: Project, plan: Plan?, tool: Tool, positionMs: Long) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        when (tool) {
            Tool.PLATFORM -> PlatformSheet(ed, p, plan)
            Tool.AI -> AiSheet(vm, ed, p, plan)
            Tool.TEMPLATES -> TemplatesSheet(ed, p)
            Tool.CAPTIONS -> CaptionsSheet(ed, p, plan, positionMs)
            Tool.TEXT -> TextSheet(ed, p)
            Tool.AUDIO -> AudioSheet(vm, ed, p)
            Tool.CUTS -> CutsSheet(ed, p)
            Tool.FORMAT -> FormatSheet(ed, p)
            Tool.CLIP -> ClipSheet(ed, p)
            Tool.MUSIC_EDIT -> MusicEditSheet(ed, p)
            Tool.TRANSITIONS -> TransitionsSheet(ed, p)
            Tool.LOOK -> LookSheet(ed, p)
            Tool.REPLACE -> ReplaceSheet(vm, ed, p)
            Tool.FRAME -> FrameSheet(ed, p)
            Tool.CLIP_TRANSITION -> ClipTransitionSheet(ed, p)
        }
    }
}

@UnstableApi
@Composable
private fun PlatformSheet(ed: EditorController, p: Project, plan: Plan?) {
    val pl = p.platformPreset
    val dur = plan?.durationMs ?: 0
    // What choosing this platform did, and what else it suggests.
    Column(Modifier.fillMaxWidth().background(C.GreenDim).border(1.dp, C.GreenLine, Square).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("${pl.name}: ${p.aspect.label} frame", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        Text(
            if (pl.targetSec > 0) "Your edit is ${formatTime(dur)}. ${pl.name} works best around ${formatTime(pl.targetSec * 1000L)}."
            else "Your edit is ${formatTime(dur)}. ${pl.name} suits full-length videos; only pauses are cut.",
            color = C.Muted, fontSize = 12.sp,
        )
        if (pl.targetSec > 0 && dur > pl.targetSec * 1000L + 3000) {
            if (p.ai.trimToTarget) Text("Trimmed to the best moments for ${pl.name}.", color = C.GreenBright, fontSize = 12.sp)
            else PrimaryButton("Trim to ${formatTime(pl.targetSec * 1000L)} with the best moments", Modifier.fillMaxWidth()) { ed.trimForPlatform() }
        }
    }
    Platforms.all.forEach { x ->
        OptionRow("${x.name} · ${x.aspect.label}", x.spec, x.id == p.platform, if (x.id == p.platform) "SELECTED" else null) { ed.setPlatform(x.id) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@UnstableApi
@Composable
private fun AiSheet(vm: AppViewModel, ed: EditorController, p: Project, plan: Plan?) {
    val pl = p.platformPreset
    SectionLabel("Made for")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Platforms.all.forEach { x -> Chip(x.name, x.id == p.platform) { ed.setPlatform(x.id) } }
    }
    Text(pl.spec, color = C.Muted, fontSize = 12.sp)
    val captionsReady = plan?.captions?.isNotEmpty() == true
    val target = if (pl.targetSec > 0) formatTime(minOf(pl.targetSec * 1000L, plan?.durationMs ?: 0)) else null
    OptionRow(
        if (target != null) "Trim to $target for ${pl.name}" else "Keep full length",
        if (target != null) "Keeps the liveliest moments: most speech, most movement" else "Long-form does better uncut; only pauses are removed",
        p.ai.trimToTarget, if (p.ai.trimToTarget) "ON" else "APPLY",
    ) { ed.toggleTrim() }
    OptionRow(
        "Open with your strongest line",
        if (captionsReady) "Copies the most attention-grabbing line to the start" else "Needs captions: turn them on and let them finish",
        p.ai.hookFirst, if (p.ai.hookFirst) "ON" else "APPLY",
    ) { ed.toggleHook() }
    OptionRow(
        "Intro title from what you say",
        if (p.titleText.isNotBlank()) "\"${p.titleText}\"" else "Writes a short title for the first seconds",
        p.ai.title, if (p.ai.title) "ON" else "APPLY",
    ) { ed.toggleTitle() }
    OptionRow(
        "Snap cuts to the beat",
        if (p.music == null) "Pick a song under Audio first" else if (p.music.beatsMs.isEmpty()) "Finding the beat…" else "${p.music.bpm.toInt()} BPM: every cut lands on a beat",
        p.ai.beatSync, if (p.ai.beatSync) "ON" else "APPLY",
    ) { ed.toggleBeat() }
    Text(
        if (vm.app.prefs.claudeKey.isBlank()) "These run on your phone. Add an Anthropic API key in Settings for smarter picks and titles from Claude."
        else "Claude helps with trims, hooks and titles. Only caption text is sent, never video.",
        color = C.Muted, fontSize = 11.sp,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TemplatesSheet(ed: EditorController, p: Project) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), maxItemsInEachRow = 2) {
        Templates.all.forEach { t ->
            val on = p.templateId == t.id
            Column(
                Modifier.weight(1f).background(if (on) C.GreenDim else C.Panel).border(1.dp, if (on) C.GreenLine else C.Divider, Square)
                    .clickable { ed.applyTemplate(t.id) }.padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(Modifier.fillMaxWidth().height(16.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    val total = t.rhythm.sum().toFloat()
                    t.rhythm.forEach { w -> Box(Modifier.weight(w.toFloat()).height(16.dp).background(C.GreenBright.copy(alpha = 0.45f + w / total * 2f))) }
                }
                Text(t.name, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Text(t.blurb, color = C.Muted, fontSize = 11.sp, maxLines = 2)
            }
        }
    }
    if (p.templateId != null) SecondaryButton("Remove template", Modifier.fillMaxWidth()) { ed.applyTemplate(null) }
    Text("A template sets pacing, transitions and caption style, and suggests a matching free song under Audio. Everything stays editable.", color = C.Muted, fontSize = 11.sp)
}

@OptIn(ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@UnstableApi
@Composable
private fun CaptionsSheet(ed: EditorController, p: Project, plan: Plan?, positionMs: Long) {
    val context = LocalContext.current
    var quality by remember { mutableStateOf(com.reelcut.app.captions.CaptionQuality.ACCURATE) }
    val missingMs = remember(plan, p.captionLanguage) { ed.untranscribedMs() }
    val caps = plan?.captions.orEmpty()

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Show captions", Modifier.weight(1f), fontWeight = FontWeight.Medium)
        Switch(p.captionsOn, { ed.setCaptionsOn(it) }, colors = SwitchDefaults.colors(checkedTrackColor = C.Green))
    }
    if (!p.captionsOn && caps.isEmpty() && missingMs == 0L) return

    // Generating: only what's in the edit and not done yet.
    if (missingMs > 1000) {
        Column(Modifier.fillMaxWidth().background(C.Panel).border(1.dp, C.Line, Square).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (caps.isEmpty()) "Generate captions" else "Some parts of your edit have no captions yet", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text("Language: pick it rather than Auto for the best accuracy.", color = C.Muted, fontSize = 11.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                languages.forEach { (code, name) -> Chip(name, p.captionLanguage == code) { ed.setCaptionLanguage(code) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                com.reelcut.app.captions.CaptionQuality.entries.forEach { q ->
                    val ready = com.reelcut.app.captions.Transcriber.isModelReady(context, q)
                    Chip("${q.label}${if (ready) "" else " · ${q.sizeLabel}"}", quality == q, Modifier.weight(1f)) { quality = q }
                }
            }
            val estSec = (missingMs / 60_000f * quality.secondsPerMinute).toInt().coerceAtLeast(5)
            Text(
                "${formatTime(missingMs)} of your edit to transcribe · about ${if (estSec < 90) "$estSec s" else "${estSec / 60} min"} on this phone" +
                    if (!com.reelcut.app.captions.Transcriber.isModelReady(context, quality)) " plus a one-time ${quality.sizeLabel} download" else "",
                color = C.Muted, fontSize = 11.sp,
            )
            PrimaryButton(if (caps.isEmpty()) "Generate captions" else "Caption the new parts", Modifier.fillMaxWidth()) { ed.generateCaptions(quality) }
        }
    }
    if (caps.isEmpty()) return

    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CaptionStyle.entries.forEach { s -> Chip(s.label, p.captionStyle == s) { ed.edit { it.copy(captionStyle = s) } } }
    }
    LabeledSlider(
        "Position: " + when { p.captionY < 0.35f -> "top"; p.captionY < 0.6f -> "middle"; else -> "lower third" },
        p.captionY, 0.08f..0.92f,
    ) { v -> ed.edit { it.copy(captionY = v) } }

    var editing by remember { mutableStateOf<com.reelcut.app.model.OutCaption?>(null) }
    Text("The line playing now is highlighted. Tap a line to jump there and fix a word.", color = C.Muted, fontSize = 11.sp)
    caps.forEach { c ->
        val active = positionMs >= c.startMs && positionMs < c.endMs
        val requester = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
        LaunchedEffect(active) { if (active) requester.bringIntoView() }
        Row(
            Modifier.fillMaxWidth()
                .then(Modifier.bringIntoViewRequester(requester))
                .background(if (active) C.GreenDim else C.Panel)
                .border(1.dp, if (active) C.GreenLine else C.Panel, Square)
                .clickable { ed.seek(c.startMs); editing = c }
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(formatTime(c.startMs), Modifier.width(40.dp), color = if (active) C.GreenBright else C.Muted, fontSize = 11.sp)
            Text(c.text, Modifier.weight(1f), fontSize = 13.sp)
        }
    }
    editing?.let { c ->
        var text by remember(c.key) { mutableStateOf(c.text) }
        AlertDialog(
            onDismissRequest = { editing = null }, containerColor = C.Raised,
            title = { Text("Edit caption") },
            text = { OutlinedTextField(text, { text = it }, colors = fieldColors(), shape = Square) },
            confirmButton = { TextButton(onClick = { ed.editCaption(c.key, text.trim()); editing = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { ed.editCaption(c.key, ""); editing = null }) { Text("Hide line", color = C.Danger) } },
        )
    }
}

@Composable
private fun TextSheet(ed: EditorController, p: Project) {
    var text by remember(p.id) { mutableStateOf(p.titleText) }
    LaunchedEffect(p.titleText) { if (p.titleText != text) text = p.titleText }
    OutlinedTextField(
        text, { text = it; ed.edit { q -> q.copy(titleText = it) } }, Modifier.fillMaxWidth(),
        label = { Text("Intro title") }, placeholder = { Text("e.g. 3 edits that doubled my views") },
        colors = fieldColors(), shape = Square, maxLines = 3,
    )
    LabeledSlider("Show for ${"%.1f".format(p.titleSeconds)} s", p.titleSeconds, 1f..6f) { v -> ed.edit { it.copy(titleSeconds = v) } }
    Text("Press play from the start to see it over your video.", color = C.Muted, fontSize = 11.sp)
}

@UnstableApi
@Composable
private fun AudioSheet(vm: AppViewModel, ed: EditorController, p: Project) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    val template = Templates.byId(p.templateId)
    var query by remember(template?.id) { mutableStateOf(template?.musicQuery ?: "upbeat background") }
    val results = remember { mutableStateListOf<FreeTrack>() }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var downloading by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        scope.launch {
            val name = withContext(Dispatchers.IO) { Importer.nameAndSize(context, uri).first }
            val duration = withContext(Dispatchers.IO) {
                runCatching {
                    val r = android.media.MediaMetadataRetriever()
                    try { r.setDataSource(context, uri); r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L } finally { r.release() }
                }.getOrDefault(0L)
            }
            ed.setMusic(MusicChoice(title = name.substringBeforeLast('.'), uri = uri.toString(), durationMs = duration, license = "Your file"))
            ed.selectMusic()
        }
    }

    suspend fun search() {
        loading = true; error = null
        try { results.clear(); results += Openverse.search(query) } catch (e: Throwable) { error = e.message } finally { loading = false }
    }
    LaunchedEffect(tab) { if (tab == 0 && results.isEmpty()) search() }

    p.music?.let { m ->
        Column(Modifier.fillMaxWidth().background(C.GreenDim).border(1.dp, C.GreenLine, Square).padding(10.dp)) {
            Text("Now: ${m.title}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(m.license, m.credit, if (m.bpm > 0) "${m.bpm.toInt()} BPM" else "").filter { it.isNotBlank() }.joinToString(" · "), color = C.Muted, fontSize = 11.sp, maxLines = 2)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Chip("Free library", tab == 0, Modifier.weight(1f)) { tab = 0 }
        Chip("My files", tab == 1, Modifier.weight(1f)) { tab = 1 }
    }
    if (tab == 1) {
        PrimaryButton("Choose a song on this phone", Modifier.fillMaxWidth()) { picker.launch(arrayOf("audio/*")) }
        Text("Music you own or have licensed. Trending songs from Instagram or TikTok can only be added inside those apps.", color = C.Muted, fontSize = 11.sp)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            query, { query = it }, Modifier.weight(1f), singleLine = true, shape = Square, colors = fieldColors(),
            placeholder = { Text("lofi, upbeat, cinematic…") }, leadingIcon = { Icon(Icons.Default.Search, null, tint = C.Muted) },
        )
        Spacer(Modifier.width(6.dp))
        SecondaryButton("Search") { scope.launch { search() } }
    }
    error?.let { Text(it, color = C.Danger, fontSize = 12.sp) }
    if (loading) CircularProgressIndicator(Modifier.padding(8.dp), color = C.GreenBright, strokeWidth = 2.dp)
    results.forEach { t ->
        val on = p.music?.title == t.title && p.music.credit == t.creator
        OptionRow(
            t.title, "${t.creator} · ${t.license}" + (if (t.durationMs > 0) " · ${formatTime(t.durationMs)}" else "") + " · ${t.source}",
            on, if (downloading == t.id) "…" else if (on) "USING" else "USE",
        ) {
            if (downloading != null) return@OptionRow
            downloading = t.id
            scope.launch {
                try {
                    val file = Openverse.download(t, vm.app.store.musicDir)
                    ed.setMusic(MusicChoice(title = t.title, uri = Uri.fromFile(file).toString(), credit = t.creator, license = t.license, durationMs = t.durationMs))
                } catch (e: Throwable) {
                    error = e.message
                } finally {
                    downloading = null
                }
            }
        }
    }
    Text("Free music from Openverse (Creative Commons and public domain), filtered to licenses that allow use in your videos. CC BY tracks need a credit: it's copied for you at export.", color = C.Muted, fontSize = 11.sp)
}

@Composable
private fun MusicEditSheet(ed: EditorController, p: Project) {
    val m = p.music ?: run { Text("No music yet. Pick a song under Audio.", color = C.Muted); return }
    Text(m.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    LabeledSlider("Music volume ${(p.musicVolume * 100).toInt()}%", p.musicVolume) { v -> ed.edit { it.copy(musicVolume = v) } }
    LabeledSlider("Your audio ${(p.voiceVolume * 100).toInt()}%", p.voiceVolume) { v -> ed.edit { it.copy(voiceVolume = v) } }
    if (m.durationMs > 5000) LabeledSlider("Start the song at ${formatTime(p.songStartMs)}", p.songStartMs.toFloat(), 0f..(m.durationMs - 5000).toFloat()) { v ->
        ed.edit { it.copy(songStartMs = v.toLong()) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Chip("Fade in", p.fadeIn, Modifier.weight(1f)) { ed.edit { it.copy(fadeIn = !it.fadeIn) } }
        Chip("Fade out", p.fadeOut, Modifier.weight(1f)) { ed.edit { it.copy(fadeOut = !it.fadeOut) } }
    }
    OptionRow("Lower music while you talk", "Dips the song under speech, then brings it back", p.duck, if (p.duck) "ON" else "OFF") { ed.edit { it.copy(duck = !it.duck) } }
    OptionRow("Snap cuts to the beat", if (m.beatsMs.isEmpty()) "Finding the beat…" else "${m.bpm.toInt()} BPM", p.ai.beatSync, if (p.ai.beatSync) "ON" else "OFF") { ed.toggleBeat() }
}

@Composable
private fun CutsSheet(ed: EditorController, p: Project) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CutMode.entries.forEach { m -> Chip(m.label, p.cutMode == m, Modifier.weight(1f)) { ed.setCutMode(m) } }
    }
    Text(
        when (p.cutMode) {
            CutMode.OFF -> "Keeps everything."
            CutMode.DEAD -> "Cuts stretches that are quiet and still. Action with no talking stays."
            CutMode.PAUSES -> "Cuts every quiet stretch. Best for talking videos."
        }, color = C.Muted, fontSize = 12.sp,
    )
    if (p.cutMode != CutMode.OFF) {
        LabeledSlider("Gentle ↔ Tight", p.cutStrength) { v -> ed.edit { it.copy(cutStrength = v) } }
    }
    Text("Tap a clip on the timeline and drag its white edges to fine-tune.", color = C.Muted, fontSize = 11.sp)
}

@Composable
private fun FormatSheet(ed: EditorController, p: Project) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Aspect.entries.forEach { a -> Chip(a.label, p.aspect == a, Modifier.weight(1f)) { ed.edit { it.copy(aspectOverride = a) } } }
    }
    Text("Picking a platform sets this for you. Videos are reframed to fill the shape.", color = C.Muted, fontSize = 11.sp)
}

@Composable
private fun ClipSheet(ed: EditorController, p: Project) {
    val i = (ed.selection as? Selection.Clip)?.index ?: return
    val c = p.clips.getOrNull(i) ?: return
    val a = p.asset(c.assetId) ?: return
    Text("${a.name} · drag the white edges on the timeline to trim", color = C.Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    SectionLabel("Speed")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(0.5f, 0.75f, 1f, 1.5f, 2f, 3f).forEach { s -> Chip("${s}x", c.speed == s, Modifier.weight(1f)) { ed.setSpeed(s) } }
    }
    LabeledSlider("Clip volume ${(c.volume * 100).toInt()}%", c.volume) { v -> ed.setClipVolume(v) }
}

@Composable
private fun TransitionsSheet(ed: EditorController, p: Project) {
    SectionLabel("Between every clip")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        com.reelcut.app.model.Transition.entries.forEach { t -> Chip(t.label, p.transition == t, Modifier.weight(1f)) { ed.edit { it.copy(transition = t) } } }
    }
    if (p.transition != com.reelcut.app.model.Transition.NONE) {
        LabeledSlider("Length ${p.transitionMs} ms", p.transitionMs.toFloat(), 60f..1200f) { v -> ed.edit { it.copy(transitionMs = (v / 10).toInt() * 10) } }
    }
    val overrides = p.clips.count { it.transitionIn != null }
    Text(
        "Fade dips through black, Flash through white, Zoom in punches into the next clip. Tap a clip → Transition to change just that cut." +
            if (overrides > 0) " $overrides cut(s) use their own transition." else "",
        color = C.Muted, fontSize = 11.sp,
    )
    if (overrides > 0) SecondaryButton("Use this for every cut", Modifier.fillMaxWidth()) {
        ed.edit { q -> q.copy(clips = q.clips.map { it.copy(transitionIn = null) }) }
    }
}

@Composable
private fun ClipTransitionSheet(ed: EditorController, p: Project) {
    val i = (ed.selection as? Selection.Clip)?.index ?: return
    val c = p.clips.getOrNull(i) ?: return
    if (i == 0) { Text("The first clip has no cut before it. Pick another clip to change its transition.", color = C.Muted, fontSize = 12.sp); return }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Chip("Default (${p.transition.label})", c.transitionIn == null) { ed.updateClip(i) { it.copy(transitionIn = null) } }
        com.reelcut.app.model.Transition.entries.forEach { t -> Chip(t.label, c.transitionIn == t) { ed.updateClip(i) { it.copy(transitionIn = t) } } }
    }
    Text("Plays at the cut into clip ${i + 1}. Length is set under Transitions.", color = C.Muted, fontSize = 11.sp)
}

@Composable
private fun LookSheet(ed: EditorController, p: Project) {
    SectionLabel("Colour")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        com.reelcut.app.model.Grade.entries.forEach { g -> Chip(g.label, p.grade == g) { ed.edit { it.copy(grade = g) } } }
    }
    OptionRow("Cinematic bars", "Black bars top and bottom", p.letterbox, if (p.letterbox) "ON" else "OFF") { ed.edit { it.copy(letterbox = !it.letterbox) } }
}

@UnstableApi
@Composable
private fun ReplaceSheet(vm: AppViewModel, ed: EditorController, p: Project) {
    val i = (ed.selection as? Selection.Clip)?.index ?: return
    val c = p.clips.getOrNull(i) ?: return
    val context = LocalContext.current
    Text("Pick footage for this slot. It keeps the same length and starts at that video's liveliest moment.", color = C.Muted, fontSize = 12.sp)
    p.assets.filter { it.ready }.forEach { a ->
        val thumb by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, a.uri) { value = com.reelcut.app.media.Thumbnails.frame(context, a.uri, 1000) }
        Row(
            Modifier.fillMaxWidth().background(if (a.id == c.assetId) C.GreenDim else C.Panel)
                .border(1.dp, if (a.id == c.assetId) C.GreenLine else C.Divider, Square)
                .clickable { ed.replaceClip(i, a.id) }.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(52.dp).height(40.dp).background(C.Raised)) {
                thumb?.let { androidx.compose.foundation.Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop) }
            }
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(a.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(formatTime(a.durationMs) + " · ${a.width}×${a.height}", color = C.Muted, fontSize = 11.sp)
            }
            if (a.id == c.assetId) Text("IN USE", color = C.GreenBright, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
    }
    SecondaryButton("Add new footage", Modifier.fillMaxWidth()) { ed.pause(); vm.addMore(p.id) }
}

@Composable
private fun FrameSheet(ed: EditorController, p: Project) {
    val i = (ed.selection as? Selection.Clip)?.index ?: return
    val c = p.clips.getOrNull(i) ?: return
    val a = p.asset(c.assetId) ?: return
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Chip("Fill frame", !c.fit, Modifier.weight(1f)) { ed.updateClip(i) { it.copy(fit = false) } }
        Chip("Fit whole video", c.fit, Modifier.weight(1f)) { ed.updateClip(i) { it.copy(fit = true) } }
    }
    Text("This video is ${a.width}×${a.height}; the output is ${p.aspect.label}. Drag on the preview to move it, pinch to zoom.", color = C.Muted, fontSize = 11.sp)
    LabeledSlider("Zoom ${"%.2f".format(c.zoom)}x", c.zoom, 1f..3f) { v -> ed.updateClip(i) { it.copy(zoom = v) } }
    LabeledSlider("Left ↔ Right", c.panX, -1f..1f) { v -> ed.updateClip(i) { it.copy(panX = v) } }
    LabeledSlider("Top ↕ Bottom", c.panY, -1f..1f) { v -> ed.updateClip(i) { it.copy(panY = v) } }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SecondaryButton("Reset", Modifier.weight(1f)) { ed.updateClip(i) { it.copy(zoom = 1f, panX = 0f, panY = 0f, fit = false) } }
        SecondaryButton("Use for all clips", Modifier.weight(1.4f)) {
            ed.editClips { q -> q.copy(clips = q.clips.map { it.copy(fit = c.fit, zoom = c.zoom, panX = c.panX, panY = c.panY) }) }
        }
    }
}
