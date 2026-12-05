package org.pingpimp

import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Build
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.memory.MemoryCache
import java.io.File
import org.pingpimp.root.NativeTweak
import org.pingpimp.root.Scripts
import org.pingpimp.root.SuShell
import org.pingpimp.tweaks.SettingsStore
import org.pingpimp.tweaks.TweakEngine
import org.pingpimp.tweaks.TweakLog

class PingPimpApp : Application(), ImageLoaderFactory {
    val shell: SuShell by lazy { SuShell() }

    /** The Rust tweak binary; null-outs itself on devices where it cannot run. */
    val native: NativeTweak by lazy { NativeTweak(this, shell) }

    val engine: TweakEngine by lazy {
        TweakEngine(this, shell, native, Scripts(this, shell, native), SettingsStore(this), TweakLog(File(filesDir, "pingpimp.log")))
    }

    /**
     * Shared Coil loader for the home banner. The default memory cache can take
     * a quarter of the app heap; banners are only 180dp tall, so a fixed 10 MB
     * cap is plenty and leaves the rest to the tuning service. The instance is
     * kept nullable so memory cleanup never creates it on first app stop.
     */
    private var imageLoader: ImageLoader? = null

    @Synchronized
    override fun newImageLoader(): ImageLoader = imageLoader ?: ImageLoader.Builder(this)
        .memoryCache {
            MemoryCache.Builder(this@PingPimpApp)
                .maxSizeBytes(10 * 1024 * 1024)
                .build()
        }
        .components {
            if (Build.VERSION.SDK_INT >= 28) {
                add(ImageDecoderDecoder.Factory())
            } else {
                add(GifDecoder.Factory())
            }
        }
        .build()
        .also { imageLoader = it }

    /** Drops decoded banners while the UI is in the background. */
    fun clearImageMemoryCache() {
        synchronized(this) { imageLoader }?.memoryCache?.clear()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // The activity already clears the icon cache in onStop; touching it
        // here would load the Compose graphics classes in a service-only
        // process that never opened the UI.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            clearImageMemoryCache()
        }
    }
}
