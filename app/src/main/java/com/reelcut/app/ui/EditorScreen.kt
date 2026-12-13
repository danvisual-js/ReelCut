package com.reelcut.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Replay5
import androidx.compose.material.icons.filled.Forward5
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import com.reelcut.app.AppViewModel
import com.reelcut.app.EditorController
import com.reelcut.app.Screen
import com.reelcut.app.Selection
import com.reelcut.app.Tool
import com.reelcut.app.work.Jobs
import com.reelcut.app.work.Status
import kotlin.math.roundToLong

private data class ToolButton(val label: String, val icon: ImageVector, val tint: Color = C.Text, val onClick: () -> Unit)

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@UnstableApi
@Composable
fun EditorScreen(vm: AppViewModel, ed: EditorController) {
    val project by ed.project.collectAsState()
    val plan by ed.plan.collectAsState()
    val position by ed.position.collectAsState()
    val jobs by Jobs.states.collectAsState()
    val p = project ?: return
    var fullscreen by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var previewWeight by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableFloatStateOf(0.9f) }
    val heights = androidx.compose.runtime.remember { intArrayOf(0, 0) } // preview px, panel px
    val imeVisible = WindowInsets.isImeVisible

    if (fullscreen && plan?.pieces?.isNotEmpty() == true) {
        FullscreenPreview(ed, p, plan!!, position) { fullscreen = false }
        return
    }

    Column(Modifier.fillMaxSize()) {
        // Top bar: back, platform, summary, export.
        Row(Modifier.fillMaxWidth().height(50.dp).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { vm.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to projects", tint = C.Text) }
            Row(
                Modifier.heightIn(min = 34.dp).border(1.dp, C.Line, Square).background(C.Panel)
                    .clickable { ed.deselect(); ed.tool = Tool.PLATFORM }.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(p.platformPreset.name, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(16.dp), tint = C.Muted)
            }
            Text(
                "${p.clips.size} clips · ${formatTime(plan?.durationMs ?: 0)}" + (p.templateId?.let { " · " + com.reelcut.app.model.Templates.byId(it)?.name } ?: ""),
                Modifier.weight(1f).padding(horizontal = 8.dp), color = C.Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Button(
                onClick = { ed.pause(); vm.go(Screen.Export(p.id)) }, shape = Square, enabled = (plan?.pieces?.isNotEmpty() == true),
                colors = ButtonDefaults.buttonColors(containerColor = C.Green, contentColor = Color.White),
                modifier = Modifier.height(34.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp),
            ) { Text("Export", fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
        }

        // Background work for this project.
        val failed = jobs.values.filter { it.job.projectId == p.id && it.status == Status.FAILED && it.error != "Cancelled" }
        ed.busyText?.let { t ->
            Column(Modifier.fillMaxWidth().background(C.Panel).padding(horizontal = 12.dp, vertical = 4.dp)) {
                Text(t, fontSize = 11.sp, color = C.Muted)
                LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = C.GreenBright, trackColor = C.Line)
            }
        }
        failed.firstOrNull()?.let { f ->
            Row(Modifier.fillMaxWidth().background(Color(0xFF2A1C1C)).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(f.job.label + ": " + (f.error ?: "failed"), Modifier.weight(1f), fontSize = 11.sp, color = C.Danger, maxLines = 2)
                TextButton(onClick = { Jobs.dismiss(f.job.key); Jobs.enqueue(vm.app, f.job) }) { Text("Retry", fontSize = 12.sp) }
                TextButton(onClick = { Jobs.dismiss(f.job.key) }) { Text("Hide", fontSize = 12.sp, color = C.Muted) }
            }
        }

        // While typing, the preview and timeline step aside so the field stays in view.
        if (!imeVisible) {
        // Preview: plays the edit live, with captions and title drawn on top. Always fits inside its area.
        Box(
            Modifier.fillMaxWidth().weight(previewWeight).background(Color.Black)
                .onHeight { heights[0] = it },
            contentAlignment = Alignment.Center,
        ) {
            val a = p.aspect
            if (plan?.pieces?.isNotEmpty() == true) {
                androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val ratio = a.w.toFloat() / a.h
                    val w = if (maxWidth / maxHeight > ratio) maxHeight * ratio else maxWidth
                    val framing = ed.tool == Tool.FRAME && ed.selection is Selection.Clip
                    Box(
                        Modifier.size(w, w / ratio)
                            .then(
                                if (framing) Modifier.pointerInput(Unit) {
                                    // Drag to move the footage, pinch to zoom it (Frame tool).
                                    detectTransformGestures { _, pan, zoomBy, _ ->
                                        val i = (ed.selection as? Selection.Clip)?.index ?: return@detectTransformGestures
                                        ed.updateClip(i) { c ->
                                            c.copy(
                                                zoom = (c.zoom * zoomBy).coerceIn(1f, 3f),
                                                panX = (c.panX - pan.x / (size.width / 2f)).coerceIn(-1f, 1f),
                                                panY = (c.panY - pan.y / (size.height / 2f)).coerceIn(-1f, 1f),
                                            )
                                        }
                                    }
                                } else Modifier.clickable { ed.togglePlay() }
                            ),
                    ) {
                        PreviewView(ed.engine.video, ed.videoW, ed.videoH, ed.piece, p, plan!!, position, Modifier.fillMaxSize())
                        if (framing) Box(Modifier.fillMaxSize().border(2.dp, C.GreenBright))
                    }
                }
                IconButton(onClick = { ed.pause(); fullscreen = true }, modifier = Modifier.align(Alignment.BottomEnd)) {
                    Icon(Icons.Default.Fullscreen, "Full screen", tint = Color.White)
                }
            } else {
                Text(if (p.clips.isEmpty()) "Add a video to start" else "Getting your videos ready…", color = C.Muted, fontSize = 13.sp)
            }
            ed.previewError?.let { err ->
                val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xE0201414)).padding(8.dp)) {
                    Text("Preview problem: $err", color = C.Danger, fontSize = 11.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Row {
                        TextButton(onClick = { ed.previewError = null; ed.seek(position) }) { Text("Retry", fontSize = 12.sp) }
                        TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString("ReelCut preview error: $err")) }) { Text("Copy details", fontSize = 12.sp) }
                    }
                }
            }
        }

        // Drag this bar to make the preview bigger or smaller.
        Box(
            Modifier.fillMaxWidth().height(16.dp).background(C.Bg)
                .pointerInput(Unit) {
                    detectVerticalDragGestures { change, dy ->
                        change.consume()
                        val total = (heights[0] + heights[1]).toFloat()
                        if (total <= 0f) return@detectVerticalDragGestures
                        val newPreview = (heights[0] + dy).coerceIn(total * 0.2f, total * 0.85f)
                        heights[0] = newPreview.toInt(); heights[1] = (total - newPreview).toInt()
                        previewWeight = newPreview / (total - newPreview)
                    }
                },
            contentAlignment = Alignment.Center,
        ) { Box(Modifier.size(36.dp, 4.dp).background(C.Line, androidx.compose.foundation.shape.RoundedCornerShape(2.dp))) }

        // Transport.
        Row(Modifier.fillMaxWidth().height(42.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${formatTime(position)} / ${formatTime(plan?.durationMs ?: 0)}", Modifier.width(92.dp), fontSize = 11.sp)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { ed.skip(-5000) }) { Icon(Icons.Default.Replay5, "Back 5 seconds", tint = C.Text) }
            IconButton(onClick = ed::togglePlay) {
                Icon(if (ed.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (ed.playing) "Pause" else "Play", tint = C.Text, modifier = Modifier.size(28.dp))
            }
            IconButton(onClick = { ed.skip(5000) }) { Icon(Icons.Default.Forward5, "Forward 5 seconds", tint = C.Text) }
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.End) {
                IconButton(onClick = { ed.pause(); fullscreen = true }) { Icon(Icons.Default.Fullscreen, "Full screen", tint = C.Text) }
                IconButton(onClick = ed::undo, enabled = ed.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Undo", tint = if (ed.canUndo) C.Text else C.Faint) }
                IconButton(onClick = ed::redo, enabled = ed.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Redo", tint = if (ed.canRedo) C.Text else C.Faint) }
            }
        }

        // Timeline.
        plan?.let { pl ->
            TimelineView(
                project = p, plan = pl, positionMs = position, playing = ed.playing,
                selectedClip = (ed.selection as? Selection.Clip)?.index,
                musicSelected = ed.selection == Selection.Music,
                captionsSelected = ed.tool == Tool.CAPTIONS,
                onScrub = { ed.seek(it, fromScrub = true) },
                onScrubEnd = ed::endScrub,
                onUserScrollStart = ed::pause,
                onSelectClip = ed::selectClip,
                onSelectMusic = { if (p.music != null) ed.selectMusic() else { ed.deselect(); ed.tool = Tool.AUDIO } },
                onSelectCaptions = { ed.deselect(); ed.tool = Tool.CAPTIONS },
                onDeselect = ed::deselect,
                onTrim = { index, edge, deltaOut -> ed.trimBy(index, edge == TrimEdge.START, deltaOut) },
                onTrimStart = ed::pause,
                onTrimEnd = ed::endTrim,
                onAddMore = { ed.pause(); vm.addMore(p.id) },
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))

        }

        // Tool panel.
        Box(Modifier.fillMaxWidth().weight(1f).onHeight { heights[1] = it }) {
            val tool = ed.tool
            if (tool == null) {
                Text(
                    "Tap a clip, the captions or the music on the timeline to edit it, or pick a tool below. Drag the timeline to scrub; pinch to zoom.",
                    Modifier.align(Alignment.Center).padding(24.dp), color = C.Faint, fontSize = 12.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            } else Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().height(38.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val clipNo = ((ed.selection as? Selection.Clip)?.index ?: 0) + 1
                    Text(
                        when (tool) { Tool.CLIP -> "Clip $clipNo"; Tool.REPLACE, Tool.FRAME, Tool.CLIP_TRANSITION -> "Clip $clipNo · ${tool.title}"; else -> tool.title },
                        Modifier.weight(1f), fontWeight = FontWeight.SemiBold,
                    )
                    IconButton(onClick = { if (ed.selection != Selection.None) ed.deselect() else ed.tool = null }) {
                        Icon(Icons.Default.Done, "Done", tint = C.GreenBright)
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
                ToolSheet(vm, ed, p, plan, tool, position)
            }
        }

        // Bottom toolbar: contextual when something is selected.
        val buttons: List<ToolButton> = when (val s = ed.selection) {
            is Selection.Clip -> {
                val c = p.clips.getOrNull(s.index)
                fun on(t: Tool) = if (ed.tool == t) C.GreenBright else C.Text
                listOf(
                    ToolButton("Split", Icons.Default.ContentCut) { ed.splitAtPlayhead() },
                    ToolButton("Replace", Icons.Default.SwapHoriz, on(Tool.REPLACE)) { ed.tool = Tool.REPLACE },
                    ToolButton("Frame", Icons.Default.Crop, on(Tool.FRAME)) { ed.tool = Tool.FRAME },
                    ToolButton("Transition", Icons.Default.Animation, on(Tool.CLIP_TRANSITION)) { ed.tool = Tool.CLIP_TRANSITION },
                    ToolButton("Speed ${c?.speed ?: 1f}x", Icons.Default.Speed, on(Tool.CLIP)) { ed.tool = Tool.CLIP },
                    ToolButton(if (c?.volume == 0f) "Unmute" else "Mute", if (c?.volume == 0f) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp) {
                        ed.setClipVolume(if (c?.volume == 0f) 1f else 0f)
                    },
                    ToolButton("Duplicate", Icons.Default.ContentCopy) { ed.duplicate() },
                    ToolButton("Earlier", Icons.Default.ChevronLeft) { ed.move(-1) },
                    ToolButton("Later", Icons.Default.ChevronRight) { ed.move(1) },
                    ToolButton("Delete", Icons.Default.Delete, C.Danger) { ed.deleteClip() },
                    ToolButton("Done", Icons.Default.Done, C.GreenBright) { ed.deselect() },
                )
            }
            Selection.Music -> listOf(
                ToolButton("Volume", Icons.Default.Tune) { ed.tool = Tool.MUSIC_EDIT },
                ToolButton("Replace", Icons.Default.SwapHoriz) { ed.deselect(); ed.tool = Tool.AUDIO },
                ToolButton(if (p.ai.beatSync) "Beat: on" else "Beat: off", Icons.Default.GraphicEq, if (p.ai.beatSync) C.GreenBright else C.Text) { ed.toggleBeat() },
                ToolButton("Remove", Icons.Default.Delete, C.Danger) { ed.setMusic(null); ed.deselect() },
                ToolButton("Done", Icons.Default.Done, C.GreenBright) { ed.deselect() },
            )
            Selection.None -> listOf(
                ToolButton("Add", Icons.Default.Add) { ed.pause(); vm.addMore(p.id) },
                ToolButton("Templates", Icons.Default.GridView, if (ed.tool == Tool.TEMPLATES) C.GreenBright else C.Text) { ed.tool = Tool.TEMPLATES },
                ToolButton("AI", Icons.Default.AutoAwesome, if (ed.tool == Tool.AI) C.GreenBright else C.Text) { ed.tool = Tool.AI },
                ToolButton("Captions", Icons.Default.ClosedCaption, if (ed.tool == Tool.CAPTIONS) C.GreenBright else C.Text) { ed.tool = Tool.CAPTIONS },
                ToolButton("Text", Icons.Default.TextFields, if (ed.tool == Tool.TEXT) C.GreenBright else C.Text) { ed.tool = Tool.TEXT },
                ToolButton("Audio", Icons.Default.MusicNote, if (ed.tool == Tool.AUDIO) C.GreenBright else C.Text) { ed.tool = Tool.AUDIO },
                ToolButton("Transitions", Icons.Default.Animation, if (ed.tool == Tool.TRANSITIONS) C.GreenBright else C.Text) { ed.tool = Tool.TRANSITIONS },
                ToolButton("Look", Icons.Default.Palette, if (ed.tool == Tool.LOOK) C.GreenBright else C.Text) { ed.tool = Tool.LOOK },
                ToolButton("Cuts", Icons.Default.ContentCut, if (ed.tool == Tool.CUTS) C.GreenBright else C.Text) { ed.tool = Tool.CUTS },
                ToolButton("Format", Icons.Default.Crop, if (ed.tool == Tool.FORMAT) C.GreenBright else C.Text) { ed.tool = Tool.FORMAT },
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
        Row(Modifier.fillMaxWidth().height(60.dp).horizontalScroll(rememberScrollState())) {
            buttons.forEach { b ->
                Column(
                    Modifier.width(66.dp).fillMaxHeight().clickable(onClick = b.onClick),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Icon(b.icon, null, tint = b.tint, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.height(4.dp))
                    Text(b.label, color = b.tint, fontSize = 10.sp, maxLines = 1)
                }
            }
        }
    }

    ProcessingOverlay(vm, p.id)

    ed.error?.let { msg ->
        AlertDialog(
            onDismissRequest = { ed.error = null }, containerColor = C.Raised, text = { Text(msg) },
            confirmButton = { TextButton(onClick = { ed.error = null }) { Text("OK") } },
        )
    }
}


/**
 * While videos are being prepared or captions written, one clear panel shows
 * the progress instead of live controls that would change what's being processed.
 */
@UnstableApi
@Composable
private fun ProcessingOverlay(vm: AppViewModel, projectId: String) {
    val jobs by Jobs.states.collectAsState()
    val mine = jobs.values.filter {
        it.job.projectId == projectId && it.job !is com.reelcut.app.work.ExportJob && it.job !is com.reelcut.app.work.MusicJob &&
            (it.status == Status.RUNNING || it.status == Status.QUEUED)
    }
    if (mine.isEmpty()) return
    val captions = mine.any { it.job is com.reelcut.app.work.CaptionsJob }
    Box(
        Modifier.fillMaxSize().background(Color(0xD90B0B0C)).clickable(enabled = true, onClick = {}),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.fillMaxWidth(0.88f).background(C.Raised).border(1.dp, C.Line, Square).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(if (captions) "Writing captions" else "Getting your videos ready", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text(
                if (captions) "Only the parts in your edit are transcribed. You can leave the app; it keeps going."
                else "Downloading and measuring audio so auto-cut works. You can leave the app; it keeps going.",
                color = C.Muted, fontSize = 12.sp,
            )
            mine.sortedBy { if (it.status == Status.RUNNING) 0 else 1 }.take(5).forEach { s ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row {
                        Text(s.job.label, Modifier.weight(1f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (s.status == Status.QUEUED) "Waiting" else s.progress?.let { "${(it * 100).toInt()}%" } ?: "", color = C.Muted, fontSize = 12.sp)
                    }
                    LinearProgressIndicator(progress = { s.progress ?: 0f }, Modifier.fillMaxWidth().height(3.dp), color = C.GreenBright, trackColor = C.Line)
                    if (s.detail.isNotBlank() && s.status == Status.RUNNING) Text(s.detail, color = C.Faint, fontSize = 11.sp)
                }
            }
            if (mine.size > 5) Text("+ ${mine.size - 5} more", color = C.Muted, fontSize = 11.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Cancel", Modifier.weight(1f)) { mine.forEach { Jobs.cancel(it.job.key) } }
                SecondaryButton("Continue in background", Modifier.weight(1.6f)) { vm.home() }
            }
        }
    }
}

private fun Modifier.onHeight(onHeight: (Int) -> Unit) = this.onSizeChanged { onHeight(it.height) }

/** Full-screen playback with its own controls; wide videos turn the phone sideways. */
@UnstableApi
@Composable
private fun FullscreenPreview(ed: EditorController, p: com.reelcut.app.model.Project, plan: com.reelcut.app.model.Plan, position: Long, onExit: () -> Unit) {
    val activity = androidx.compose.ui.platform.LocalContext.current as android.app.Activity
    var controls by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(true) }
    androidx.activity.compose.BackHandler { onExit() }
    androidx.compose.runtime.DisposableEffect(Unit) {
        val window = activity.window
        val insets = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        insets.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        val before = activity.requestedOrientation
        if (p.aspect.w > p.aspect.h) activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose {
            insets.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = before
        }
    }
    androidx.compose.runtime.LaunchedEffect(controls, ed.playing) {
        if (controls && ed.playing) { kotlinx.coroutines.delay(3000); controls = false }
    }
    Box(Modifier.fillMaxSize().background(Color.Black).clickable { controls = !controls }, contentAlignment = Alignment.Center) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val ratio = p.aspect.w.toFloat() / p.aspect.h
            val w = if (maxWidth / maxHeight > ratio) maxHeight * ratio else maxWidth
            Box(Modifier.size(w, w / ratio)) {
                PreviewView(ed.engine.video, ed.videoW, ed.videoH, ed.piece, p, plan, position, Modifier.fillMaxSize())
            }
        }
        if (controls) {
            Box(Modifier.fillMaxSize().background(Color(0x55000000)))
            IconButton(onClick = onExit, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
                Icon(Icons.Default.FullscreenExit, "Exit full screen", tint = Color.White)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                IconButton(onClick = { ed.skip(-5000) }, modifier = Modifier.size(56.dp)) { Icon(Icons.Default.Replay5, "Back 5 seconds", tint = Color.White, modifier = Modifier.size(36.dp)) }
                IconButton(onClick = { ed.togglePlay() }, modifier = Modifier.size(72.dp)) {
                    Icon(if (ed.playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (ed.playing) "Pause" else "Play", tint = Color.White, modifier = Modifier.size(56.dp))
                }
                IconButton(onClick = { ed.skip(5000) }, modifier = Modifier.size(56.dp)) { Icon(Icons.Default.Forward5, "Forward 5 seconds", tint = Color.White, modifier = Modifier.size(36.dp)) }
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                androidx.compose.material3.Slider(
                    value = position.toFloat().coerceIn(0f, plan.durationMs.toFloat().coerceAtLeast(1f)),
                    onValueChange = { ed.seek(it.toLong(), fromScrub = true) },
                    onValueChangeFinished = { ed.endScrub() },
                    valueRange = 0f..plan.durationMs.toFloat().coerceAtLeast(1f),
                    colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = C.GreenBright, inactiveTrackColor = Color(0x66FFFFFF)),
                )
                Text("${formatTime(position)} / ${formatTime(plan.durationMs)}", color = Color.White, fontSize = 12.sp)
            }
        }
    }
}
