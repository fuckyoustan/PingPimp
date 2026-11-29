package org.pingpimp

import android.app.Application
import java.io.File
import org.pingpimp.root.Scripts
import org.pingpimp.root.SuShell
import org.pingpimp.tweaks.SettingsStore
import org.pingpimp.tweaks.TweakEngine
import org.pingpimp.tweaks.TweakLog

class PingPimpApp : Application() {
    val engine: TweakEngine by lazy {
        val shell = SuShell()
        val store = SettingsStore(this)
        val log = TweakLog(File(filesDir, "pingpimp.log"))
        TweakEngine(this, shell, Scripts(this, shell), store, log)
    }
}
