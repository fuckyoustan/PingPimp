package org.pingpimp

import android.Manifest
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
import org.pingpimp.ui.PingPimpScreen

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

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
}

