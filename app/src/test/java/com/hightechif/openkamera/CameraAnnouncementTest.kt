/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera

import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import com.hightechif.openkamera.cameracontroller.CameraControllerManager
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAccessibilityManager

/**
 * What a screen reader such as TalkBack says about the camera in use.
 * Uses SDK 28, because Robolectric does not attach a display to the activity on SDK 30 and later.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CameraAnnouncementTest {

    private lateinit var accessibility: ShadowAccessibilityManager
    private lateinit var controller: ActivityController<MainActivity>
    private lateinit var sut: MainActivity

    @Before
    fun setUp() {
        accessibility = shadowOf(
            RuntimeEnvironment.getApplication().getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        )
        accessibility.setEnabled(true)
        controller = Robolectric.buildActivity(MainActivity::class.java).create().start().visible()
        sut = controller.get()
        val cameras = mockk<CameraControllerManager>(relaxed = true)
        every { cameras.numberOfCameras } returns 2
        every { cameras.getDescription(any(), 0) } returns "Back camera"
        every { cameras.getDescription(any(), 1) } returns "Front camera"
        every { cameras.getDescription(null, any(), "5", true, false) } returns "Back camera, ultra-wide"
        sut.preview.cameraControllerManager = cameras
    }

    @Test
    fun `userSwitchToCamera announces the new camera`() {
        // Act
        sut.userSwitchToCamera(1, null)

        // Assert
        assertEquals(listOf("Front camera ID 1"), announcements())
    }

    @Test
    fun `userSwitchToCamera announces the lens when a physical camera is chosen`() {
        // Act
        sut.userSwitchToCamera(0, "5")

        // Assert
        assertEquals(listOf("Back camera, ultra-wide Lens 5"), announcements())
    }

    @Test
    fun `userSwitchToCamera announces nothing when the camera has no description`() {
        // Arrange
        every { sut.preview.cameraControllerManager.getDescription(any(), 1) } returns null

        // Act
        sut.userSwitchToCamera(1, null)

        // Assert
        assertEquals(emptyList<String>(), announcements())
    }

    @Test
    fun `resuming announces the camera in use`() {
        // Act
        controller.resume()

        // Assert
        assertEquals(listOf("Back camera ID 0"), announcements())
    }

    @Suppress("DEPRECATION")
    private fun announcements() = accessibility.sentAccessibilityEvents
        .filter { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }
        .map { it.text.joinToString() }
}
