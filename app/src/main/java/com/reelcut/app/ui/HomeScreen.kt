package com.reelcut.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import com.reelcut.app.AppViewModel
import com.reelcut.app.Screen
import com.reelcut.app.media.Thumbnails
import com.reelcut.app.model.Project
import com.reelcut.app.work.ExportJob
import com.reelcut.app.work.Jobs
import com.reelcut.app.work.Status
import java.text.DateFormat
import java.util.Date

@UnstableApi
@Composable
fun HomeScreen(vm: AppViewModel) {
    val projects by vm.repo.projects.collectAsState()
    val jobs by Jobs.states.collectAsState()
    val list = projects.values.sortedByDescending { it.updatedAt }
    var menuFor by remember { mutableStateOf<Project?>(null) }

    Column(Modifier.fillMaxSize()) {
        TopBar("ReelCut", onBack = null) {
            IconButton(onClick = { vm.go(Screen.Settings) }) { Icon(Icons.Outlined.Settings, "Settings", tint = C.Text) }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(3) }) {
                Column(
                    Modifier.fillMaxWidth().height(120.dp).clip(Square).background(C.Panel)
                        .border(1.dp, C.Line, Square).clickable { vm.newProject() },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Default.Add, null, tint = C.GreenBright, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.height(6.dp))
                    Text("New project", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text("Videos from your phone, Google Drive or a link", color = C.Muted, fontSize = 12.sp)
                }
            }
            val exports = jobs.values.filter { it.job is ExportJob }
            items(exports, span = { GridItemSpan(3) }) { s ->
                Column(
                    Modifier.fillMaxWidth().background(C.Panel).clickable { vm.go(Screen.Render(s.job.projectId)) }.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row {
                        Text(
                            when (s.status) { Status.DONE -> "Saved: ${(s.job as ExportJob).name}"; Status.FAILED -> "Render stopped"; else -> s.job.label },
                            Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(if (s.status == Status.RUNNING) "${((s.progress ?: 0f) * 100).toInt()}%" else if (s.status == Status.DONE) "Open" else "", color = C.Muted, fontSize = 12.sp)
                    }
                    if (s.status == Status.RUNNING || s.status == Status.QUEUED) LinearProgressIndicator(
                        progress = { s.progress ?: 0f }, modifier = Modifier.fillMaxWidth().height(3.dp), color = C.GreenBright, trackColor = C.Line,
                    )
                }
            }
            if (list.isNotEmpty()) item(span = { GridItemSpan(3) }) { SectionLabel("Projects") }
            items(list, key = { it.id }) { p ->
                ProjectTile(p, onOpen = { vm.openProject(p.id) }, onLongPress = { menuFor = p })
            }
        }
    }

    menuFor?.let { p ->
        var name by remember(p.id) { mutableStateOf(p.name) }
        AlertDialog(
            onDismissRequest = { menuFor = null },
            containerColor = C.Raised,
            title = { Text("Project") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true) },
            confirmButton = { TextButton(onClick = { vm.renameProject(p.id, name); menuFor = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { vm.deleteProject(p.id); menuFor = null }) { Text("Delete", color = C.Danger) } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProjectTile(p: Project, onOpen: () -> Unit, onLongPress: () -> Unit) {
    val context = LocalContext.current
    val first = p.clips.firstOrNull()?.let { c -> p.asset(c.assetId) }?.takeIf { it.ready }
    val thumb by produceState<android.graphics.Bitmap?>(null, first?.uri) {
        value = first?.let { Thumbnails.frame(context, it.uri, 1000) }
    }
    Column(Modifier.combinedClickable(onClick = onOpen, onLongClick = onLongPress), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(9f / 16f).clip(androidx.compose.foundation.shape.RoundedCornerShape(2.dp)).background(C.Tints[p.id.hashCode().mod(C.Tints.size)])) {
            thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        }
        Text(p.name, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(p.platformPreset.name + " · " + DateFormat.getDateInstance(DateFormat.SHORT).format(Date(p.updatedAt)), color = C.Muted, fontSize = 11.sp)
    }
}
