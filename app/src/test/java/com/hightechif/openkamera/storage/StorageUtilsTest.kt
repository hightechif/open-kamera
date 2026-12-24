/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.storage

import android.app.Activity
import android.app.Application
import android.content.ContentResolver
import android.content.ContextWrapper
import android.content.Intent
import android.database.MatrixCursor
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.MediaStore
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
import org.robolectric.RuntimeEnvironment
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

    @Test
    fun `latestMedia returns the photo in the save folder when another folder has a newer video`() {
        // Arrange
        val sut = storageUtilsWith(
            MediaFile("IMG_1.jpg", date = 1000, inSaveFolder = true),
            MediaFile("other_app_video.mp4", date = 2000, inSaveFolder = false)
        )

        // Act and assert
        assertEquals("IMG_1.jpg", sut.latestMedia?.filename)
    }

    @Test
    fun `latestMedia returns the video in the save folder when another folder has a newer photo`() {
        // Arrange
        val sut = storageUtilsWith(
            MediaFile("VID_1.mp4", date = 1000, inSaveFolder = true),
            MediaFile("other_app_photo.jpg", date = 2000, inSaveFolder = false)
        )

        // Act and assert
        assertEquals("VID_1.mp4", sut.latestMedia?.filename)
    }

    @Test
    fun `latestMedia returns the newest file when photo and video are both in the save folder`() {
        // Arrange
        val sut = storageUtilsWith(
            MediaFile("IMG_1.jpg", date = 1000, inSaveFolder = true),
            MediaFile("VID_2.mp4", date = 2000, inSaveFolder = true)
        )

        // Act and assert
        assertEquals("VID_2.mp4", sut.latestMedia?.filename)
    }

    @Test
    fun `latestMedia returns the newest file elsewhere when the save folder is empty`() {
        // Arrange
        val sut = storageUtilsWith(
            MediaFile("other_app_photo.jpg", date = 1000, inSaveFolder = false),
            MediaFile("other_app_video.mp4", date = 2000, inSaveFolder = false)
        )

        // Act and assert
        assertEquals("other_app_video.mp4", sut.latestMedia?.filename)
    }

    private class MediaFile(val name: String, val date: Long, val inSaveFolder: Boolean) {
        val isVideo = name.endsWith(".mp4")
    }

    /** A media store that supports the two queries of [StorageUtils]: the save folder, or any folder. */
    private fun storageUtilsWith(vararg files: MediaFile): StorageUtils {
        val resolver = mockk<ContentResolver>()
        every { resolver.query(any(), any(), any(), any(), any()) } answers {
            val videos = firstArg<Uri>().path!!.contains("video")
            val onlySaveFolder = thirdArg<String?>().orEmpty().contains(MediaStore.MediaColumns.BUCKET_ID)
            val columns = secondArg<Array<String>>()
            MatrixCursor(columns).apply {
                files.filter { it.isVideo == videos && (it.inSaveFolder || !onlySaveFolder) }
                    .sortedByDescending { it.date }
                    .forEach { file ->
                        addRow(columns.map { column ->
                            when (column) {
                                MediaStore.MediaColumns._ID -> file.date
                                MediaStore.MediaColumns.DATE_TAKEN -> file.date
                                MediaStore.MediaColumns.DISPLAY_NAME -> file.name
                                else -> 0
                            }
                        })
                    }
            }
        }
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getContentResolver() = resolver
        }
        return StorageUtils(context, applicationInterface)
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
