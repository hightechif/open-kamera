/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.storage

import android.app.Application
import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import com.hightechif.openkamera.MainActivity
import com.hightechif.openkamera.MyApplicationInterface
import com.hightechif.openkamera.R
import com.hightechif.openkamera.preview.Preview
import com.hightechif.openkamera.processing.HDRProcessor
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.Date

/** What [ImageSaver] saves, and what it reports when Android refuses to create or open the file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ImageSaverTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val savedUri = Uri.parse("content://media/external_primary/images/media/7")
    private val toasts = mutableListOf<Int>()
    private val savingIndicator = mutableListOf<Boolean>()
    private val savedNames = mutableListOf<String>()

    /** The files that the share and trash buttons act on, with whether to share the file. */
    private val lastImages = mutableListOf<Pair<Uri, Boolean>>()

    /** What the gallery button opens, with whether it is treated as RAW. */
    private val lastMediaScannedIsRaw = mutableListOf<Pair<Uri, Boolean>>()

    @Test
    fun `saveImageJpeg shows no error when the photo is saved`() {
        // Arrange
        val sut = imageSaver(insert = { savedUri })

        // Act
        sut.saveJpeg()

        // Assert
        assertEquals(emptyList<Int>(), toasts)
        assertEquals(listOf(true, false), savingIndicator)
    }

    @Test
    fun `saveImageJpeg reports the failure when MediaStore returns no uri`() {
        // Arrange
        val sut = imageSaver(insert = { null })

        // Act
        sut.saveJpeg()

        // Assert
        assertFailureReported(R.string.failed_to_save_photo)
    }

    @Test
    fun `saveImageJpeg reports the failure when MediaStore insert throws`() {
        for (exception in listOf(IllegalStateException("Failed to build unique file"), IllegalArgumentException("Primary directory not allowed"))) {
            // Arrange
            toasts.clear()
            savingIndicator.clear()
            val sut = imageSaver(insert = { throw exception })

            // Act
            sut.saveJpeg()

            // Assert
            assertFailureReported(R.string.failed_to_save_photo)
        }
    }

    @Test
    fun `saveImageJpeg reports the failure when the new file cannot be opened`() {
        // Arrange
        val sut = imageSaver(insert = { savedUri }, open = { null })

        // Act
        sut.saveJpeg()

        // Assert
        assertFailureReported(R.string.failed_to_save_photo)
    }

    @Test
    fun `saveImageRaw reports the failure when MediaStore returns no uri`() {
        // Arrange
        val sut = imageSaver(insert = { null })

        // Act
        sut.saveRaw()

        // Assert
        assertFailureReported(R.string.failed_to_save_photo_raw)
    }

    @Test
    fun `saveImageRaw reports the failure when MediaStore insert throws`() {
        // Arrange
        val sut = imageSaver(insert = { throw IllegalStateException("Failed to build unique file") })

        // Act
        sut.saveRaw()

        // Assert
        assertFailureReported(R.string.failed_to_save_photo_raw)
    }

    @Test
    fun `saveImageRaw reports the failure when the new file cannot be opened`() {
        // Arrange
        val sut = imageSaver(insert = { savedUri }, open = { null })

        // Act
        sut.saveRaw()

        // Assert
        assertFailureReported(R.string.failed_to_save_photo_raw)
    }

    @Test
    fun `saveImageRaw tracks the DNG for the trash button but does not share it when saving RAW and JPEG`() {
        // Arrange
        val sut = imageSaver(insert = { savedUri })

        // Act
        sut.saveRaw()

        // Assert
        assertEquals(listOf(savedUri to false), lastImages)
    }

    @Test
    fun `saveImageRaw tracks and shares the DNG when saving RAW only`() {
        // Arrange
        val sut = imageSaver(insert = { savedUri }, rawOnly = true)

        // Act
        sut.saveRaw()

        // Assert
        assertEquals(listOf(savedUri to true), lastImages)
    }

    @Test
    fun `saveImageRaw tracks the DNG for the trash button when saving to a SAF folder`() {
        // Arrange
        val sut = imageSaver(insert = { null }, safUri = savedUri)

        // Act
        sut.saveRaw()

        // Assert
        assertEquals(listOf(savedUri to false), lastImages)
    }

    @Test
    fun `saveImageRaw does not track the DNG when saving fails`() {
        // Arrange
        val sut = imageSaver(insert = { null })

        // Act
        sut.saveRaw()

        // Assert
        assertEquals(emptyList<Pair<Uri, Boolean>>(), lastImages)
    }

    @Test
    fun `saveImageRaw numbers the DNG like its JPEG when the photo is part of a burst`() {
        // Arrange
        val sut = imageSaver(insert = { savedUri })

        // Act
        for (i in 0..1) {
            sut.saveJpeg(forceSuffix = true, suffixOffset = i)
            sut.saveRaw(forceSuffix = true, suffixOffset = i)
        }

        // Assert
        assertEquals(listOf("IMG_0.jpg", "IMG_0.dng", "IMG_1.jpg", "IMG_1.dng"), savedNames)
    }

    @Test
    fun `saveImageRaw numbers the DNG when a burst is saved to a SAF folder`() {
        // Arrange
        val sut = imageSaver(insert = { null }, safUri = savedUri)

        // Act
        sut.saveRaw(forceSuffix = true, suffixOffset = 2)

        // Assert
        assertEquals(listOf("IMG_2.dng"), savedNames)
    }

    @Test
    @Config(sdk = [28])
    fun `saveImageRaw numbers and tracks the DNG when saving to a plain file`() {
        // Arrange
        val sut = imageSaver(insert = { null })

        // Act
        sut.saveRaw(forceSuffix = true, suffixOffset = 1)

        // Assert
        assertEquals(listOf("IMG_1.dng"), savedNames)
        assertEquals(listOf(Uri.fromFile(File(temporaryFolder.root, "IMG_1.dng")) to false), lastImages)
    }

    @Test
    fun `saveImageRaw adds no number when the photo is not part of a burst`() {
        // Arrange
        val sut = imageSaver(insert = { savedUri })

        // Act
        sut.saveRaw()

        // Assert
        assertEquals(listOf("IMG.dng"), savedNames)
    }

    @Test
    fun `saveImageJpeg remembers the photo as not RAW when saving through MediaStore`() {
        // Arrange
        val sut = imageSaver(insert = { savedUri })

        // Act
        sut.saveJpeg()

        // Assert
        assertEquals(listOf(savedUri to false), lastMediaScannedIsRaw)
    }

    @Test
    fun `saveImageJpeg remembers the photo as not RAW when saving to a SAF folder without a file path`() {
        // Arrange
        val sut = imageSaver(insert = { null }, safUri = savedUri)

        // Act
        sut.saveJpeg()

        // Assert
        assertEquals(listOf(savedUri to false), lastMediaScannedIsRaw)
    }

    @Test
    fun `saveImageRaw remembers the photo as RAW when saving RAW only`() {
        // Arrange
        val sut = imageSaver(insert = { savedUri }, rawOnly = true)

        // Act
        sut.saveRaw()

        // Assert
        assertEquals(listOf(savedUri to true), lastMediaScannedIsRaw)
    }

    private fun assertFailureReported(message: Int) {
        assertEquals(listOf(message), toasts)
        assertEquals("the saving indicator must stop", listOf(true, false), savingIndicator)
    }

    private fun imageSaver(
        insert: () -> Uri?,
        open: () -> OutputStream? = { ByteArrayOutputStream() },
        rawOnly: Boolean = false,
        safUri: Uri? = null
    ): ImageSaver {
        val application = RuntimeEnvironment.getApplication()
        val resolver = mockk<ContentResolver>(relaxed = true)
        every { resolver.insert(any(), any()) } answers {
            savedNames += secondArg<ContentValues>().getAsString(MediaStore.MediaColumns.DISPLAY_NAME)
            insert()
        }
        every { resolver.openOutputStream(any()) } answers { open() }

        val storageUtils = mockk<StorageUtils>(relaxed = true)
        every { storageUtils.isUsingSAF } returns (safUri != null)
        every { storageUtils.createOutputMediaFileSAF(any(), any(), any(), any()) } answers {
            savedNames += "IMG${secondArg<String>()}.${thirdArg<String>()}"
            safUri!!
        }
        every { storageUtils.saveRelativeFolder } returns "DCIM/OpenKamera"
        every { storageUtils.getImageMimeType(any()) } returns "image/jpeg"
        every { storageUtils.createOutputMediaFile(any<Int>(), any(), any(), any()) } answers {
            File(temporaryFolder.root, "IMG${secondArg<String>()}.${thirdArg<String>()}").also { savedNames += it.name }
        }
        every { storageUtils.createMediaFilename(any(), any(), any(), any(), any()) } answers {
            "IMG${secondArg<String>()}${arg<String>(3)}"
        }

        every { storageUtils.getFileFromDocumentUriSAF(any(), any()) } returns null
        every { storageUtils.setLastMediaScanned(any(), any(), any(), any()) } answers {
            lastMediaScannedIsRaw += firstArg<Uri>() to secondArg()
        }

        val applicationInterface = mockk<MyApplicationInterface>(relaxed = true)
        every { applicationInterface.isRawOnly } returns rawOnly
        every { applicationInterface.addLastImage(any(), any()) } answers { lastImages += Uri.fromFile(firstArg<File>()) to secondArg() }
        every { applicationInterface.addLastImageMediaStore(any(), any()) } answers { lastImages += firstArg<Uri>() to secondArg() }
        every { applicationInterface.addLastImageSAF(any(), any()) } answers { lastImages += firstArg<Uri>() to secondArg() }

        val preview = mockk<Preview>(relaxed = true)
        every { preview.cameraController } returns null
        every { preview.showToast(any(), any<Int>()) } answers { toasts += secondArg<Int>() }

        val activity = mockk<MainActivity>(relaxed = true)
        every { activity.getSystemService(any<String>()) } answers { application.getSystemService(firstArg<String>()) }
        every { activity.contentResolver } returns resolver
        every { activity.storageUtils } returns storageUtils
        every { activity.applicationInterface } returns applicationInterface
        every { activity.preview } returns preview
        every { activity.savingImage(any()) } answers { savingIndicator += firstArg<Boolean>() }
        return ImageSaver(activity)
    }

    private fun ImageSaver.saveRaw(forceSuffix: Boolean = false, suffixOffset: Int = 0) {
        saveImageRaw(
            doInBackground = true,
            forceSuffix = forceSuffix,
            suffixOffset = suffixOffset,
            rawImage = mockk(relaxed = true),
            currentDate = Date(0)
        )
        waitUntilDone()
    }

    private fun ImageSaver.saveJpeg(forceSuffix: Boolean = false, suffixOffset: Int = 0) {
        saveImageJpeg(
            doInBackground = true,
            processType = ImageSaver.Request.ProcessType.NORMAL,
            forceSuffix = forceSuffix,
            suffixOffset = suffixOffset,
            saveExpo = false,
            images = mutableListOf(ByteArray(64)),
            preshotBitmaps = null,
            imageCaptureIntent = false,
            imageCaptureIntentUri = null,
            usingCamera2 = true,
            usingCameraExtensions = false,
            imageFormat = ImageSaver.Request.ImageFormat.STD,
            imageQuality = 90,
            doAutoStabilise = false,
            levelAngle = 0.0,
            isFrontFacing = false,
            mirror = false,
            currentDate = Date(0),
            preferenceHdrTonemappingAlgorithm = HDRProcessor.defaultTonemappingAlgorithmC,
            preferenceHdrContrastEnhancement = null,
            iso = 100,
            exposureTime = 1L,
            zoomFactor = 1f,
            preferenceStamp = "preference_stamp_no",
            preferenceTextstamp = "",
            fontSize = 12,
            color = 0,
            prefStyle = "",
            preferenceStampDateformat = "",
            preferenceStampTimeformat = "",
            preferenceStampGpsformat = "",
            preferenceUnitsDistance = "",
            panoramaCrop = false,
            removeDeviceExif = ImageSaver.Request.RemoveDeviceExif.OFF,
            storeLocation = false,
            location = null,
            storeGeoDirection = false,
            geoDirection = 0.0,
            pitchAngle = 0.0,
            storeYpr = false,
            customTagArtist = null,
            customTagCopyright = null,
            sampleFactor = 1
        )
        waitUntilDone()
    }
}
