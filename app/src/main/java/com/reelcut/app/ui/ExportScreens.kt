package com.reelcut.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import com.reelcut.app.AppViewModel
import com.reelcut.app.Screen
import com.reelcut.app.captions.Transcriber
import com.reelcut.app.media.CompositionFactory
import com.reelcut.app.media.Exporter
import com.reelcut.app.model.Platforms
import com.reelcut.app.model.Timeline
import com.reelcut.app.work.ExportJob
import com.reelcut.app.work.Jobs
import com.reelcut.app.work.Status

@UnstableApi
@Composable
fun ExportScreen(vm: AppViewModel, projectId: String) {
    val projects by vm.repo.projects.collectAsState()
    val analyses by vm.repo.analyses.collectAsState()
    val p = projects[projectId] ?: return
    val plan = remember(p, analyses) { Timeline.plan(p, analyses) }
    val context = LocalContext.current
    val hevcOk = remember { Exporter.hevcSupported() }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { start(vm, context, p.id, p.name) }
    fun set(change: (com.reelcut.app.model.ExportSettings) -> com.reelcut.app.model.ExportSettings) =
        vm.repo.update(projectId) { it.copy(export = change(it.export)) }

    Column(Modifier.fillMaxSize()) {
        TopBar("Export", onBack = { vm.back() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            ExportGroup("Made for", "Sets size and length") {
                Platforms.all.forEach { x -> Chip(x.name, x.id == p.platform) { vm.repo.update(projectId) { it.copy(platform = x.id, aspectOverride = null) } } }
            }
            ExportGroup("Resolution", "Social apps play 1080p") {
                listOf(720 to "720p", 1080 to "1080p", 2160 to "4K").forEach { (v, l) -> Chip(l, p.export.resolution == v) { set { it.copy(resolution = v) } } }
            }
            ExportGroup("Frame rate", "Up to the source's rate") {
                listOf(24, 30, 60).forEach { v -> Chip("$v fps", p.export.fps == v) { set { it.copy(fps = v) } } }
            }
            ExportGroup("Quality", "Higher = bigger file") {
                listOf("std" to "Standard", "high" to "High", "max" to "Maximum").forEach { (v, l) -> Chip(l, p.export.quality == v) { set { it.copy(quality = v) } } }
            }
            ExportGroup("Format", if (hevcOk) "HEVC is ~40% smaller" else "This phone can't encode HEVC") {
                Chip("MP4 · H.264", !p.export.hevc) { set { it.copy(hevc = false) } }
                if (hevcOk) Chip("MP4 · HEVC", p.export.hevc) { set { it.copy(hevc = true) } }
            }
            ExportGroup("Captions", if (plan.captions.isEmpty()) "No captions yet" else "${plan.captions.size} lines") {
                listOf("burn" to "Burned in", "srt" to "Separate .srt file", "off" to "None").forEach { (v, l) -> Chip(l, p.export.captions == v) { set { it.copy(captions = v) } } }
            }
            val (w, h) = CompositionFactory.size(p, p.export.resolution)
            Row(Modifier.fillMaxWidth().padding(top = 14.dp)) { Text("Length", Modifier.weight(1f), color = C.Muted); Text(formatTime(plan.durationMs), fontWeight = FontWeight.SemiBold) }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp)) { Text("Size", Modifier.weight(1f), color = C.Muted); Text("$w × $h", fontWeight = FontWeight.SemiBold) }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp)) { Text("Estimated file", Modifier.weight(1f), color = C.Muted); Text("≈ " + formatSize(Exporter.estimateBytes(p, plan.durationMs)), fontWeight = FontWeight.SemiBold) }
            p.music?.takeIf { it.license.startsWith("CC BY") }?.let { m ->
                Spacer(Modifier.height(10.dp))
                Text("Music credit (copied when you render; paste it in your caption): \"${m.title}\" by ${m.credit}, ${m.license}", color = C.Muted, fontSize = 12.sp)
            }
            val pending = p.assets.count { !it.ready }
            if (pending > 0) Text("$pending video(s) are still downloading and will be left out.", color = C.Danger, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
            Text("One file is written: the finished video. Rendering keeps going if you leave the app.", color = C.Muted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 12.dp))
        }
        Column(Modifier.padding(16.dp)) {
            PrimaryButton("Render", Modifier.fillMaxWidth(), enabled = plan.pieces.isNotEmpty()) {
                if (Build.VERSION.SDK_INT >= 33) notify.launch(Manifest.permission.POST_NOTIFICATIONS) else start(vm, context, p.id, p.name)
            }
        }
    }
}

@UnstableApi
private fun start(vm: AppViewModel, context: Context, projectId: String, name: String) {
    val p = vm.repo.get(projectId) ?: return
    p.music?.takeIf { it.license.startsWith("CC BY") }?.let { m ->
        val credit = "Music: \"${m.title}\" by ${m.credit} (${m.license})"
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Music credit", credit))
    }
    Jobs.dismiss("ex:$projectId")
    Jobs.enqueue(context, ExportJob(projectId, name))
    vm.go(Screen.Render(projectId))
}

