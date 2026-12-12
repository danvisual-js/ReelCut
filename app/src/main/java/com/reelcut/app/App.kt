package com.reelcut.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.reelcut.app.data.Prefs
import com.reelcut.app.data.ProjectStore
import com.reelcut.app.model.Analysis
import com.reelcut.app.model.Project
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class App : Application() {
    lateinit var store: ProjectStore
        private set
    lateinit var prefs: Prefs
        private set
    lateinit var repo: Repo
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        store = ProjectStore(this)
        prefs = Prefs(this)
        repo = Repo(store)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_WORK, "Rendering & downloads", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, "Finished videos", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    companion object {
        const val CHANNEL_WORK = "work"
        const val CHANNEL_DONE = "done"
        lateinit var instance: App
            private set
    }
}

/**
 * The single source of truth for projects and analysis, shared by the screens and
 * the background service so neither overwrites the other's changes.
 */
class Repo(private val store: ProjectStore) {
    private val _projects = MutableStateFlow(store.list().associateBy { it.id })
    val projects: StateFlow<Map<String, Project>> = _projects.asStateFlow()

    private val _analyses = MutableStateFlow<Map<String, Analysis>>(emptyMap())
    val analyses: StateFlow<Map<String, Analysis>> = _analyses.asStateFlow()

    fun get(id: String): Project? = _projects.value[id]

    @Synchronized
    fun update(id: String, touch: Boolean = true, change: (Project) -> Project): Project? {
        val current = _projects.value[id] ?: return null
        val next = change(current).let { if (touch) it.copy(updatedAt = System.currentTimeMillis()) else it }
        if (next == current) return current
        _projects.update { it + (id to next) }
        store.save(next)
        return next
    }

    @Synchronized
    fun create(project: Project): Project {
        _projects.update { it + (project.id to project) }
        store.save(project)
        return project
    }

    @Synchronized
    fun delete(id: String) {
        _projects.update { it - id }
        store.delete(id)
    }

    fun analysis(assetId: String): Analysis? =
        _analyses.value[assetId] ?: store.loadAnalysis(assetId)?.also { a -> _analyses.update { it + (assetId to a) } }

    /** Loads saved analysis for these assets into memory. */
    fun warm(assetIds: Collection<String>) {
        val missing = assetIds.filter { it !in _analyses.value }
        if (missing.isEmpty()) return
        val loaded = missing.mapNotNull { id -> store.loadAnalysis(id)?.let { id to it } }
        if (loaded.isNotEmpty()) _analyses.update { it + loaded }
    }

    @Synchronized
    fun updateAnalysis(assetId: String, change: (Analysis) -> Analysis) {
        val next = change(analysis(assetId) ?: Analysis())
        _analyses.update { it + (assetId to next) }
        store.saveAnalysis(assetId, next)
    }
}
