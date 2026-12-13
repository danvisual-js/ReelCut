package com.reelcut.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.reelcut.app.cloud.DriveFile
import com.reelcut.app.media.Importer
import com.reelcut.app.media.Measure
import com.reelcut.app.model.Asset
import com.reelcut.app.model.ClipItem
import com.reelcut.app.model.Origin
import com.reelcut.app.model.Project
import com.reelcut.app.work.AnalyzeJob
import com.reelcut.app.work.DownloadJob
import com.reelcut.app.work.Jobs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface Screen {
    data object Home : Screen
    data class AddMedia(val projectId: String, val adding: Boolean) : Screen
    data class Editor(val projectId: String) : Screen
    data class Export(val projectId: String) : Screen
    data class Render(val projectId: String) : Screen
    data object Settings : Screen
}

/** Something picked on the Add media screen, from any source. */
sealed interface Pick {
    val key: String
    val name: String
    val sourceLabel: String

    data class Phone(val uri: Uri, override val name: String, val durationMs: Long) : Pick {
        override val key get() = "p:$uri"
        override val sourceLabel get() = "Phone"
    }

    data class Drive(val file: DriveFile, val account: String) : Pick {
        override val key get() = "d:${file.id}"
        override val name get() = file.name
        override val sourceLabel get() = "Drive"
    }

    data class Link(val url: String) : Pick {
        override val key get() = "l:$url"
        override val name get() = url.substringAfter("://").take(40)
        override val sourceLabel get() = "Link"
    }

    data class CloudApp(val uri: Uri, override val name: String, val sizeBytes: Long) : Pick {
        override val key get() = "c:$uri"
        override val sourceLabel get() = "Files"
    }
}

@UnstableApi
class AppViewModel(application: Application) : AndroidViewModel(application) {
    val app = application as App
    val repo get() = app.repo

    val stack = mutableStateListOf<Screen>(Screen.Home)
    val screen: Screen get() = stack.last()

    /** Picks collected across the Add media tabs. */
    val picks = mutableStateListOf<Pick>()
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)

    private var editor: EditorController? = null

    fun editorFor(projectId: String): EditorController {
        val e = editor
        if (e != null && e.projectId == projectId) return e
        e?.release()
        return EditorController(app, projectId, viewModelScope).also { editor = it }
    }

    fun go(s: Screen) { stack += s }

    fun back(): Boolean {
        if (stack.size <= 1) return false
        val leaving = stack.removeAt(stack.size - 1)
        if (leaving is Screen.Editor && stack.none { it is Screen.Editor }) { editor?.release(); editor = null }
        if (leaving is Screen.AddMedia) {
            picks.clear()
            // A brand-new project nobody added anything to isn't worth keeping.
            val p = repo.get(leaving.projectId)
            if (!leaving.adding && p != null && p.clips.isEmpty()) repo.delete(p.id)
        }
        return true
    }

    fun home() {
        editor?.release(); editor = null
        stack.clear(); stack += Screen.Home
    }

    fun newProject() {
        val name = "Video " + SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date())
        val lang = Locale.getDefault().language.takeIf { it in setOf("en", "es", "fr", "pt", "de", "it", "hi", "ja", "ko", "zh") } ?: "auto"
        val p = repo.create(Project(name = name, captionLanguage = lang))
        picks.clear()
        go(Screen.AddMedia(p.id, adding = false))
    }

    fun openProject(id: String) = go(Screen.Editor(id))

    fun addMore(projectId: String) {
        picks.clear()
        go(Screen.AddMedia(projectId, adding = true))
    }

    fun togglePick(p: Pick) {
        val i = picks.indexOfFirst { it.key == p.key }
        if (i >= 0) picks.removeAt(i) else picks += p
    }

    fun deleteProject(id: String) = repo.delete(id)

    fun renameProject(id: String, name: String) = repo.update(id) { it.copy(name = name.ifBlank { it.name }) }

    /**
     * Adds every pick to the project's timeline. Phone videos are ready at once;
     * cloud and link videos appear right away and download in the background.
     */
    fun commitPicks(projectId: String, adding: Boolean) {
        if (picks.isEmpty() || busy) return
        busy = true
        val chosen = picks.toList()
        viewModelScope.launch {
            try {
                val ctx = getApplication<Application>()
                val newAssets = ArrayList<Asset>()
                for (pick in chosen) {
                    newAssets += when (pick) {
                        is Pick.Phone -> withContext(Dispatchers.IO) {
                            runCatching { ctx.contentResolver.takePersistableUriPermission(pick.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                            val probe = Measure.probe(ctx, pick.uri)
                            val size = Importer.nameAndSize(ctx, pick.uri).second
                            Asset(name = pick.name, origin = Origin.PHONE, uri = pick.uri.toString(), remote = pick.uri.toString(),
                                durationMs = probe.durationMs, width = probe.width, height = probe.height, sizeBytes = size, hasAudio = probe.hasAudio)
                        }
                        is Pick.Drive -> Asset(name = pick.file.name, origin = Origin.DRIVE, remote = pick.file.id, driveAccount = pick.account,
                            sizeBytes = pick.file.sizeBytes, durationMs = 0)
                        is Pick.Link -> Asset(name = pick.name, origin = Origin.LINK, remote = pick.url)
                        is Pick.CloudApp -> {
                            runCatching { ctx.contentResolver.takePersistableUriPermission(pick.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                            Asset(name = pick.name, origin = Origin.CLOUD_APP, remote = pick.uri.toString(), sizeBytes = pick.sizeBytes)
                        }
                    }
                }
                repo.update(projectId) { p ->
                    val clips = newAssets.map { ClipItem(assetId = it.id) }
                    // New videos join the current edit as it is (never an older pre-template version).
                    val base = p.copy(templateBase = null)
                    base.copy(
                        assets = base.assets + newAssets,
                        clips = base.clips + clips,
                        name = if (!adding && base.clips.isEmpty() && newAssets.size == 1) newAssets[0].name.substringBeforeLast('.') else base.name,
                    )
                }
                for (a in newAssets) {
                    if (a.ready) Jobs.enqueue(ctx, AnalyzeJob(projectId, a.id, a.name))
                    else Jobs.enqueue(ctx, DownloadJob(projectId, a.id, a.name))
                }
                picks.clear()
                // Replace the Add media screen with the editor.
                stack.removeAt(stack.size - 1)
                if (stack.lastOrNull() != Screen.Editor(projectId)) go(Screen.Editor(projectId))
            } catch (e: Throwable) {
                message = e.message ?: "Couldn't add those videos"
            } finally {
                busy = false
            }
        }
    }

    override fun onCleared() {
        editor?.release()
        super.onCleared()
    }
}
