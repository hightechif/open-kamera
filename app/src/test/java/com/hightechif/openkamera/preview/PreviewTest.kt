/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.preview

import android.graphics.Rect
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.os.Looper
import android.preference.PreferenceManager
import android.view.MotionEvent
import com.hightechif.openkamera.MainActivity
import com.hightechif.openkamera.cameracontroller.CameraController
import com.hightechif.openkamera.preferences.PreferenceKeys
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensorManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.PI

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PreviewTest {

    private lateinit var activity: MainActivity
    private lateinit var sut: Preview

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        sut = activity.preview
    }

    @Test
    fun `geoDirection returns the direction the camera faces in radians`() {
        // Arrange: upright phone, back camera facing east, so magnetic north is on its left (-X)
        assertFalse(sut.hasGeoDirection())

        // Act
        repeat(60) {
            sut.onAccelerometerSensorChanged(sensorEvent(Sensor.TYPE_ACCELEROMETER, 0f, 9.81f, 0f))
            sut.onMagneticSensorChanged(sensorEvent(Sensor.TYPE_MAGNETIC_FIELD, -22f, -40f, 0f))
        }

        // Assert
        assertTrue(sut.hasGeoDirection())
        assertEquals(PI / 2, sut.geoDirection, 0.02)
    }

    @Test
    fun `setFocusPref selects continuous focus for photos when no focus was ever chosen`() {
        // Arrange
        openCameraWithFocusModes()

        // Act
        sut.setFocusPref(false)

        // Assert
        assertEquals("focus_mode_continuous_picture", sut.currentFocusValue)
    }

    @Test
    fun `setFocusPref selects continuous focus for video when no focus was ever chosen`() {
        // Arrange
        openCameraWithFocusModes()
        setField("isVideo", true)

        // Act
        sut.setFocusPref(false)

        // Assert
        assertEquals("focus_mode_continuous_video", sut.currentFocusValue)
    }

    @Test
    fun `setFocusPref keeps the focus the user chose`() {
        // Arrange
        openCameraWithFocusModes()
        PreferenceManager.getDefaultSharedPreferences(activity).edit()
            .putString(PreferenceKeys.getFocusPreferenceKey(0, false), "focus_mode_auto").commit()

        // Act
        sut.setFocusPref(false)

        // Assert
        assertEquals("focus_mode_auto", sut.currentFocusValue)
    }

    @Test
    fun `onDestroy returns as soon as the camera is released when the camera is still closing`() {
        // Arrange: the release only finishes once onDestroy is running
        val destroying = CountDownLatch(1)
        val released = AtomicBoolean()
        val camera = mockk<CameraController>(relaxed = true)
        every { camera.release() } answers {
            destroying.await(10, TimeUnit.SECONDS)
            Thread.sleep(50)
            released.set(true)
        }
        sut.cameraController = camera
        sut.onPause()
        val releaseTrigger = thread { Thread.sleep(50); destroying.countDown() }

        // Act
        val start = System.nanoTime()
        sut.onDestroy()
        val blockedMs = (System.nanoTime() - start) / 1_000_000

        // Assert
        releaseTrigger.join()
        assertTrue("onDestroy must wait for the camera to be released", released.get())
        assertTrue("onDestroy blocked the main thread for $blockedMs ms", blockedMs < 2000)
    }

    @Test
    fun `onPause releases the camera once and finishes closing when the app stays alive`() {
        // Arrange
        val camera = mockk<CameraController>(relaxed = true)
        sut.cameraController = camera

        // Act
        sut.onPause()
        verify(timeout = 5000) { camera.release() }
        // even if the release was immediate, closing must not finish inside onPause
        assertEquals(
            CameraOpenState.CAMERAOPENSTATE_CLOSING,
            sut.cameraCaptureStateMachine.openState
        )
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (sut.closeCameraJob != null && System.nanoTime() < deadline) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idle()
        }

        // Assert
        verify(exactly = 1) { camera.release() }
        assertEquals(
            CameraOpenState.CAMERAOPENSTATE_CLOSED,
            sut.cameraCaptureStateMachine.openState
        )
    }

    @Test
    fun `repeat interval is measured from the start of the last photo`() {
        // Arrange
        val pictures = openCameraForRepeatedPhotos(intervalSeconds = "10")
        val start = System.currentTimeMillis()
        sut.takePicturePressed(photoSnapshot = false, continuousFastBurst = false)

        // Act: taking the photo takes 600 ms
        Thread.sleep(600)
        pictures.single().onCompleted()

        // Assert
        assertTrue(sut.isOnTimer)
        assertEquals(10_000.0, (sut.timerEndTime - start).toDouble(), 300.0)
    }

    @Test
    fun `repeat takes the next photo at once when the last one took longer than the interval`() {
        // Arrange
        val pictures = openCameraForRepeatedPhotos(intervalSeconds = "0.5")
        sut.takePicturePressed(photoSnapshot = false, continuousFastBurst = false)

        // Act
        Thread.sleep(600)
        pictures.single().onCompleted()

        // Assert
        assertEquals(2, pictures.size)
    }

    @Test
    fun `repeat takes the next photo at once when there is no interval`() {
        // Arrange
        val pictures = openCameraForRepeatedPhotos(intervalSeconds = "0")
        sut.takePicturePressed(photoSnapshot = false, continuousFastBurst = false)

        // Act
        pictures.single().onCompleted()

        // Assert
        assertEquals(2, pictures.size)
    }

    @Test
    fun `tapping the preview focuses on a twentieth of its width and height around the finger`() {
        // Arrange
        val focusAreas = openCameraForTapToFocus()

        // Act
        tap(750f, 500f)

        // Assert: camera coordinates go from -1000 to 1000
        assertEquals(Rect(450, -50, 550, 50), focusAreas.single().rect)
    }

    @Test
    fun `tapping a corner of the preview focuses on an area of the same size inside the picture`() {
        // Arrange
        val focusAreas = openCameraForTapToFocus()

        // Act
        tap(0f, 0f)

        // Assert
        assertEquals(Rect(-1000, -1000, -900, -900), focusAreas.single().rect)
    }

    /** Shows a 1000 x 1000 pixel preview; returns the areas the camera is told to focus on. */
    private fun openCameraForTapToFocus(): List<CameraController.Area> {
        val focusAreas = mutableListOf<CameraController.Area>()
        val camera = mockk<CameraController>(relaxed = true)
        every { camera.setFocusAndMeteringArea(any()) } answers { focusAreas += firstArg<List<CameraController.Area>>(); true }
        sut.cameraController = camera
        sut.startCameraPreview()
        sut.view.layout(0, 0, 1000, 1000)
        return focusAreas
    }

    private fun tap(x: Float, y: Float) {
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            sut.touchEvent(MotionEvent.obtain(0L, 0L, action, x, y, 0))
        }
    }

    /** Returns the callbacks of the photos requested from the camera. */
    private fun openCameraForRepeatedPhotos(intervalSeconds: String): List<CameraController.PictureCallback> {
        val pictures = mutableListOf<CameraController.PictureCallback>()
        val camera = mockk<CameraController>(relaxed = true)
        every { camera.takePicture(capture(pictures), any()) } answers { }
        sut.cameraController = camera
        setField("hasSurface", true)
        PreferenceManager.getDefaultSharedPreferences(activity).edit()
            .putString(PreferenceKeys.REPEAT_MODE_PREFERENCE_KEY, "3")
            .putString(PreferenceKeys.REPEAT_INTERVAL_PREFERENCE_KEY, intervalSeconds)
            .commit()
        return pictures
    }

    private fun openCameraWithFocusModes() {
        sut.cameraController = mockk(relaxed = true)
        setField(
            "supportedFocusValues",
            listOf("focus_mode_auto", "focus_mode_continuous_picture", "focus_mode_continuous_video")
        )
    }

    private fun sensorEvent(type: Int, x: Float, y: Float, z: Float): SensorEvent =
        ShadowSensorManager.createSensorEvent(3, type).apply {
            values[0] = x
            values[1] = y
            values[2] = z
        }

    private fun setField(name: String, value: Any?) =
        Preview::class.java.getDeclaredField(name).apply { isAccessible = true }.set(sut, value)
}
