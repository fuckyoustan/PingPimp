package org.pingpimp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import org.pingpimp.merge.Engine
import org.pingpimp.theme.PingPimpTheme
import org.pingpimp.tweaks.Language
import org.pingpimp.ui.AppIconCache
import org.pingpimp.ui.PingPimpScreen

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    /** Applies the saved language before the first layout (API < 33). */
    override fun attachBaseContext(newBase: Context) {
        val tag = newBase.getSharedPreferences("pingpimp", Context.MODE_PRIVATE)
            .getString("language", Language.SYSTEM) ?: Language.SYSTEM
        super.attachBaseContext(Language.wrap(newBase, tag))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
        setContent {
            val config by vm.config.collectAsState()
            val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
                if (r.resultCode == RESULT_OK) vm.startMerge()
            }
            PingPimpTheme(mode = config.theme, dynamicColor = config.dynamicColor) {
                PingPimpScreen(
                    vm = vm,
                    onToggleMerge = {
                        if (Engine.phase.value != Engine.Phase.OFF) {
                            vm.stopMerge()
                        } else {
                            val intent = VpnService.prepare(this)
                            if (intent == null) vm.startMerge() else consent.launch(intent)
                        }
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.onHostStarted()
    }

    override fun onStop() {
        vm.onHostStopped()
        // The foreground tuning service keeps running, so drop UI-only caches
        // the moment the window is no longer visible.
        AppIconCache.clear()
        (application as PingPimpApp).clearImageMemoryCache()
        super.onStop()
    }
}

