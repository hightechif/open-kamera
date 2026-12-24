/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.storage

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import com.hightechif.openkamera.MyApplicationInterface
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StorageUtilsTest {

    private val photo = File("/sdcard/DCIM/OpenKamera/IMG_1.jpg")
    private val scanListener = slot<MediaScannerConnection.OnScanCompletedListener>()
    private val applicationInterface = mockk<MyApplicationInterface>(relaxed = true)
    private lateinit var sut: StorageUtils

    @Before
    fun setUp() {
        mockkStatic(MediaScannerConnection::class)
        every { MediaScannerConnection.scanFile(any(), any(), any(), capture(scanListener)) } answers { }
        val activity = Robolectric.buildActivity(Activity::class.java, Intent()).get()
        sut = StorageUtils(activity, applicationInterface)
    }

    @After
    fun tearDown() {
        unmockkStatic(MediaScannerConnection::class)
    }

    @Test
    fun `broadcastFile remembers the photo when the media scan succeeds`() {
        // Arrange
        val uri = Uri.parse("content://media/external/images/media/1")
        broadcastPhoto()

        // Act
        scanListener.captured.onScanCompleted(photo.path, uri)

        // Assert
        assertEquals(uri, sut.lastMediaScanned)
        verify(exactly = 1) { applicationInterface.scannedFile(photo, uri) }
    }

    @Test
    fun `broadcastFile does not crash when the media scan fails`() {
        // Arrange
        broadcastPhoto()

        // Act: Android passes a null uri if the file could not be scanned
        scanListener.captured.onScanCompleted(photo.path, null)

        // Assert
        assertNull(sut.lastMediaScanned)
    }

    private fun broadcastPhoto() = sut.broadcastFile(
        file = photo,
        isNewPicture = true,
        isNewVideo = false,
        setLastScanned = true,
        hasnoexifdatetime = false,
        safUri = null
    )
}
