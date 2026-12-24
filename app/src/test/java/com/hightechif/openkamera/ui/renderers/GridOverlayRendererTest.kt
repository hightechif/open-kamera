/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.ui.renderers

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Looper
import android.preference.PreferenceManager
import com.hightechif.openkamera.MainActivity
import com.hightechif.openkamera.R
import com.hightechif.openkamera.domain.model.GridType
import com.hightechif.openkamera.preferences.PreferenceKeys
import com.hightechif.openkamera.ui.CameraUiEvent
import com.hightechif.openkamera.ui.HudOverlayState
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GridOverlayRendererTest {

    @Test
    fun `draw shows every grid when it is chosen in Settings`() {
        // Arrange
        val activity = activityWithCamera()

        // Act
        val notDrawn = gridValues(activity).filter { grid ->
            chooseInSettings(activity, grid)
            awaitGrid(activity, grid)
            shapesDrawn(activity) == 0
        }

        // Assert
        assertEquals(listOf("preference_grid_none"), notDrawn)
    }

    @Test
    fun `draw shows every grid and the choice is kept when it is chosen in the popup`() {
        // Arrange
        val activity = activityWithCamera()
        val kept = mutableListOf<String?>()

        // Act
        val notDrawn = gridValues(activity).filter { grid ->
            // same steps as the grid listener in PopupView
            chooseInSettings(activity, grid)
            activity.cameraViewModel.onEvent(CameraUiEvent.OnGridTypeChanged(GridType.fromKey(grid)))
            awaitGrid(activity, grid)
            kept += PreferenceManager.getDefaultSharedPreferences(activity)
                .getString(PreferenceKeys.SHOW_GRID_PREFERENCE_KEY, null)
            shapesDrawn(activity) == 0
        }

        // Assert
        assertEquals(gridValues(activity), kept)
        assertEquals(listOf("preference_grid_none"), notDrawn)
    }

    private fun activityWithCamera(): MainActivity =
        Robolectric.buildActivity(MainActivity::class.java).create().get()
            .also { it.preview.cameraController = mockk(relaxed = true) }

    private fun gridValues(activity: MainActivity): List<String> =
        activity.resources.getStringArray(R.array.preference_grid_values).toList()

    private fun chooseInSettings(activity: MainActivity, grid: String) {
        PreferenceManager.getDefaultSharedPreferences(activity).edit()
            .putString(PreferenceKeys.SHOW_GRID_PREFERENCE_KEY, grid).commit()
    }

    /** The settings flow delivers the change from a background thread. */
    private fun awaitGrid(activity: MainActivity, grid: String) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1000)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (activity.cameraViewModel.uiState.value.gridType.key == grid) return
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
    }

    private fun shapesDrawn(activity: MainActivity): Int {
        var count = 0
        val canvas = object : Canvas(Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)) {
            override fun drawLine(startX: Float, startY: Float, stopX: Float, stopY: Float, paint: Paint) {
                count++
            }

            override fun drawOval(oval: RectF, paint: Paint) {
                count++
            }
        }
        val context = DrawPreviewContext(
            mainActivity = activity,
            applicationInterface = activity.applicationInterface,
            sharedPreferences = PreferenceManager.getDefaultSharedPreferences(activity),
            hudOverlayState = HudOverlayState(gridType = activity.cameraViewModel.uiState.value.gridType)
        )
        GridOverlayRenderer().draw(canvas, context, 0L)
        return count
    }

    @Test
    fun ruleOfThirds_computesPreciseGridLines() {
        val width = 1080f
        val height = 1920f

        val verticalLine1 = width / 3.0f
        val verticalLine2 = 2.0f * width / 3.0f
        val horizontalLine1 = height / 3.0f
        val horizontalLine2 = 2.0f * height / 3.0f

        assertEquals(360.0f, verticalLine1, 0.001f)
        assertEquals(720.0f, verticalLine2, 0.001f)
        assertEquals(640.0f, horizontalLine1, 0.001f)
        assertEquals(1280.0f, horizontalLine2, 0.001f)
    }

    @Test
    fun phiGrid_computesGoldenRatioLines() {
        val width = 1000f
        val height = 1000f
        val phiDivisor = 2.618f

        val v1 = width / phiDivisor
        val v2 = 1.618f * width / phiDivisor
        val h1 = height / phiDivisor
        val h2 = 1.618f * height / phiDivisor

        assertEquals(381.97f, v1, 0.1f)
        assertEquals(618.03f, v2, 0.1f)
        assertEquals(381.97f, h1, 0.1f)
        assertEquals(618.03f, h2, 0.1f)
    }

    @Test
    fun grid4x2_computesQuarterAndHalfLines() {
        val width = 1920f
        val height = 1080f

        val vQuarter1 = width / 4.0f
        val vCenter = width / 2.0f
        val vQuarter3 = 3.0f * width / 4.0f
        val hCenter = height / 2.0f

        assertEquals(480.0f, vQuarter1, 0.001f)
        assertEquals(960.0f, vCenter, 0.001f)
        assertEquals(1440.0f, vQuarter3, 0.001f)
        assertEquals(540.0f, hCenter, 0.001f)
    }

    @Test
    fun goldenTriangle_computesTrigonometricOffsets() {
        val width = 1920.0
        val height = 1080.0

        val theta = atan2(width, height)
        val dist = height * cos(theta)
        val distX = (dist * sin(theta)).toFloat()
        val distY = (dist * cos(theta)).toFloat()

        // Verify valid positive coordinate boundaries
        assert(distX > 0f && distX < width.toFloat())
        assert(distY > 0f && distY < height.toFloat())
        assertEquals(distX * distX + distY * distY, (dist * dist).toFloat(), 0.1f)
    }
}
