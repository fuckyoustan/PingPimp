package org.pingpimp

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.pingpimp.merge.Engine
import org.pingpimp.merge.MergeVpnService
import org.pingpimp.tweaks.AppRule
import org.pingpimp.tweaks.BannerStore
import org.pingpimp.tweaks.Language
import org.pingpimp.tweaks.Preset
import org.pingpimp.tweaks.Toggle
import org.pingpimp.tweaks.TweakService
import java.io.File

data class AppEntry(
    val packageName: String,
    val label: String,
    val system: Boolean,
    val info: ApplicationInfo?,
)

enum class RootState { CHECKING, GRANTED, MISSING }

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val engine = (app as PingPimpApp).engine
    private val store = engine.store

    val config = store.config
    val status = engine.status
    val log = engine.log.lines
    val mergePhase = Engine.phase
    val mergeStats = Engine.stats
    val evenSplit = Engine.evenSplit
    val useAllNetworks = Engine.useAllNetworks
    val autoPause = Engine.autoPause
    val startOnBoot = Engine.startOnBoot

    private val _root = MutableStateFlow(RootState.CHECKING)
    val root: StateFlow<RootState> = _root.asStateFlow()

    private val _tcp = MutableStateFlow<List<String>>(emptyList())
    val availableTcp: StateFlow<List<String>> = _tcp.asStateFlow()

    private val _apps = MutableStateFlow<List<AppEntry>>(emptyList())
    val apps: StateFlow<List<AppEntry>> = _apps.asStateFlow()

    private val _appsLoaded = MutableStateFlow(false)
    val appsLoaded: StateFlow<Boolean> = _appsLoaded.asStateFlow()

    init {
        Engine.loadSettings(app)
        viewModelScope.launch {
            val ok = engine.hasRoot()
            _root.value = if (ok) RootState.GRANTED else RootState.MISSING
            if (ok) {
                _tcp.value = engine.availableTcp()
                if (config.value.runInBackground) TweakService.start(app)
            }
        }
        viewModelScope.launch {
            _apps.value = loadApps()
            _appsLoaded.value = true
        }
    }

    private suspend fun loadApps(): List<AppEntry> = withContext(Dispatchers.IO) {
        val pm = getApplication<Application>().packageManager
        pm.getInstalledApplications(0)
            .map {
                AppEntry(
                    packageName = it.packageName,
                    label = it.loadLabel(pm).toString(),
                    system = (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                    info = it,
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    /** Re-runs the root check; used by the Root card on the Home tab. */
    fun recheckRoot() = viewModelScope.launch {
        if (_root.value == RootState.CHECKING) return@launch
        _root.value = RootState.CHECKING
        val ok = engine.hasRoot()
        _root.value = if (ok) RootState.GRANTED else RootState.MISSING
        if (ok && _tcp.value.isEmpty()) _tcp.value = engine.availableTcp()
    }

    fun setPreset(p: Preset) = viewModelScope.launch { engine.setPreset(p) }
    fun setToggle(t: Toggle, on: Boolean) = viewModelScope.launch { engine.setToggle(t, on) }
    fun setTcp(algo: String) = viewModelScope.launch { engine.setTcp(algo) }
    fun setAutoMode(on: Boolean) = viewModelScope.launch { engine.setAutoMode(on) }
    fun setDns(manual: String? = null, wifi: String? = null, mobile: String? = null) =
        viewModelScope.launch { engine.setDns(manual, wifi, mobile) }
    fun setAppRule(rule: AppRule, pkg: String, on: Boolean) = viewModelScope.launch { engine.setAppRule(rule, pkg, on) }

    fun setRunInBackground(on: Boolean) {
        store.update { it.copy(runInBackground = on) }
        val app = getApplication<Application>()
        if (on) TweakService.start(app) else TweakService.stop(app)
    }

    fun setTheme(mode: org.pingpimp.tweaks.ThemeMode) = store.update { it.copy(theme = mode) }
    fun setDynamicColor(on: Boolean) = store.update { it.copy(dynamicColor = on) }

    /** Switches the app language; on API 33+ the system recreates the activity. */
    fun setLanguage(tag: String) {
        store.update { it.copy(language = tag) }
        Language.apply(getApplication(), tag)
    }

    fun setFloatingNav(on: Boolean) = store.update { it.copy(floatingNav = on) }

    /** Copies the picked image into the banner store and points the config at it. */
    suspend fun setCustomBanner(context: Context, uri: android.net.Uri, ext: String?): BannerStore.Result =
        withContext(Dispatchers.IO) {
            if (ext == null || ext.lowercase() !in BannerStore.EXTENSIONS) return@withContext BannerStore.Result.BAD_FORMAT
            val result = BannerStore.save(context, uri, ext.lowercase())
            if (result == BannerStore.Result.OK) {
                store.update { it.copy(customBanner = "custom_banner.${ext.lowercase()}") }
            }
            result
        }

    /** Drops the custom banner and returns the home banner to the default. */
    fun resetCustomBanner(context: Context) {
        BannerStore.clear(context)
        store.update { it.copy(customBanner = "") }
    }

    fun startMerge() = MergeVpnService.start(getApplication())
    fun stopMerge() = MergeVpnService.stop(getApplication())
    fun setEvenSplit(on: Boolean) = Engine.setEvenSplit(getApplication(), on)
    fun setUseAllNetworks(on: Boolean) = Engine.setUseAllNetworks(getApplication(), on)
    fun setAutoPause(on: Boolean) = Engine.setAutoPause(getApplication(), on)
    fun setStartOnBoot(on: Boolean) = Engine.setStartOnBoot(getApplication(), on)
    fun setLimit(name: String, mbps: Double) = Engine.setLimit(getApplication(), name, mbps)

    fun exportLog(): String = engine.log.exportText()
    fun clearLog() = engine.log.clear()

    /**
     * Writes the log file where the user can grab it: the shared Download
     * folder on API 29+, otherwise the app's external files dir. Returns the
     * display path of the saved file, or null when the write failed. Same
     * one-shot semantics as the WebUI "Save Log" button: no realtime view.
     */
    suspend fun saveLog(context: Context): String? = withContext(Dispatchers.IO) {
        val text = engine.log.exportText()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = context.contentResolver
                // Replace any earlier export so the file is always Download/PingPimp.log.
                resolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.MediaColumns._ID),
                    "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                    arrayOf(Environment.DIRECTORY_DOWNLOADS + "/", "PingPimp.log"),
                    null,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(0)
                        resolver.delete(
                            MediaStore.Downloads.EXTERNAL_CONTENT_URI.buildUpon().appendPath(id.toString()).build(),
                            null,
                            null,
                        )
                    }
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "PingPimp.log")
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext null
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(text.toByteArray())
                    out.flush()
                } ?: return@withContext null
                "${Environment.DIRECTORY_DOWNLOADS}/PingPimp.log"
            } else {
                val dir = context.getExternalFilesDir(null) ?: return@withContext null
                val file = File(dir, "PingPimp.log")
                file.writeText(text)
                file.absolutePath
            }
        } catch (e: Exception) {
            null
        }
    }
}
