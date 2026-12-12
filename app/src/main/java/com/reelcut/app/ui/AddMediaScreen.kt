package com.reelcut.app.ui

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import com.google.android.gms.common.api.ApiException
import com.reelcut.app.AppViewModel
import com.reelcut.app.Pick
import com.reelcut.app.cloud.DriveApi
import com.reelcut.app.cloud.DriveFile
import com.reelcut.app.cloud.DriveQuery
import com.reelcut.app.cloud.GoogleAuth
import com.reelcut.app.cloud.NeedsConsent
import com.reelcut.app.media.Importer
import com.reelcut.app.media.Thumbnails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private enum class Source(val label: String) { PHONE("Phone"), DRIVE("Google Drive"), LINK("Link"), FILES("Other apps") }

@UnstableApi
@Composable
fun AddMediaScreen(vm: AppViewModel, projectId: String, adding: Boolean) {
    var source by rememberSaveable { mutableStateOf(Source.DRIVE) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val phonePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris ->
        scope.launch {
            for (u in uris) {
                val (name, _) = withContext(Dispatchers.IO) { Importer.nameAndSize(context, u) }
                if (vm.picks.none { it.key == "p:$u" }) vm.picks += Pick.Phone(u, name, 0)
            }
        }
    }
    val filesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        scope.launch {
            for (u in uris) {
                val (name, size) = withContext(Dispatchers.IO) { Importer.nameAndSize(context, u) }
                val pick = if (Importer.isLocal(u)) Pick.Phone(u, name, 0) else Pick.CloudApp(u, name, size)
                if (vm.picks.none { it.key == pick.key }) vm.picks += pick
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar(if (adding) "Add more videos" else "New project", onBack = { vm.back() })
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Source.entries.forEach { s ->
                val on = s == source
                Column(
                    Modifier.clickable { source = s }.padding(horizontal = 14.dp).height(44.dp),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.weight(1f))
                    Text(s.label, color = if (on) C.Text else C.Muted, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.height(2.dp).width(40.dp).background(if (on) C.GreenBright else Color.Transparent))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (source) {
                Source.PHONE -> BigPickPanel(
                    "Choose videos on this phone",
                    "Opens your gallery. Pick as many as you like; they join the tray below.",
                    "Open gallery",
                ) { phonePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
                Source.FILES -> BigPickPanel(
                    "Dropbox, OneDrive and other apps",
                    "Opens Android's file picker. Storage apps you have installed appear in its side menu. Cloud files are copied to the phone in the background.",
                    "Open file picker",
                ) { filesPicker.launch(arrayOf("video/*")) }
                Source.LINK -> LinkPanel(vm)
                Source.DRIVE -> DrivePanel(vm)
            }
        }

        Tray(vm, adding, projectId)
    }
}

@Composable
private fun BigPickPanel(title: String, body: String, button: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        Spacer(Modifier.height(6.dp))
        Text(body, color = C.Muted, fontSize = 13.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        PrimaryButton(button, Modifier.fillMaxWidth(0.7f), onClick = onClick)
    }
}

@UnstableApi
@Composable
private fun LinkPanel(vm: AppViewModel) {
    var link by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Paste a Google Drive share link (shared as \"Anyone with the link\") or a direct link to a video on your server or cloud storage.", color = C.Muted, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                link, { link = it }, Modifier.weight(1f), placeholder = { Text("https://") }, singleLine = true,
                shape = Square, colors = fieldColors(),
            )
            Spacer(Modifier.width(8.dp))
            PrimaryButton("Add", enabled = link.trim().startsWith("http")) {
                vm.picks += Pick.Link(link.trim()); link = ""
            }
        }
        vm.picks.filterIsInstance<Pick.Link>().forEach { p ->
            Row(Modifier.fillMaxWidth().background(C.Panel).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(p.url, Modifier.weight(1f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Default.Close, "Remove", Modifier.clickable { vm.togglePick(p) }, tint = C.Muted)
            }
        }
    }
}

@UnstableApi
@Composable
private fun DrivePanel(vm: AppViewModel) {
    val context = LocalContext.current
    val activity = context as Activity
    val prefs = vm.app.prefs
    val scope = rememberCoroutineScope()
    var accounts by remember { mutableStateOf(prefs.driveAccounts) }
    var account by remember { mutableStateOf(prefs.driveAccount.takeIf { it in prefs.driveAccounts } ?: prefs.driveAccounts.firstOrNull()) }
    var token by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf(DriveQuery()) }
    var text by remember { mutableStateOf("") }
    val files = remember { mutableStateListOf<DriveFile>() }
    var next by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingEmail by remember { mutableStateOf<String?>(null) }
    var folderName by remember { mutableStateOf<String?>(null) }
    var showFolders by remember { mutableStateOf(false) }
    var accountMenu by remember { mutableStateOf(false) }

    fun explain(e: Throwable): String = when {
        e is ApiException && e.statusCode == 10 ->
            "Google Cloud setup isn't finished: the Android client needs package com.reelcut.app and the SHA-1 from setup."
        e is ApiException -> "Google sign-in failed (code ${e.statusCode})."
        else -> e.message ?: "Couldn't reach Google Drive"
    }

    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val email = pendingEmail ?: return@rememberLauncherForActivityResult
        if (result.resultCode == Activity.RESULT_OK) {
            runCatching { GoogleAuth.tokenFromConsent(context, email, result.data) }
                .onSuccess { t ->
                    token = t; account = email
                    accounts = (accounts + email).distinct(); prefs.driveAccounts = accounts; prefs.driveAccount = email
                }
                .onFailure { error = explain(it) }
        } else error = "Google access wasn't granted."
    }

    suspend fun authorize(email: String) {
        try {
            token = GoogleAuth.token(context, email)
            account = email
            accounts = (accounts + email).distinct(); prefs.driveAccounts = accounts; prefs.driveAccount = email
        } catch (e: NeedsConsent) {
            pendingEmail = email
            consent.launch(IntentSenderRequest.Builder(e.intent.intentSender).build())
        } catch (e: Throwable) {
            error = explain(e)
        }
    }

    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val email = GoogleAuth.accountFromResult(r.data) ?: return@rememberLauncherForActivityResult
        scope.launch { authorize(email) }
    }

    suspend fun load(reset: Boolean) {
        val t = token ?: return
        loading = true; error = null
        try {
            val (list, nextToken) = DriveApi.videos(t, query, if (reset) null else next)
            if (reset) files.clear()
            files += list
            next = nextToken
        } catch (e: Throwable) {
            error = explain(e)
        } finally {
            loading = false
        }
    }

    LaunchedEffect(account) { account?.let { if (token == null) authorize(it) } }
    LaunchedEffect(token, query) { if (token != null) load(reset = true) }
    LaunchedEffect(text) { delay(450); if (text != query.text) query = query.copy(text = text) }

    if (account == null) {
        BigPickPanel(
            "Connect Google Drive",
            "Browse, search and filter the videos in your Drive. You can add several Google accounts and switch between them.",
            "Choose a Google account",
        ) { chooser.launch(GoogleAuth.chooseAccountIntent()) }
        error?.let { Text(it, color = C.Danger, fontSize = 12.sp, modifier = Modifier.padding(16.dp)) }
        return
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                Row(
                    Modifier.heightIn(min = 40.dp).clip(Square).background(C.Panel).border(1.dp, C.Line, Square)
                        .clickable { accountMenu = true }.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(22.dp).clip(CircleShape).background(C.Green), contentAlignment = Alignment.Center) {
                        Text(account!!.take(1).uppercase(), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(account!!, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(120.dp))
                    Icon(Icons.Default.KeyboardArrowDown, null, tint = C.Muted)
                }
                DropdownMenu(accountMenu, { accountMenu = false }, containerColor = C.Raised) {
                    accounts.forEach { a ->
                        DropdownMenuItem(text = { Text(a) }, onClick = {
                            accountMenu = false
                            if (a != account) { token = null; files.clear(); account = a; prefs.driveAccount = a }
                        })
                    }
                    DropdownMenuItem(text = { Text("Add another account", color = C.GreenBright) }, onClick = {
                        accountMenu = false; chooser.launch(GoogleAuth.chooseAccountIntent())
                    })
                }
            }
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(
                text, { text = it }, Modifier.weight(1f).heightIn(min = 40.dp),
                placeholder = { Text("Search Drive", fontSize = 13.sp) }, singleLine = true, shape = Square,
                leadingIcon = { Icon(Icons.Default.Search, null, tint = C.Muted) }, colors = fieldColors(),
                textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp, color = C.Text),
            )
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Chip("Last 7 days", query.days == 7) { query = query.copy(days = if (query.days == 7) 0 else 7) }
            Chip("Last 30 days", query.days == 30) { query = query.copy(days = if (query.days == 30) 0 else 30) }
            Chip("Over 1 GB", query.minBytes > 0) { query = query.copy(minBytes = if (query.minBytes > 0) 0 else 1_000_000_000) }
            Chip("Shared with me", query.sharedWithMe) { query = query.copy(sharedWithMe = !query.sharedWithMe) }
            Chip(folderName?.let { "Folder: $it" } ?: "Folder…", query.folderId != null) {
                if (query.folderId != null) { query = query.copy(folderId = null); folderName = null } else showFolders = true
            }
        }
        error?.let { Text(it, color = C.Danger, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 12.dp)) }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            items(files, key = { it.id }) { f ->
                val index = vm.picks.indexOfFirst { it.key == "d:${f.id}" }
                DriveRow(f, token, index) { vm.togglePick(Pick.Drive(f, account!!)) }
            }
            item {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator(Modifier.size(24.dp), color = C.GreenBright, strokeWidth = 2.dp)
                        next != null -> SecondaryButton("Load more") { scope.launch { load(reset = false) } }
                        files.isEmpty() && token != null -> Text("No videos match. Try another search or filter.", color = C.Muted, fontSize = 13.sp)
                    }
                }
            }
        }
    }

    if (showFolders) FolderPicker(token, onPick = { id, name -> query = query.copy(folderId = id); folderName = name; showFolders = false }) { showFolders = false }
}

