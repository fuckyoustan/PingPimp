package org.pingpimp

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import org.pingpimp.ipc.DaemonException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.pingpimp.merge.Engine
import org.pingpimp.merge.MergeVpnService
import org.pingpimp.tweaks.AppRule
import org.pingpimp.tweaks.AppClassifier
import org.pingpimp.tweaks.daemonConfig
import org.pingpimp.tweaks.BannerStore
import org.pingpimp.tweaks.Ipv6CheckResult
import org.pingpimp.tweaks.Ipv6Mode
import org.pingpimp.tweaks.Language
import org.pingpimp.tweaks.LogStatus
import org.pingpimp.tweaks.Preset
import org.pingpimp.tweaks.Toggle
import org.pingpimp.tweaks.TweakService
import java.io.File
import java.text.Collator
import java.util.Locale

data class AppEntry(
    val packageName: String,
    val label: String,
    val system: Boolean,
    val info: ApplicationInfo?,
    // AZenith's search keys: label and package are folded once at load so the
    // per-keystroke filter never lowercases the whole list again.
    val searchLabel: String = label.lowercase(Locale.getDefault()),
    val searchPackage: String = packageName.lowercase(Locale.getDefault()),
)

enum class RootState { CHECKING, GRANTED, MISSING }

enum class UninstallRestoreResult { SUCCESS, ROOT_REQUIRED, STOP_FAILED, RESTORE_FAILED }

/** What the IPv6 check card on the Tweaks tab shows. */
enum class Ipv6CheckPhase { IDLE, RUNNING, DONE }

