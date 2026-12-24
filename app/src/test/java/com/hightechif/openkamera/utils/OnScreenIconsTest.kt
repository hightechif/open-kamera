/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.utils

import android.os.Looper
import android.preference.PreferenceManager
import com.hightechif.openkamera.MainActivity
import com.hightechif.openkamera.preferences.PreferenceKeys
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OnScreenIconsTest {

    private val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
    private val sut = activity.mainUI.getOnScreenIcons()

    @Test
    fun `clickedCycleRaw goes through RAW, RAW only and off when clicked repeatedly`() {
        // Act
        val chosen = List(4) {
            sut.clickedCycleRaw()
            shadowOf(Looper.getMainLooper()).idle()
            PreferenceManager.getDefaultSharedPreferences(activity)
                .getString(PreferenceKeys.RAW_PREFERENCE_KEY, null)
        }

        // Assert
        assertEquals(
            listOf("preference_raw_yes", "preference_raw_only", "preference_raw_no", "preference_raw_yes"),
            chosen
        )
    }

    @Test
    fun `clickedCycleRaw updates the RAW state on screen when RAW is turned on and off`() {
        // Act
        val shown = List(3) {
            sut.clickedCycleRaw()
            val expected = it != 2
            awaitRawState(expected)
            activity.cameraViewModel.uiState.value.isRawEnabled
        }

        // Assert
        assertEquals(listOf(true, true, false), shown)
    }

    private fun awaitRawState(expected: Boolean) {
        // the settings flow delivers the change from a background thread
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (activity.cameraViewModel.uiState.value.isRawEnabled == expected) return
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
    }
}
