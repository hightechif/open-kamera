/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Original Java implementation: Copyright (C) 2013–2026 Mark Harman
 * Kotlin conversion & development: Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.lifecycle

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.hardware.display.DisplayManager.DisplayListener
import android.os.Build
import android.util.Log
import android.view.OrientationEventListener
import com.hightechif.openkamera.MainActivity
import com.hightechif.openkamera.sensors.MagneticSensor
import com.hightechif.openkamera.utils.MyDebug
import com.hightechif.openkamera.LOCK_TO_LANDSCAPE
import kotlin.math.abs

/**
 * Coordinates physical device orientation tracking, display rotation change listening,
 * and accelerometer/magnetic sensor registration.
 */
class OrientationLifecycleManager(private val mainActivity: MainActivity) {

    private var orientationEventListener: OrientationEventListener? = null
    private var displayListener: DisplayListener? = null

    val accelerometerListener: SensorEventListener = object : SensorEventListener {
        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}

        override fun onSensorChanged(event: SensorEvent) {
            mainActivity.preview.onAccelerometerSensorChanged(event)
        }
    }

    fun initOrientationListener() {
        if (LOCK_TO_LANDSCAPE) {
            orientationEventListener = object : OrientationEventListener(mainActivity) {
                override fun onOrientationChanged(orientation: Int) {
                    mainActivity.mainUI.onOrientationChanged(orientation)
                }
            }
        }
    }

    fun onResume(sensorManager: SensorManager, accelerometerSensor: Sensor?, magneticSensor: MagneticSensor) {
        registerDisplayListener()
        if (accelerometerSensor != null) {
            sensorManager.registerListener(
                accelerometerListener,
                accelerometerSensor,
                SensorManager.SENSOR_DELAY_NORMAL
            )
        }
        magneticSensor.registerMagneticListener(sensorManager)
        orientationEventListener?.enable()
    }

    fun onPause(sensorManager: SensorManager, magneticSensor: MagneticSensor) {
        unregisterDisplayListener()
        sensorManager.unregisterListener(accelerometerListener)
        magneticSensor.unregisterMagneticListener(sensorManager)
        orientationEventListener?.disable()
    }

    /**
     * Needed to handle 180 degree rotations, such as between landscape and reverse landscape, as
     * the configuration doesn't change for those. Other rotations are handled in
     * [MainActivity.onConfigurationChanged].
     */
    private fun registerDisplayListener() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            if (displayListener == null) {
                displayListener = object : DisplayListener {
                    private var oldRotation = getDisplayRotation()

                    override fun onDisplayAdded(displayId: Int) {}
                    override fun onDisplayRemoved(displayId: Int) {}
                    override fun onDisplayChanged(displayId: Int) {
                        val newRotation = getDisplayRotation()
                        // rotations are the Surface.ROTATION_* constants, in steps of 90 degrees
                        if (abs(newRotation - oldRotation) == 2) {
                            if (MyDebug.LOG) Log.d(TAG, "display rotated by 180 degrees from $oldRotation to $newRotation")
                            mainActivity.onSystemOrientationChanged()
                        }
                        oldRotation = newRotation
                    }
                }
            }
            val displayManager = mainActivity.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            displayManager?.registerDisplayListener(displayListener, null)
        }
    }

    private fun unregisterDisplayListener() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && displayListener != null) {
            val displayManager = mainActivity.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            displayManager?.unregisterDisplayListener(displayListener)
            // the next listener must start from the rotation at that time
            displayListener = null
        }
    }

    @Suppress("DEPRECATION")
    fun getDisplayRotation(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            mainActivity.display?.rotation ?: 0
        } else {
            mainActivity.windowManager.defaultDisplay.rotation
        }
    }

    companion object {
        private const val TAG = "OrientationLifecycle"
    }
}
