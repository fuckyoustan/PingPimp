package org.pingpimp

import android.app.Application
import java.io.File
import org.pingpimp.root.Scripts
import org.pingpimp.root.SuShell
import org.pingpimp.tweaks.SettingsStore
import org.pingpimp.tweaks.TweakEngine
import org.pingpimp.tweaks.TweakLog

class PingPimpApp : Application() {
    val shell: SuShell by lazy { SuShell() }

    val engine: TweakEngine by lazy {
        TweakEngine(this, shell, Scripts(this, shell), SettingsStore(this), TweakLog(File(filesDir, "pingpimp.log")))
    }
}