data class Ipv6CheckUi(
    val phase: Ipv6CheckPhase = Ipv6CheckPhase.IDLE,
    val result: Ipv6CheckResult? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val engine = (app as PingPimpApp).engine
    private val daemon = (app as PingPimpApp).daemon
    private val store = engine.store

    val config = store.config
    val status = engine.status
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

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _ipv6Check = MutableStateFlow(Ipv6CheckUi())
    val ipv6Check: StateFlow<Ipv6CheckUi> = _ipv6Check.asStateFlow()
    private val uninstalling = MutableStateFlow(false)

    init {
        // Preferences only: the merge engine is loaded by MergeVpnService
        // when the VPN actually starts, not on every app launch.
        Engine.loadPrefs(app)
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(daemon.connected, uninstalling) { connected, stopping ->
                if (stopping) null else connected
            }.collectLatest { connected ->
                if (connected == null) return@collectLatest
                if (!connected) kotlinx.coroutines.delay(if (_root.value == RootState.GRANTED) 30_000L else 1500L)
                val ok = connected && engine.hasRoot()
                _root.value = if (ok) RootState.GRANTED else RootState.MISSING
                if (ok) {
                    ensureTcpLoaded()
                    withContext(Dispatchers.IO) { syncDaemon(app) }
                }
            }
        }
    }

    private suspend fun syncDaemon(app: Application) {
        while (!uninstalling.value) {
            try {
                engine.reconcile(daemon.request("status"))
                break
            } catch (_: DaemonException) { kotlinx.coroutines.delay(5000) }
        }
        withContext(Dispatchers.Main) {
            if (!uninstalling.value && config.value.runInBackground && hostStarted) TweakService.start(app)
        }
        val classes by lazy {
            val classifier = AppClassifier(app)
            app.packageManager.getInstalledApplications(0).associate { it.packageName to classifier.classify(it.packageName) }
                .filterValues { it != Preset.DEFAULT }
        }
        config.collectLatest { current ->
            val payload = current.daemonConfig(if (current.autoMode) classes else emptyMap())
            while (!uninstalling.value) {
                try {
                    daemon.request("config", payload)
                    break
                } catch (e: DaemonException) {
                    engine.log.add("Daemon config failed (${e.exit})", LogStatus.FAILED)
                    if (e.exit == 64 || e.exit == 127) break
                    kotlinx.coroutines.delay(5000)
                }
            }
        }
    }

    private var tcpLoading = false
    private var appsJob: Job? = null
    private var appsScreenVisible = false
    private var hostStarted = false

    /** Loads the TCP algorithms the first time the Tweaks tab asks for them. */
    fun ensureTcpLoaded() {
        if (_tcp.value.isNotEmpty() || tcpLoading) return
        tcpLoading = true
        viewModelScope.launch {
            try {
                _tcp.value = engine.availableTcp()
            } finally {
                tcpLoading = false
            }
        }
    }

    /** Enumerates installed apps only when the Apps tab is actually visible. */
    fun ensureAppsLoaded() {
        if (!hostStarted || _appsLoaded.value || appsJob?.isActive == true) return
        appsJob = viewModelScope.launch {
            _apps.value = loadApps()
            _appsLoaded.value = true
        }
    }

    /** Tracks whether Apps is on screen, so its large list can be dropped on stop. */
    fun setAppsScreenVisible(visible: Boolean) {
        appsScreenVisible = visible
        if (visible) ensureAppsLoaded()
    }

    /** Called when the activity stops: free the app list and icons the daemon does not need. */
    fun onHostStopped() {
        hostStarted = false
        // Let the daemon drop to its cheaper background cadence even if the
        // screen stays on (the user switched to another app).
        engine.setHostVisible(false)
        // An in-flight enumeration must not repopulate the list after it clears.
        appsJob?.cancel()
        appsJob = null
        if (!_appsLoaded.value) return
        _apps.value = emptyList()
        _appsLoaded.value = false
    }

    /** Called when the activity starts again; the Apps tab reloads on demand. */
    fun onHostStarted() {
        hostStarted = true
        if (!uninstalling.value && _root.value == RootState.GRANTED && config.value.runInBackground) {
            TweakService.start(getApplication())
        }
        engine.setHostVisible(true)
        if (appsScreenVisible) ensureAppsLoaded()
    }

    private suspend fun loadApps(): List<AppEntry> = withContext(Dispatchers.IO) {
        val pm = getApplication<Application>().packageManager
        // One getInstalledApplications pass is enough: label, icon and the
        // FLAG_SYSTEM bit all live on ApplicationInfo. GET_META_DATA used to
        // inflate every package with metadata the Apps tab never reads.
        val collator = Collator.getInstance(Locale.getDefault())
        pm.getInstalledApplications(0)
            .map { ai ->
                AppEntry(
                    packageName = ai.packageName,
                    label = ai.loadLabel(pm).toString(),
                    system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                    info = ai,
                )
            }
            .sortedWith(compareBy(collator) { it.label })
    }

    /** Re-runs the root check; used by the Root card on the Home tab. */
    fun recheckRoot() = viewModelScope.launch {
        if (_root.value == RootState.CHECKING) return@launch
        _root.value = RootState.CHECKING
        val ok = engine.hasRoot()
        _root.value = if (ok) RootState.GRANTED else RootState.MISSING
        if (ok) {
            ensureTcpLoaded()
            if (config.value.runInBackground) TweakService.start(getApplication())
        }
    }

    /**
     * Pull-to-refresh on the Apps tab, AZenith's forceRefresh path: the whole
     * list is re-enumerated under the isRefreshing flag, so freshly installed
     * or removed packages show up. A concurrent pull is ignored rather than
     * queued.
     */
    fun refreshApps() {
        if (!hostStarted || _isRefreshing.value) return
        _isRefreshing.value = true
        appsJob?.cancel()
        appsJob = viewModelScope.launch {
            try {
                _apps.value = loadApps()
                _appsLoaded.value = true
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun setPreset(p: Preset) = viewModelScope.launch { engine.setPreset(p) }
    fun setToggle(t: Toggle, on: Boolean) = viewModelScope.launch { engine.setToggle(t, on) }
    fun setIpv6Mode(mode: Ipv6Mode) = viewModelScope.launch { engine.setIpv6Mode(mode) }
    fun setTcp(algo: String) = viewModelScope.launch { engine.setTcp(algo) }
    fun setAutoMode(on: Boolean) = viewModelScope.launch { engine.setAutoMode(on) }
    fun setDns(manual: String? = null, wifi: String? = null, mobile: String? = null) =
        viewModelScope.launch { engine.setDns(manual, wifi, mobile) }
    fun setAppRule(rule: AppRule, pkg: String, on: Boolean) = viewModelScope.launch { engine.setAppRule(rule, pkg, on) }

    /**
     * Runs the native IPv6 diagnostic for the Tweaks tab's check card. A
     * second tap while one is in flight is ignored, not queued: the card
     * keeps its RUNNING look until the shell round-trip returns.
     */
    fun runIpv6Check() {
        if (_ipv6Check.value.phase == Ipv6CheckPhase.RUNNING) return
        _ipv6Check.value = _ipv6Check.value.copy(phase = Ipv6CheckPhase.RUNNING)
        viewModelScope.launch {
            val result = engine.runIpv6Check()
            _ipv6Check.value = Ipv6CheckUi(phase = Ipv6CheckPhase.DONE, result = result)
        }
    }

    fun setRunInBackground(on: Boolean) {
        store.update { it.copy(runInBackground = on) }
        val app = getApplication<Application>()
        if (on) TweakService.start(app) else TweakService.stop(app)
    }

    /** Hides (or restores) the daemon's silent status notification while it runs. */
    fun setHideNotification(on: Boolean) {
        store.update { it.copy(hideNotification = on) }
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

    /** Root-gated shutdown, limited restore and package-manager uninstall. */
    suspend fun restoreBeforeUninstall(): UninstallRestoreResult = withContext(Dispatchers.IO) {
        if (!engine.hasRoot()) return@withContext UninstallRestoreResult.ROOT_REQUIRED
        if (!uninstalling.compareAndSet(false, true)) return@withContext UninstallRestoreResult.STOP_FAILED
        try {
            stopAndRestore()
        } finally {
            uninstalling.value = false
        }
    }

    private suspend fun stopAndRestore(): UninstallRestoreResult {
        if (!TweakService.stopAndWait(getApplication())) return UninstallRestoreResult.STOP_FAILED
        if (!MergeVpnService.stopAndWait(getApplication())) return UninstallRestoreResult.STOP_FAILED
        try {
            daemon.awaitDaemon(10_000L)
            daemon.request("ping", timeoutMs = 10_000L)
        } catch (_: DaemonException) {
            return UninstallRestoreResult.STOP_FAILED
        }
        if (!engine.restoreForUninstall()) return UninstallRestoreResult.RESTORE_FAILED
        return if (!engine.uninstallSelf()) UninstallRestoreResult.RESTORE_FAILED else UninstallRestoreResult.SUCCESS
    }
    fun setEvenSplit(on: Boolean) = Engine.setEvenSplit(getApplication(), on)
    fun setUseAllNetworks(on: Boolean) = Engine.setUseAllNetworks(getApplication(), on)
    fun setAutoPause(on: Boolean) = Engine.setAutoPause(getApplication(), on)
    fun setStartOnBoot(on: Boolean) = Engine.setStartOnBoot(getApplication(), on)
    fun setLimit(name: String, mbps: Double) {
        if (!mbps.isFinite() || mbps < 0.0) return
        Engine.setLimit(getApplication(), name, mbps)
    }

    /**
     * Writes the log where the user can grab it: the shared Download folder
     * on API 29+ via MediaStore (pending-file protocol), the app's external
     * files dir on older Androids. Returns the display path, or null when the
     * write failed — the caller then offers the system save dialog, so the
     * log is never lost to a picky MediaProvider.
     */
    suspend fun saveLog(context: Context): String? = withContext(Dispatchers.IO) {
        val text = engine.log.exportText()
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                downloadUri(context, "PingPimp.log")?.let {
                    return@withContext "${Environment.DIRECTORY_DOWNLOADS}/PingPimp.log"
                }
                // The canonical name may be wedged (owned by another app or a
                // stale pending row): fall back to a fresh timestamped name.
                val stamped = "PingPimp-${System.currentTimeMillis()}.log"
                downloadUri(context, stamped)?.let {
                    return@withContext "${Environment.DIRECTORY_DOWNLOADS}/$stamped"
                }
                null
            } catch (e: Exception) {
                engine.log.add("Save log failed: ${e.javaClass.simpleName}: ${e.message}", LogStatus.FAILED)
                null
            }
        } else {
            try {
                val dir = context.getExternalFilesDir(null) ?: return@withContext null
                val file = File(dir, "PingPimp.log")
                file.writeText(text)
                file.absolutePath
            } catch (e: Exception) {
                engine.log.add("Save log failed: ${e.javaClass.simpleName}: ${e.message}", LogStatus.FAILED)
                null
            }
        }
    }

    /**
     * Inserts [name] into the shared Download collection, writes the export
     * while the row is still pending (so no scanner races the write), then
     * publishes it. Replaces our own earlier export of the same name first.
     * Returns the finished URI, or null if this device's MediaProvider
     * refuses the write for any reason.
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun downloadUri(context: Context, name: String): Uri? {
        val resolver = context.contentResolver
        // Replace our own earlier export; foreign files with the same name
        // are left alone and the system renames ours instead.
        runCatching {
            resolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                arrayOf(Environment.DIRECTORY_DOWNLOADS + "/", name),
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
        }
        return runCatching {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/x-log")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
            val written = runCatching {
                resolver.openOutputStream(uri)?.use { out ->
                    out.write(engine.log.exportText().toByteArray())
                    out.flush()
                } != null
            }.getOrDefault(false)
            if (written) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                uri
            } else {
                resolver.delete(uri, null, null)
                null
            }
        }.getOrNull()
    }

    /** Writes the export into a URI the system save dialog handed back. */
    suspend fun writeLogTo(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        try {
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(engine.log.exportText().toByteArray()) } != null
        } catch (e: Exception) {
            engine.log.add("Save log failed: ${e.javaClass.simpleName}: ${e.message}", LogStatus.FAILED)
            false
        }
    }

    /** A display name for a URI the system save dialog returned. */
    suspend fun savedName(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment ?: "PingPimp.log"
    }

    /** Copies the export into the cache so it can be shared as a file attachment. */
    suspend fun prepareSharedLog(context: Context): File? = withContext(Dispatchers.IO) {
        try {
            val dir = File(context.cacheDir, "shared").apply { mkdirs() }
            val file = File(dir, "PingPimp.log")
            file.writeText(engine.log.exportText())
            file
        } catch (e: Exception) {
            engine.log.add("Share log failed: ${e.javaClass.simpleName}: ${e.message}", LogStatus.FAILED)
            null
        }
    }
}
