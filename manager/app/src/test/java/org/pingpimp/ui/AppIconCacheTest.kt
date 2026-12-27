package org.pingpimp.ui

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AppIconCacheTest {
    @Test
    fun detailIconUsesRequestedResolutionAfterListIconWasCached() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val info = app.packageManager.getApplicationInfo(app.packageName, 0)
        AppIconCache.clear()
        val list = AppIconCache.loadIcon(app.packageManager, info, 60)
        val detail = AppIconCache.loadIcon(app.packageManager, info, 72)
        assertEquals(60, list.width)
        assertEquals(72, detail.width)
    }
}
