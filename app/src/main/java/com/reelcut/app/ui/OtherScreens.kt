package com.reelcut.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.reelcut.app.Caption
import com.reelcut.app.Stage
import com.reelcut.app.formatTime
import java.io.File

@Composable
fun WorkingScreen(stage: Stage.Working, onCancel: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stage.step, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        val p = stage.progress
        if (p != null) {
            LinearProgressIndicator(progress = { p.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(8.dp))
            Spacer(Modifier.height(8.dp))
            Text("${(p * 100).toInt()}%", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(8.dp))
        }
        if (stage.detail.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text(stage.detail, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "Keep ReelCut open until it's done.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(28.dp))
        OutlinedButton(onClick = onCancel) { Text("Cancel") }
    }
}

@Composable
fun CaptionReviewScreen(initial: List<Caption>, onRender: (List<Caption>) -> Unit, onSkip: () -> Unit) {
    val captions = remember(initial) { mutableStateListOf(*initial.toTypedArray()) }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Column(Modifier.padding(16.dp)) {
            Text("Check your captions", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(
                if (captions.isEmpty()) "No speech was found in the video."
                else "Tap any line to fix a word. Clear a line to drop it.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            itemsIndexed(captions) { i, c ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                    Text(
                        formatTime(c.startMs), modifier = Modifier.width(48.dp),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = c.text,
                        onValueChange = { captions[i] = c.copy(text = it) },
                        modifier = Modifier.weight(1f),
                        singleLine = false,
                    )
                    IconButton(onClick = { captions.removeAt(i) }) { Icon(Icons.Default.Close, "Delete line") }
                }
            }
        }
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onSkip) { Text("No captions") }
            Spacer(Modifier.weight(1f))
            Button(onClick = { onRender(captions.toList()) }, modifier = Modifier.height(50.dp)) {
                Text("Render video", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@UnstableApi
@Composable
fun DoneScreen(stage: Stage.Done, onEditAgain: () -> Unit, onNew: () -> Unit) {
    val context = LocalContext.current
    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(File(stage.outputPath))))
            repeatMode = Player.REPEAT_MODE_ONE
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(Unit) { onDispose { player.release() } }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp)) {
        Text("Your video is ready", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text(
            stage.summary + if (stage.savedUri != null) " · Saved to Movies/ReelCut" else "",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        AndroidView(
            factory = {
                PlayerView(it).apply {
                    this.player = player
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                }
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        val shareUri = stage.savedUri
        if (shareUri != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { share(context, shareUri, "com.instagram.android") }, modifier = Modifier.weight(1f).height(50.dp)) {
                    Text("Instagram", fontWeight = FontWeight.Bold)
                }
                Button(onClick = { share(context, shareUri, null) }, modifier = Modifier.weight(1f).height(50.dp)) {
                    Text("Share…", fontWeight = FontWeight.Bold)
                }
            }
        }
        Row(Modifier.fillMaxWidth()) {
            TextButton(onClick = onEditAgain) { Text("Tweak & redo") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onNew) { Text("New video") }
        }
    }
}

@Composable
fun FailedScreen(message: String, onBack: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("That didn't work", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text(message, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
        Button(onClick = onBack) { Text("Back to editor") }
    }
}

private fun share(context: Context, uri: Uri, packageName: String?) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "video/mp4"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (packageName != null) setPackage(packageName)
    }
    try {
        context.startActivity(if (packageName != null) send else Intent.createChooser(send, "Share video"))
    } catch (e: ActivityNotFoundException) {
        // Instagram isn't installed; fall back to the normal share sheet.
        send.setPackage(null)
        context.startActivity(Intent.createChooser(send, "Share video"))
    }
}
