/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.ui.renderers

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorEventListener
import android.os.Looper
import android.preference.PreferenceManager
import com.hightechif.openkamera.MainActivity
import com.hightechif.openkamera.preferences.PreferenceKeys
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensorManager
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HorizonAngleOverlayRendererTest {

    @Test
    fun `draw highlights the level line when the phone is level in portrait`() {
        assertTrue(isLevelLineHighlighted(rollDegrees = 0.0, deviceOrientation = 0))
    }

    @Test
    fun `draw highlights the level line when the phone is level in landscape`() {
        assertTrue(isLevelLineHighlighted(rollDegrees = 270.0, deviceOrientation = 270))
        assertTrue(isLevelLineHighlighted(rollDegrees = 90.0, deviceOrientation = 90))
    }

    @Test
    fun `draw does not highlight the level line when the phone is tilted`() {
        assertFalse(isLevelLineHighlighted(rollDegrees = 5.0, deviceOrientation = 0))
        assertFalse(isLevelLineHighlighted(rollDegrees = 275.0, deviceOrientation = 270))
    }

    @Test
    fun `draw uses the calibrated angle to decide if the phone is level`() {
        assertTrue(isLevelLineHighlighted(rollDegrees = 5.0, deviceOrientation = 0, calibration = 5.0f))
        assertFalse(isLevelLineHighlighted(rollDegrees = 0.0, deviceOrientation = 0, calibration = 5.0f))
    }

    @Test
    fun `draw puts the line of the direction the camera faces in the centre`() {
        // Upright phone. Magnetic north is on its left (-X) when facing east, and on its right when facing west
        assertEquals("90\u00B0", directionInCentre(magneticX = -22f))
        assertEquals("270\u00B0", directionInCentre(magneticX = 22f))
    }

    /** Returns the label of the compass line that is closest to the centre of the preview. */
    private fun directionInCentre(magneticX: Float): String? {
        // Arrange
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        activity.preview.cameraController = mockk(relaxed = true)
        setPreviewField(activity, "previewW", 1440)
        setPreviewField(activity, "previewH", 1080)
        // the defaults when a camera is opened
        setPreviewField(activity, "viewAngleX", 55.0f)
        setPreviewField(activity, "viewAngleY", 43.0f)
        val preferences = PreferenceManager.getDefaultSharedPreferences(activity)
        preferences.edit().putBoolean(PreferenceKeys.SHOW_GEO_DIRECTION_LINES_PREFERENCE_KEY, true).commit()
        val accelerometer = ShadowSensorManager.createSensorEvent(3, Sensor.TYPE_ACCELEROMETER)
        accelerometer.values[1] = 9.81f
        val magnetic = ShadowSensorManager.createSensorEvent(3, Sensor.TYPE_MAGNETIC_FIELD)
        magnetic.values[0] = magneticX
        magnetic.values[1] = -40f
        val sensorRepository = activity.sensorRepository as SensorEventListener
        repeat(60) { // the direction is smoothed
            activity.preview.onMagneticSensorChanged(magnetic)
            activity.preview.onAccelerometerSensorChanged(accelerometer)
            sensorRepository.onSensorChanged(magnetic)
            sensorRepository.onSensorChanged(accelerometer)
        }
        shadowOf(Looper.getMainLooper()).idle()

        // Act
        val labels = mutableMapOf<String, Float>()
        val canvas = object : Canvas(Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)) {
            override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
                labels[text] = x
            }
        }
        val context = DrawPreviewContext(activity, activity.applicationInterface, preferences)
        HorizonAngleOverlayRenderer().draw(canvas, context, 0L)
        return labels.minByOrNull { (_, x) -> abs(x - canvas.width / 2f) }?.key
    }

    private fun setPreviewField(activity: MainActivity, name: String, value: Any) =
        activity.preview.javaClass.getDeclaredField(name).apply { isAccessible = true }
            .set(activity.preview, value)

    private fun isLevelLineHighlighted(
        rollDegrees: Double,
        deviceOrientation: Int,
        calibration: Float = 0.0f
    ): Boolean {
        // Arrange
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        activity.preview.cameraController = mockk(relaxed = true)
        val preferences = PreferenceManager.getDefaultSharedPreferences(activity)
        preferences.edit()
            .putBoolean(PreferenceKeys.SHOW_ANGLE_LINE_PREFERENCE_KEY, true)
            .putString(PreferenceKeys.SHOW_ANGLE_HIGHLIGHT_COLOR_PREFERENCE_KEY, "#ff0000")
            .putFloat(PreferenceKeys.CALIBRATED_LEVEL_ANGLE_PREFERENCE_KEY, calibration)
            .commit()
        setPreviewField(activity, "currentOrientation", deviceOrientation)
        val event = ShadowSensorManager.createSensorEvent(3, Sensor.TYPE_ACCELEROMETER)
        event.values[0] = (-9.81 * sin(Math.toRadians(rollDegrees))).toFloat()
        event.values[1] = (9.81 * cos(Math.toRadians(rollDegrees))).toFloat()
        // both listeners get every accelerometer event on a phone
        activity.preview.onAccelerometerSensorChanged(event)
        (activity.sensorRepository as SensorEventListener).onSensorChanged(event)
        shadowOf(Looper.getMainLooper()).idle()

        // Act
        val colors = mutableSetOf<Int>()
        val canvas = object : Canvas(Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)) {
            override fun drawRoundRect(rect: RectF, rx: Float, ry: Float, paint: Paint) {
                colors += paint.color or Color.BLACK
            }
        }
        val context = DrawPreviewContext(activity, activity.applicationInterface, preferences)
        HorizonAngleOverlayRenderer().draw(canvas, context, 0L)

        // The line is drawn in one colour only
        assertTrue("unexpected colours $colors", colors == setOf(Color.RED) || colors == setOf(Color.WHITE))
        return colors == setOf(Color.RED)
    }

    @Test
    fun levelAngle_toleranceEvaluation() {
        val tolerance = RendererUtils.CLOSE_LEVEL_ANGLE

        fun isLevel(angle: Double): Boolean = abs(angle) <= tolerance

        assertTrue(isLevel(0.0))
        assertTrue(isLevel(0.5))
        assertTrue(isLevel(-0.99))
        assertTrue(isLevel(1.0))
        assertFalse(isLevel(1.01))
        assertFalse(isLevel(-1.5))
    }

    @Test
    fun pitchAngle_stepLinesComputation() {
        val minAngle = -15
        val maxAngle = 15
        val step = 5

        val angles = (minAngle..maxAngle step step).toList()
        assertEquals(listOf(-15, -10, -5, 0, 5, 10, 15), angles)
    }

    @Test
    fun pitchAnglePixelOffset_scalesWithFov() {
        val previewHeight = 1080
        val viewAngleY = 50.0 // Degrees vertical FOV
        val pitchAngle = 5.0 // Degrees

        val pixelOffset = (pitchAngle / viewAngleY) * previewHeight
        assertEquals(108.0, pixelOffset, 0.01)
    }
}
