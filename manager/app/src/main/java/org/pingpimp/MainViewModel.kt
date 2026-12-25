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
import org.json.JSONObject
import org.pingpimp.tweaks.parseIpv6Check
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.pingpimp.merge.Engine
import org.pingpimp.merge.MergeVpnService
import org.pingpimp.tweaks.AppRule
import org.pingpimp.tweaks.BannerStore
import org.pingpimp.tweaks.Ipv6CheckResult
import org.pingpimp.tweaks.Ipv6Mode
import org.pingpimp.tweaks.Language
import org.pingpimp.tweaks.LogStatus
import org.pingpimp.tweaks.Preset
import org.pingpimp.tweaks.Toggle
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
    private val manager = app as PingPimpApp
    private val remote = manager.remote
    private val daemon = manager.daemon
    private val store = manager.store
    private val log = store.log

    val config = store.config
    val status = remote.status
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
            daemon.connected.collectLatest { connected ->
                remote.disconnect()
                if (!connected) {
                    if (_root.value == RootState.CHECKING) kotlinx.coroutines.delay(1500)
                    _root.value = RootState.MISSING
                    return@collectLatest
                }
                while (!withContext(Dispatchers.IO) { remote.refresh() }) {
                    _root.value = RootState.MISSING
                    kotlinx.coroutines.delay(10_000)
                }
                _root.value = RootState.GRANTED
                ensureTcpLoaded()
                withContext(Dispatchers.IO) {
                    daemon.events.collect { if (it.type == "state") remote.event(it.body) }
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
                _tcp.value = remote.diagnostic("tcp")?.lineSequence()
                    ?.firstOrNull { it.startsWith("V /proc/sys/net/ipv4/tcp_available_congestion_control ") }
                    ?.substringAfter("control ")?.split(Regex("\\s+"))?.filter { it.isNotBlank() }.orEmpty()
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
        val ok = withContext(Dispatchers.IO) { remote.refresh() }
        _root.value = if (ok) RootState.GRANTED else RootState.MISSING
        if (ok) ensureTcpLoaded()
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

    private fun edit(action: suspend () -> Boolean) = viewModelScope.launch {
        if (uninstalling.value) return@launch
        val ok = withContext(Dispatchers.IO) { action() }
        if (!ok) android.widget.Toast.makeText(getApplication(),
            if (status.value.ready) R.string.tweak_failed else R.string.install_magisk_module,
            android.widget.Toast.LENGTH_LONG).show()
    }
    private fun set(key: String, value: Any) = edit { remote.update(JSONObject().put(key, value)) }
    fun setPreset(p: Preset) = set("preset", p.id)
    fun setToggle(t: Toggle, on: Boolean) = set(t.key, on)
    fun setIpv6Mode(mode: Ipv6Mode) = set("ipv6Mode", mode.id)
    fun setTcp(algo: String) = set("tcpAlgo", algo)
    fun setAutoMode(on: Boolean) = set("auto", on)
    fun setDns(manual: String? = null, wifi: String? = null, mobile: String? = null) =
        edit { remote.update(JSONObject().put("dnsManual", manual).put("dnsWifi", wifi).put("dnsMobile", mobile)) }
    fun setAppRule(rule: AppRule, pkg: String, on: Boolean) = edit { remote.appRule(rule, pkg, on) }

    fun runIpv6Check() {
        if (_ipv6Check.value.phase == Ipv6CheckPhase.RUNNING) return
        _ipv6Check.value = _ipv6Check.value.copy(phase = Ipv6CheckPhase.RUNNING)
        viewModelScope.launch {
            val result = parseIpv6Check(remote.diagnostic("ipv6check").orEmpty())
            _ipv6Check.value = Ipv6CheckUi(phase = Ipv6CheckPhase.DONE, result = result)
        }
    }

    fun setRunInBackground(on: Boolean) = set("res", on)
    fun applyNow() = edit { remote.applyNow() }
    fun importPreferences() = edit { remote.importPreferences() }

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

    suspend fun restoreBeforeUninstall(): UninstallRestoreResult = withContext(Dispatchers.IO) {
        if (!status.value.ready) return@withContext UninstallRestoreResult.ROOT_REQUIRED
        if (!uninstalling.compareAndSet(false, true)) return@withContext UninstallRestoreResult.STOP_FAILED
        try {
            stopAndRestore()
        } finally {
            uninstalling.value = false
        }
    }

    private suspend fun stopAndRestore(): UninstallRestoreResult {
        if (!MergeVpnService.stopAndWait(getApplication())) return UninstallRestoreResult.STOP_FAILED
        return if (remote.remove()) UninstallRestoreResult.SUCCESS else UninstallRestoreResult.RESTORE_FAILED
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
        val text = log.exportText()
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
                log.add("Save log failed: ${e.javaClass.simpleName}: ${e.message}", LogStatus.FAILED)
                null
            }
        } else {
            try {
                val dir = context.getExternalFilesDir(null) ?: return@withContext null
                val file = File(dir, "PingPimp.log")
                file.writeText(text)
                file.absolutePath
            } catch (e: Exception) {
                log.add("Save log failed: ${e.javaClass.simpleName}: ${e.message}", LogStatus.FAILED)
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
                    out.write(log.exportText().toByteArray())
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
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(log.exportText().toByteArray()) } != null
        } catch (e: Exception) {
            log.add("Save log failed: ${e.javaClass.simpleName}: ${e.message}", LogStatus.FAILED)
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
            file.writeText(log.exportText())
            file
        } catch (e: Exception) {
            log.add("Share log failed: ${e.javaClass.simpleName}: ${e.message}", LogStatus.FAILED)
            null
        }
    }
}
