package org.pingpimp.tweaks

import android.net.Uri
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BannerStoreTest {
    @Test fun failedReplacementPreservesPreviousBanner() {
        val context = RuntimeEnvironment.getApplication()
        BannerStore.clear(context)
        val old = File(context.filesDir, "banners/custom_banner.png").apply { writeText("previous") }
        val missing = File(context.cacheDir, "missing-banner").apply { delete() }
        assertEquals(BannerStore.Result.FAILED, BannerStore.save(context, Uri.fromFile(missing), "png"))
        assertEquals("previous", old.readText())
    }

    @Test fun oversizedReplacementPreservesPreviousBanner() {
        val context = RuntimeEnvironment.getApplication()
        BannerStore.clear(context)
        val old = File(context.filesDir, "banners/custom_banner.png").apply { writeText("previous") }
        val oversized = File(context.cacheDir, "oversized-banner").apply {
            outputStream().use { out -> repeat(81) { out.write(ByteArray(65536)) } }
        }
        assertEquals(BannerStore.Result.TOO_LARGE, BannerStore.save(context, Uri.fromFile(oversized), "png"))
        assertEquals("previous", old.readText())
    }

    @Test fun configuredNameCannotReadOutsideBannerDirectory() {
        val context = RuntimeEnvironment.getApplication()
        File(context.filesDir, "private-file").writeText("private")
        assertNull(BannerStore.currentFile(context, "../private-file"))
    }
}
