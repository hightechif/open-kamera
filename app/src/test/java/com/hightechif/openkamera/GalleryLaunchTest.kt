/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import io.mockk.every
import io.mockk.spyk
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which gallery app opens when the user taps the thumbnail, and what happens when one refuses. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GalleryLaunchTest {

    private val photo = Uri.parse("content://media/external/images/media/1")
    private val refusals = HashMap<String, RuntimeException>()
    private val opened = ArrayList<String>()
    private lateinit var sut: MainActivity

    @Before
    fun setUp() {
        sut = spyk(Robolectric.buildActivity(MainActivity::class.java).create().get())
        every { sut.startActivity(any()) } answers {
            val action = firstArg<Intent>().action!!
            refusals[action]?.let { throw it }
            opened += action
        }
    }

    @Test
    fun `openGallery opens the next gallery when the first one is not allowed`() {
        // Arrange
        refusals[LEGACY_REVIEW] = SecurityException("Permission Denial")

        // Act
        sut.openGallery(photo)

        // Assert
        assertEquals(listOf(MediaStore.ACTION_REVIEW), opened)
    }

    @Test
    fun `openGallery falls back to any viewer when no gallery is allowed`() {
        // Arrange
        refusals[LEGACY_REVIEW] = ActivityNotFoundException()
        refusals[MediaStore.ACTION_REVIEW] = SecurityException("Permission Denial")

        // Act
        sut.openGallery(photo)

        // Assert
        assertEquals(listOf(Intent.ACTION_VIEW), opened)
    }

    @Test
    fun `openGallery opens only the first gallery when it is allowed`() {
        // Act
        sut.openGallery(photo)

        // Assert
        assertEquals(listOf(LEGACY_REVIEW), opened)
    }

    private companion object {
        const val LEGACY_REVIEW = "com.android.camera.action.REVIEW"
    }
}
