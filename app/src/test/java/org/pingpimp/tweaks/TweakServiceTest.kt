package org.pingpimp.tweaks

import android.app.Application
import android.content.Intent
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertEquals
import android.app.Service
import kotlinx.coroutines.Job
import org.junit.Test
import org.junit.runner.RunWith
import org.pingpimp.PingPimpApp
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = PingPimpApp::class)
class TweakServiceTest {
    @Test
    fun queuedExplicitStartSurvivesAnOlderStop() {
        val controller = Robolectric.buildService(TweakService::class.java).create()
        val service = controller.get()
        val app = service.application
        val daemon = Job()
        val notifications = Job()
        try {
            // Keep privileged work outside this lifecycle test.
            for ((name, value) in listOf("job" to daemon, "notifyJob" to notifications)) {
                TweakService::class.java.getDeclaredField(name).apply { isAccessible = true }.set(service, value)
            }
            TweakService.stop(app)
            TweakService.start(app)
            val stopped = shadowOf(app).nextStartedService
            val started = shadowOf(app).nextStartedService
            service.onStartCommand(stopped, 0, 1)
            assertEquals(Service.START_STICKY, service.onStartCommand(started, 0, 2))
            assertNotNull(shadowOf(service).lastForegroundNotification)
        } finally {
            daemon.cancel()
            notifications.cancel()
            controller.destroy()
            TweakService::class.java.getDeclaredField("stopRequested").apply { isAccessible = true }.setBoolean(null, false)
        }
    }

    @Test
    fun explicitStopDoesNotRestartDaemonWhenTaskIsRemoved() {
        val controller = Robolectric.buildService(TweakService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(Intent().setAction(TweakService.ACTION_STOP), 0, 1)
            // A stopped service must not enter launchDaemon, which requires PingPimpApp.
            service.onTaskRemoved(null)
        } finally {
            controller.destroy()
            TweakService::class.java.getDeclaredField("stopRequested")
                .apply { isAccessible = true }
                .setBoolean(null, false)
        }
    }

    @Test
    fun hiddenNotificationKeepsServiceInForegroundOnSupportedAndroidVersions() {
        val controller = Robolectric.buildService(TweakService::class.java).create()
        val service = controller.get()
        try {
            // Exercise notification promotion without launching the privileged daemon.
            TweakService::class.java.getDeclaredMethod("hideNotification")
                .apply { isAccessible = true }
                .invoke(service)
            assertNotNull(shadowOf(service).lastForegroundNotification)
        } finally {
            controller.destroy()
        }
    }
}
