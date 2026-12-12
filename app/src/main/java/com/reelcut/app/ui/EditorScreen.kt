package com.reelcut.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import com.reelcut.app.CaptionStyle
import com.reelcut.app.CutMode
import com.reelcut.app.EditorViewModel
import com.reelcut.app.OutputFormat
import com.reelcut.app.formatSize
import com.reelcut.app.formatTime

private val languages = listOf(
    "auto" to "Auto", "en" to "English", "es" to "Español", "fr" to "Français",
    "pt" to "Português", "de" to "Deutsch", "hi" to "हिन्दी",
)

@UnstableApi
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorScreen(vm: EditorViewModel) {
    val s = vm.settings
    val pickVideos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) {
        if (it.isNotEmpty()) vm.addClips(it)
    }
    // Android's file picker lists Google Drive, Dropbox, OneDrive, etc. when those apps are installed.
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) vm.addClips(it)
    }
    var showLinkDialog by remember { mutableStateOf(false) }
    if (showLinkDialog) LinkDialog(onDismiss = { showLinkDialog = false }) { showLinkDialog = false; vm.addFromLink(it) }
    val pickMusic = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) vm.setMusic(it)
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Spacer(Modifier.height(8.dp))
            Text("ReelCut", fontSize = 28.sp, fontWeight = FontWeight.Black)

            // Clips
            Section("Clips", if (vm.clips.isEmpty()) "Add videos from your gallery, Google Drive or a link" else
                "${vm.clips.size} clip${if (vm.clips.size > 1) "s" else ""} · ${formatTime(vm.clips.sumOf { it.durationMs })}") {
                vm.clips.forEachIndexed { i, clip ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        val thumb = vm.thumbnails[clip.uri]
                        Box(
                            Modifier.size(52.dp).clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            if (thumb != null) Image(
                                thumb.asImageBitmap(), null, contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(clip.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                            Text(
                                listOf(formatTime(clip.durationMs), formatSize(clip.sizeBytes), "${clip.width}×${clip.height}")
                                    .filter { it.isNotEmpty() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { vm.move(i, -1) }, enabled = i > 0) { Icon(Icons.Default.KeyboardArrowUp, "Move up") }
                        IconButton(onClick = { vm.move(i, 1) }, enabled = i < vm.clips.size - 1) { Icon(Icons.Default.KeyboardArrowDown, "Move down") }
                        IconButton(onClick = { vm.remove(i) }) { Icon(Icons.Default.Close, "Remove") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { pickVideos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Icon(Icons.Default.PhotoLibrary, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Gallery")
                    }
                    OutlinedButton(
                        onClick = { pickFiles.launch(arrayOf("video/*")) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Icon(Icons.Default.Cloud, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Drive & files")
                    }
                    OutlinedButton(
                        onClick = { showLinkDialog = true },
                        modifier = Modifier.weight(0.7f),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Icon(Icons.Default.Link, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Link")
                    }
                }
            }

            // Format
            Section("Format") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutputFormat.entries.forEach { f ->
                        FilterChip(selected = s.format == f, onClick = { vm.settings = s.copy(format = f) }, label = { Text(f.label) })
                    }
                }
            }

            // Cutting
            Section("Auto-cut", s.cutMode.hint) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CutMode.entries.forEach { m ->
                        FilterChip(selected = s.cutMode == m, onClick = { vm.settings = s.copy(cutMode = m) }, label = { Text(m.label) })
                    }
                }
                if (s.cutMode != CutMode.OFF) {
                    LabeledSlider("Gentle", "Tight", s.cutStrength) { vm.settings = s.copy(cutStrength = it) }
                }
            }

            // Captions
            Section("Captions", "Made on your phone. You can fix any words before the final render.",
                trailing = { Switch(s.captions, { vm.settings = s.copy(captions = it) }) }) {
                if (s.captions) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CaptionStyle.entries.forEach { st ->
                            FilterChip(selected = s.captionStyle == st, onClick = { vm.settings = s.copy(captionStyle = st) }, label = { Text(st.label) })
                        }
                    }
                    Text("Language", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        languages.forEach { (code, name) ->
                            FilterChip(selected = s.captionLanguage == code, onClick = { vm.settings = s.copy(captionLanguage = code) }, label = { Text(name) })
                        }
                    }
                }
            }

            // Title
            Section("Intro title", "Shown over the opening seconds") {
                OutlinedTextField(
                    value = s.titleText, onValueChange = { vm.settings = s.copy(titleText = it) },
                    placeholder = { Text("e.g. 3 things I wish I knew") },
                    modifier = Modifier.fillMaxWidth(), maxLines = 3,
                )
                if (s.titleText.isNotBlank()) {
                    Text("Show for ${"%.1f".format(s.titleSeconds)} s", style = MaterialTheme.typography.labelMedium)
                    Slider(s.titleSeconds, { vm.settings = s.copy(titleSeconds = it) }, valueRange = 1f..6f)
                }
            }

            // Music
            Section("Music", "Loops under the whole video") {
                if (s.musicUri == null) {
                    OutlinedButton(onClick = { pickMusic.launch(arrayOf("audio/*")) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.MusicNote, null); Spacer(Modifier.width(6.dp)); Text("Pick a song")
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.MusicNote, null)
                        Text(s.musicName, Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        IconButton(onClick = { vm.setMusic(null) }) { Icon(Icons.Default.Close, "Remove music") }
                    }
                    Text("Music volume ${(s.musicVolume * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
                    Slider(s.musicVolume, { vm.settings = s.copy(musicVolume = it) })
                    Text("Your audio ${(s.originalVolume * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
                    Slider(s.originalVolume, { vm.settings = s.copy(originalVolume = it) })
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        Button(
            onClick = vm::start,
            enabled = vm.clips.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(16.dp).height(54.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
        ) { Text("Make my video", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun Section(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                trailing?.invoke()
            }
            content()
        }
    }
}

@Composable
private fun LinkDialog(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var link by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add from a link") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Paste a Google Drive share link (shared as \"Anyone with the link\") or a direct link to a video file on your server.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(link, { link = it }, placeholder = { Text("https://…") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(onClick = { onAdd(link) }, enabled = link.startsWith("http")) { Text("Download") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun LabeledSlider(left: String, right: String, value: Float, onChange: (Float) -> Unit) {
    Column {
        Slider(value, onChange)
        Row {
            Text(left, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
            Text(right, style = MaterialTheme.typography.labelSmall)
        }
    }
}