@Composable
private fun DriveRow(f: DriveFile, token: String?, index: Int, onClick: () -> Unit) {
    val thumb by produceState<Bitmap?>(null, f.thumbnail, token) {
        value = if (f.thumbnail != null && token != null) DriveApi.thumbnail(f.thumbnail, token) else null
    }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = 56.dp, height = 42.dp).clip(RoundedCornerShape(2.dp)).background(C.Raised)) {
            thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            if (f.durationMs > 0) Text(
                formatTime(f.durationMs), Modifier.align(Alignment.BottomEnd).background(Color(0xB0000000)).padding(horizontal = 3.dp),
                fontSize = 9.sp,
            )
        }
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(f.name, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(formatSize(f.sizeBytes), DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(f.modified))).filter { it.isNotEmpty() }.joinToString(" · "),
                color = C.Muted, fontSize = 11.sp,
            )
        }
        PickBadge(index)
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
}

@Composable
private fun PickBadge(index: Int) {
    Box(
        Modifier.size(24.dp).clip(CircleShape)
            .background(if (index >= 0) C.GreenBright else Color.Transparent)
            .border(1.5.dp, if (index >= 0) C.GreenBright else C.Faint, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (index >= 0) Text("${index + 1}", color = C.Bg, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun FolderPicker(token: String?, onPick: (String, String) -> Unit, onDismiss: () -> Unit) {
    var search by remember { mutableStateOf("") }
    val folders = remember { mutableStateListOf<DriveFile>() }
    LaunchedEffect(search, token) {
        delay(350)
        if (token != null) runCatching { DriveApi.folders(token, search) }.onSuccess { folders.clear(); folders += it }
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = C.Raised,
        title = { Text("Pick a folder") },
        text = {
            Column(Modifier.heightIn(max = 420.dp)) {
                OutlinedTextField(search, { search = it }, placeholder = { Text("Search folders") }, singleLine = true, shape = Square, colors = fieldColors())
                LazyColumn {
                    items(folders, key = { it.id }) { f ->
                        Text(f.name, Modifier.fillMaxWidth().clickable { onPick(f.id, f.name) }.padding(vertical = 12.dp), fontSize = 14.sp)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@UnstableApi
@Composable
private fun Tray(vm: AppViewModel, adding: Boolean, projectId: String) {
    val context = LocalContext.current
    val counts = vm.picks.groupingBy { it.sourceLabel }.eachCount()
    Column(Modifier.fillMaxWidth().background(Color(0xFF111113)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
        Row {
            Text(if (vm.picks.isEmpty()) "Nothing selected yet" else "${vm.picks.size} selected", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
            Text(counts.entries.joinToString(" · ") { "${it.value} ${it.key}" }, color = C.Muted, fontSize = 12.sp)
        }
        if (vm.picks.isEmpty()) {
            Text("Pick from any tab. Your picks stay here while you switch.", color = C.Muted, fontSize = 12.sp, modifier = Modifier.height(56.dp))
        } else LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.height(56.dp)) {
            items(vm.picks.toList(), key = { it.key }) { p ->
                val thumb by produceState<Bitmap?>(null, p.key) {
                    value = (p as? Pick.Phone)?.let { Thumbnails.frame(context, it.uri.toString(), 1000) }
                }
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(2.dp)).background(C.Tints[p.key.hashCode().mod(C.Tints.size)]).clickable { vm.togglePick(p) }) {
                    thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    Text("${vm.picks.indexOf(p) + 1}", Modifier.background(Color(0xB8000000)).padding(horizontal = 4.dp), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    Text(p.sourceLabel, Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xB8000000)), fontSize = 9.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    Icon(Icons.Default.Check, null, Modifier.align(Alignment.TopEnd).size(14.dp), tint = C.GreenBright)
                }
            }
        }
        PrimaryButton(
            when {
                vm.busy -> "Adding…"
                vm.picks.isEmpty() -> "Select videos"
                adding -> "Add ${vm.picks.size} to timeline"
                else -> "Start editing with ${vm.picks.size}"
            },
            Modifier.fillMaxWidth(), enabled = vm.picks.isNotEmpty() && !vm.busy,
        ) { vm.commitPicks(projectId, adding) }
    }
}

@Composable
fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = C.GreenBright, unfocusedBorderColor = C.Line,
    focusedContainerColor = C.Panel, unfocusedContainerColor = C.Panel,
    cursorColor = C.GreenBright, focusedTextColor = C.Text, unfocusedTextColor = C.Text,
)

@Suppress("unused")
private fun Uri.label() = lastPathSegment ?: toString()
