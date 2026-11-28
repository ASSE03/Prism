package com.prism.music

import android.app.Service
import android.content.Intent
import com.prism.music.download.PrismDownloadService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * #631 (1.8.9): starting [PrismDownloadService] with a null intent (system restart) or while Prism isn't visible must
 * hold downloads, stop cleanly without calling `startForeground`, and return [Service.START_NOT_STICKY].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = PrismApp::class)
class PrismDownloadServiceBackgroundTest {
    private val app get() = RuntimeEnvironment.getApplication() as PrismApp

    @Before fun setBackground() {
        app.container.visible.value = false
    }

    @After fun tearDown() {
        app.container.visible.value = false
    }

    @Test fun nullIntentWhileNotVisibleStopsWithoutForeground() {
        val controller = Robolectric.buildService(PrismDownloadService::class.java)
        val service = controller.create().get()
        val result = service.onStartCommand(null, 0, 1)
        assertEquals(Service.START_NOT_STICKY, result)
        val shadow = Shadows.shadowOf(service)
        assertTrue("service should stop itself when started in background", shadow.isStoppedBySelf)
        assertNull("must not call startForeground while app isn't visible", shadow.lastForegroundNotification)
        controller.destroy()
    }

    @Test fun nonNullIntentWhileNotVisibleStopsWithoutForeground() {
        val intent = Intent(app, PrismDownloadService::class.java)
        val controller = Robolectric.buildService(PrismDownloadService::class.java, intent)
        val service = controller.create().get()
        val result = service.onStartCommand(intent, 0, 2)
        assertEquals(Service.START_NOT_STICKY, result)
        val shadow = Shadows.shadowOf(service)
        assertTrue("service should stop itself when app isn't visible", shadow.isStoppedBySelf)
        assertNull("must not call startForeground while app isn't visible", shadow.lastForegroundNotification)
        controller.destroy()
    }
}
