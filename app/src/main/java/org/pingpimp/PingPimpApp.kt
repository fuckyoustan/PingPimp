package org.pingpimp

import android.app.Application
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import java.io.File
import org.pingpimp.root.Scripts
import org.pingpimp.root.SuShell
import org.pingpimp.tweaks.SettingsStore
import org.pingpimp.tweaks.TweakEngine
import org.pingpimp.tweaks.TweakLog

class PingPimpApp : Application(), ImageLoaderFactory {
    val shell: SuShell by lazy { SuShell() }

    val engine: TweakEngine by lazy {
        TweakEngine(this, shell, Scripts(this, shell), SettingsStore(this), TweakLog(File(filesDir, "pingpimp.log")))
    }

    /**
     * The app's shared Coil loader. Its only customer is the home banner:
     * the custom banner flow accepts .gif files, and this loader carries the
     * decoders that play them - the platform ImageDecoder on API 28+ and
     * Coil's software GIF decoder below that (minSdk is 26). Every still
     * format keeps decoding through the default components, so nothing
     * else changes for PNG/JPG/WebP banners.
     */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .components {
                if (Build.VERSION.SDK_INT >= 28) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            .build()
}