@Composable
private fun ExportGroup(label: String, hint: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row { Text(label, Modifier.weight(1f), color = C.Muted, fontSize = 12.sp); Text(hint, color = C.Faint, fontSize = 12.sp) }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) { content() }
    }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
}

@UnstableApi
@Composable
fun RenderScreen(vm: AppViewModel, projectId: String) {
    val jobs by Jobs.states.collectAsState()
    val state = jobs["ex:$projectId"]
    val context = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        TopBar("Render", onBack = { vm.back() })
        Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Spacer(Modifier.weight(1f))
            val title = when (state?.status) {
                Status.DONE -> "Saved to your gallery"
                Status.FAILED -> "Rendering stopped"
                null -> "Nothing rendering"
                else -> "Rendering"
            }
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            if (state != null && state.status != Status.FAILED) {
                LinearProgressIndicator(progress = { state.progress ?: 0f }, Modifier.fillMaxWidth().height(4.dp), color = C.GreenBright, trackColor = C.Line)
                Text("${((state.progress ?: 0f) * 100).toInt()}%" + (state.detail.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""), color = C.Muted)
            }
            state?.error?.let { Text(it, color = C.Danger) }
            Text(
                if (state?.status == Status.DONE) "It's in Movies/ReelCut." else "Keeps going if you leave the app. A notification tells you when it's in Movies/ReelCut.",
                color = C.Muted, fontSize = 12.sp,
            )
            val out = state?.output
            if (state?.status == Status.DONE && out != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton("Watch", Modifier.weight(1f)) { open(context, out) }
                    PrimaryButton("Instagram", Modifier.weight(1f)) { share(context, out, "com.instagram.android") }
                    PrimaryButton("Share", Modifier.weight(1f)) { share(context, out, null) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Back to editor", Modifier.weight(1f)) { vm.back(); vm.back() }
                if (state?.status == Status.RUNNING || state?.status == Status.QUEUED) {
                    SecondaryButton("Leave it running", Modifier.weight(1f)) { vm.home() }
                } else {
                    SecondaryButton("Projects", Modifier.weight(1f)) { vm.home() }
                }
            }
            if (state?.status == Status.RUNNING) {
                androidx.compose.material3.TextButton(onClick = { Jobs.cancel("ex:$projectId") }) { Text("Cancel render", color = C.Danger) }
            }
            Spacer(Modifier.weight(1.4f))
        }
    }
}

private fun open(context: Context, uri: Uri) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
}

private fun share(context: Context, uri: Uri, pkg: String?) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "video/mp4"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (pkg != null) setPackage(pkg)
    }
    try {
        context.startActivity(if (pkg != null) send else Intent.createChooser(send, "Share video"))
    } catch (e: ActivityNotFoundException) {
        send.setPackage(null)
        context.startActivity(Intent.createChooser(send, "Share video"))
    }
}

@UnstableApi
@Composable
fun SettingsScreen(vm: AppViewModel) {
    val prefs = vm.app.prefs
    val context = LocalContext.current
    var key by remember { mutableStateOf(prefs.claudeKey) }
    var accounts by remember { mutableStateOf(prefs.driveAccounts) }
    var models by remember { mutableStateOf(com.reelcut.app.captions.CaptionQuality.entries.filter { Transcriber.isModelReady(context, it) }) }
    Column(Modifier.fillMaxSize()) {
        TopBar("Settings", onBack = { vm.back() })
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionLabel("Claude (optional)")
            Text("Add an Anthropic API key for smarter trims, hooks and titles. Only caption text is sent, never your video. Each suggestion costs a fraction of a cent.", color = C.Muted, fontSize = 12.sp)
            OutlinedTextField(
                key, { key = it }, Modifier.fillMaxWidth(), label = { Text("Anthropic API key") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), colors = fieldColors(), shape = Square,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton("Save key") { prefs.claudeKey = key; vm.message = if (key.isBlank()) "Claude turned off." else "Saved. AI suggestions will use Claude." }
                if (prefs.claudeKey.isNotBlank()) SecondaryButton("Remove") { prefs.claudeKey = ""; key = "" }
            }
            SectionLabel("Google Drive accounts")
            if (accounts.isEmpty()) Text("None yet. Add one from New project → Google Drive.", color = C.Muted, fontSize = 12.sp)
            accounts.forEach { a ->
                Row(Modifier.fillMaxWidth().background(C.Panel).padding(12.dp)) {
                    Text(a, Modifier.weight(1f))
                    Text("Remove", color = C.Danger, modifier = Modifier.padding(start = 8.dp).clickable {
                        accounts = accounts - a; prefs.driveAccounts = accounts
                    })
                }
            }
            SectionLabel("Captions")
            Text(
                if (models.isEmpty()) "A speech model downloads the first time you generate captions." else "Downloaded: " + models.joinToString { "${it.label} (${it.sizeLabel})" } + ". Captions work offline.",
                color = C.Muted, fontSize = 12.sp,
            )
            models.forEach { q -> SecondaryButton("Delete ${q.label.lowercase()} model") { Transcriber.modelFile(context, q).delete(); models = models - q } }
            SectionLabel("About")
            Text("ReelCut ${runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""}. Everything is edited on your phone.", color = C.Muted, fontSize = 12.sp)
        }
    }
}
