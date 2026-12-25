/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera

import com.hightechif.openkamera.cameracontroller.CameraController.Facing
import com.hightechif.openkamera.cameracontroller.CameraControllerManager
import com.hightechif.openkamera.preview.CameraOpenState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** The camera menu. Uses SDK 28, because Robolectric does not attach a display to the activity on SDK 30 and later. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MultiCameraMenuTest {

    private val cameras = mockk<CameraControllerManager>(relaxed = true)
    private lateinit var sut: MainActivity

    @Before
    fun setUp() {
        sut = Robolectric.buildActivity(MainActivity::class.java).create().start().visible().get()
        every { cameras.numberOfCameras } returns 2
        every { cameras.getFacing(any()) } returns Facing.FACING_BACK
        every { cameras.getDescription(any(), any()) } returns "Back camera"
        sut.preview.cameraControllerManager = cameras
        ShadowDialog.reset()
    }

    @Test
    fun `clickedSwitchMultiCamera does not touch the cameras while a camera is opening`() {
        // Arrange
        sut.preview.cameraCaptureStateMachine.setOpenState(CameraOpenState.CAMERAOPENSTATE_OPENING)

        // Act
        sut.clickedSwitchMultiCamera(null)

        // Assert: Android can block these calls until the camera is open, which froze the app
        verify(exactly = 0) { cameras.getDescription(any(), any()) }
        assertNull(ShadowDialog.getLatestDialog())
    }

    @Test
    fun `clickedSwitchMultiCamera shows the camera menu when the camera is open`() {
        // Arrange
        sut.preview.cameraCaptureStateMachine.setOpenState(CameraOpenState.CAMERAOPENSTATE_OPENED)

        // Act
        sut.clickedSwitchMultiCamera(null)

        // Assert
        assertNotNull(ShadowDialog.getLatestDialog())
    }
}
