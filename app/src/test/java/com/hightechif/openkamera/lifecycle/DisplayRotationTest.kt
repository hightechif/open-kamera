/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.lifecycle

import android.hardware.SensorManager
import android.os.Looper
import android.view.Surface
import com.hightechif.openkamera.MainActivity
import com.hightechif.openkamera.SystemOrientation
import com.hightechif.openkamera.cameracontroller.CameraController
import io.mockk.clearMocks
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Rotating a landscape phone by 180 degrees does not change the configuration, only the display.
 * Uses SDK 28, because Robolectric does not attach a display to the activity on SDK 30 and later.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "land")
class DisplayRotationTest {

    private val cameraController = mockk<CameraController>(relaxed = true)
    private val sensorManager = mockk<SensorManager>(relaxed = true)
    private lateinit var activity: MainActivity
    private lateinit var sut: OrientationLifecycleManager

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        activity.preview.cameraController = cameraController
        sut = activity.orientationLifecycleManager
        rotateTo(Surface.ROTATION_90)
    }

    @Test
    fun `rotating by 180 degrees turns the camera preview and the user interface`() {
        // Arrange
        resume()
        assertEquals(SystemOrientation.LANDSCAPE, activity.systemOrientation)

        // Act
        rotateTo(Surface.ROTATION_270)

        // Assert
        verify { cameraController.displayOrientation = 270 }
        assertEquals(SystemOrientation.REVERSE_LANDSCAPE, activity.systemOrientation)
    }

    @Test
    fun `rotating by 180 degrees is noticed when the screen also rotated while the app was paused`() {
        // Arrange
        rotateTo(Surface.ROTATION_0)
        resume()
        pause()
        rotateTo(Surface.ROTATION_90)
        resume()
        clearMocks(cameraController)

        // Act
        rotateTo(Surface.ROTATION_270)

        // Assert
        verify { cameraController.displayOrientation = 270 }
    }

    @Test
    fun `rotating by 180 degrees is ignored while the app is paused`() {
        // Arrange
        resume()
        pause()

        // Act
        rotateTo(Surface.ROTATION_270)

        // Assert
        verify(exactly = 0) { cameraController.displayOrientation = any() }
    }

    private fun resume() = sut.onResume(sensorManager, null, mockk(relaxed = true))

    private fun pause() = sut.onPause(sensorManager, mockk(relaxed = true))

    @Suppress("DEPRECATION")
    private fun rotateTo(rotation: Int) {
        shadowOf(activity.windowManager.defaultDisplay).setRotation(rotation)
        shadowOf(Looper.getMainLooper()).idle()
    }
}
