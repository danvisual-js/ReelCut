package com.reelcut.app.data

import android.content.Context
import com.reelcut.app.model.Analysis
import com.reelcut.app.model.Project
import kotlinx.serialization.json.Json
import java.io.File

private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** Projects and per-asset analysis, saved as JSON in the app's private storage. */
class ProjectStore(context: Context) {
    private val projectsDir = File(context.filesDir, "projects").apply { mkdirs() }
    private val analysisDir = File(context.filesDir, "analysis").apply { mkdirs() }
    val mediaDir = File(context.filesDir, "media").apply { mkdirs() }
    val musicDir = File(context.filesDir, "music").apply { mkdirs() }

    fun list(): List<Project> = projectsDir.listFiles { f -> f.extension == "json" }.orEmpty()
        .mapNotNull { runCatching { json.decodeFromString<Project>(it.readText()) }.getOrNull() }
        .sortedByDescending { it.updatedAt }

    fun load(id: String): Project? = runCatching {
        json.decodeFromString<Project>(File(projectsDir, "$id.json").readText())
    }.getOrNull()

    @Synchronized
    fun save(project: Project) {
        val tmp = File(projectsDir, "${project.id}.json.tmp")
        tmp.writeText(json.encodeToString(Project.serializer(), project))
        tmp.renameTo(File(projectsDir, "${project.id}.json"))
    }

    /** Deletes the project and any downloaded media no other project uses. */
    fun delete(id: String) {
        val project = load(id)
        File(projectsDir, "$id.json").delete()
        val stillUsed = list().flatMap { p -> p.assets.map { it.uri } }.toSet()
        project?.assets?.forEach { a ->
            if (a.uri.startsWith("file:") && a.uri !in stillUsed) {
                val f = File(a.uri.removePrefix("file://"))
                if (f.path.startsWith(mediaDir.path)) f.delete()
                File(analysisDir, "${a.id}.json").delete()
            }
        }
    }

    fun loadAnalysis(assetId: String): Analysis? = runCatching {
        json.decodeFromString<Analysis>(File(analysisDir, "$assetId.json").readText())
    }.getOrNull()

    @Synchronized
    fun saveAnalysis(assetId: String, analysis: Analysis) {
        File(analysisDir, "$assetId.json").writeText(json.encodeToString(Analysis.serializer(), analysis))
    }
}

/** Small settings: Claude key, the Google accounts added for Drive. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("reelcut", Context.MODE_PRIVATE)

    var claudeKey: String
        get() = sp.getString("claude_key", "") ?: ""
        set(v) = sp.edit().putString("claude_key", v.trim()).apply()

    var driveAccounts: List<String>
        get() = sp.getString("drive_accounts", "")!!.split('\n').filter { it.isNotBlank() }
        set(v) = sp.edit().putString("drive_accounts", v.distinct().joinToString("\n")).apply()

    var driveAccount: String
        get() = sp.getString("drive_account", "") ?: ""
        set(v) = sp.edit().putString("drive_account", v).apply()
}
