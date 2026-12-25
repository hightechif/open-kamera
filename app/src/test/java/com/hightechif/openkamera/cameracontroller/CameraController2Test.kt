/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.cameracontroller

import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraExtensionSession
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Looper
import android.view.Surface
import com.hightechif.openkamera.MainActivity
import io.mockk.clearMocks
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.nio.ByteBuffer
import java.time.Duration
import java.util.Collections
import java.util.Hashtable

/** The real [CameraController2] on a scripted capture session: what it does when the camera reports failures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CameraController2Test {

    private class Sent(val request: CaptureRequest, val callback: CameraCaptureSession.CaptureCallback)

    private val sent = Collections.synchronizedList(ArrayList<Sent>())
    private val events = Collections.synchronizedList(ArrayList<String>())
    private val session = mockk<CameraCaptureSession>(relaxed = true)
    private val extensionPhotos = ArrayList<CaptureRequest>()
    private val extensionSession = mockk<CameraExtensionSession>(relaxed = true)
    private lateinit var sut: CameraController2

    @Before
    fun setUp() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        // Robolectric's own CameraCharacteristics throws from getPhysicalCameraIds(), hence a mock
        val characteristics = mockk<CameraCharacteristics>(relaxed = true)
        every { characteristics.get(any<CameraCharacteristics.Key<Any>>()) } returns null
        every { characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) } returns 90
        every { characteristics.get(CameraCharacteristics.LENS_FACING) } returns CameraMetadata.LENS_FACING_BACK
        every { characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) } returns Rect(0, 0, 4000, 3000)
        every { characteristics.physicalCameraIds } returns emptySet()
        shadowOf(activity.getSystemService(Context.CAMERA_SERVICE) as CameraManager).addCamera("0", characteristics)

        val ignoreError = onError { }
        sut = CameraController2(activity, 0, null, Hashtable(), ignoreError, ignoreError)
        sut.setPictureSize(640, 480)
        CameraController2::class.java.getDeclaredMethod("createPictureImageReader")
            .apply { isAccessible = true }.invoke(sut)
        every { session.capture(any(), any(), any()) } answers { sent.add(Sent(firstArg(), secondArg())); 1 }
        sut.sessionManager.onSessionConfigured(session)
    }

    @Test
    fun `takePicture delivers the photo when a preview frame fails`() {
        // Arrange
        takePicture()
        val photo = sent.last()
        val previewFrame = sut.testGetPreviewBuilder()!!.build()

        // Act
        photo.callback.onCaptureFailed(session, previewFrame, mockk(relaxed = true))
        deliverJpeg()
        completeCapture(photo)

        // Assert
        assertEquals(listOf("onStarted", "onPictureTaken", "onCompleted"), events)
    }

    @Test
    fun `takePicture reports one error and restarts the preview when the photo fails`() {
        // Arrange
        takePicture()
        val photo = sent.last()
        clearMocks(session, answers = false)

        // Act
        photo.callback.onCaptureFailed(session, photo.request, mockk(relaxed = true))
        photo.callback.onCaptureFailed(session, photo.request, mockk(relaxed = true))
        idle()

        // Assert
        assertEquals(listOf("onStarted", "onError"), events)
        verify(atLeast = 1) { session.setRepeatingRequest(any(), any(), any()) }
    }

    @Test
    fun `takePicture works again when the previous photo failed`() {
        // Arrange
        takePicture()
        sent.last().let { it.callback.onCaptureFailed(session, it.request, mockk(relaxed = true)) }
        idle()
        events.clear()

        // Act
        takePicture()
        val photo = sent.last()
        deliverJpeg()
        completeCapture(photo)

        // Assert
        assertEquals(listOf("onStarted", "onPictureTaken", "onCompleted"), events)
    }

    @Test
    fun `takePicture reports no error when the photo fails because the camera closed`() {
        // Arrange
        takePicture()
        val photo = sent.last()
        setField("camera", null)

        // Act
        photo.callback.onCaptureFailed(session, photo.request, mockk(relaxed = true))
        idle()

        // Assert
        assertEquals(listOf("onStarted"), events)
    }

    @Test
    fun `takePicture stops a continuous burst when one of its photos fails`() {
        // Arrange
        sut.burstType = CameraController.BurstType.BURSTTYPE_CONTINUOUS
        takePicture()
        val photo = sent.last()

        // Act
        photo.callback.onCaptureFailed(session, photo.request, mockk(relaxed = true))
        idle()
        val photosSent = photosSent()
        runCameraThread(1000)

        // Assert
        assertEquals(listOf("onStarted", "onError"), events)
        assertEquals(photosSent, photosSent())
    }

    @Test
    fun `takePicture waits when 5 photos of a continuous burst are still outstanding`() {
        // Arrange
        sut.burstType = CameraController.BurstType.BURSTTYPE_CONTINUOUS

        // Act: 3 seconds in which the camera delivers no photo
        takePicture()
        runCameraThread(3000)
        val outstanding = photosSent()
        deliverJpeg()
        runCameraThread(3000)
        val afterOneDelivered = photosSent()

        // Assert
        assertEquals(5, outstanding)
        assertEquals("the burst must continue once a photo arrives", 6, afterOneDelivered)
    }

    @Test
    fun `autoFocus reports failure when the capture session is already closed`() {
        // Arrange
        sut.focusValue = "focus_mode_auto"
        every { session.capture(any(), any(), any()) } throws IllegalStateException("Session has been closed")
        var focused: Boolean? = null

        // Act
        sut.autoFocus(object : CameraController.AutoFocusCallback {
            override fun onAutoFocus(success: Boolean) { focused = success }
        }, false)

        // Assert
        assertEquals(false, focused)
    }

    @Test
    fun `setExposureCompensation does not crash when the repeating request has no surface`() {
        // Arrange
        every { session.setRepeatingRequest(any(), any(), any()) } throws
            IllegalArgumentException("Each request must have at least one Surface target")

        // Act
        val thrown = runCatching { sut.setExposureCompensation(1) }.exceptionOrNull()

        // Assert
        verify(atLeast = 1) { session.setRepeatingRequest(any(), any(), any()) }
        assertNull(thrown)
    }

    @Test
    fun `startPreview throws CameraControllerException when the session type is unsupported`() {
        // Arrange
        sut.stopPreview()
        val device = mockk<CameraDevice>(relaxed = true)
        @Suppress("DEPRECATION")
        every { device.createCaptureSession(any<List<Surface>>(), any(), any()) } throws UnsupportedOperationException()
        setField("camera", device)
        setField("_surfaceTexture", Surface(SurfaceTexture(0)))

        // Act and assert
        assertThrows(CameraControllerException::class.java) { sut.startPreview() }
    }

    @Test
    fun `takePicture reports one error when the photo fails in an extension mode`() {
        // Arrange
        val callback = useExtensionSession()
        takePicture()
        val photo = extensionPhotos.last()

        // Act
        callback().onCaptureFailed(extensionSession, photo)
        callback().onCaptureFailed(extensionSession, photo)
        callback().onCaptureSequenceCompleted(extensionSession, 1)
        idle()

        // Assert
        assertEquals(listOf("onStarted", "onError"), events)
    }

    @Test
    @Config(sdk = [35])
    fun `takePicture reports an error when the photo fails with a reason in an extension mode`() {
        // Arrange
        val callback = useExtensionSession()
        takePicture()

        // Act: from Android 15, some extensions only call this version
        callback().onCaptureFailed(extensionSession, extensionPhotos.last(), CaptureFailure.REASON_ERROR)
        idle()

        // Assert
        assertEquals(listOf("onStarted", "onError"), events)
    }

    @Test
    fun `takePicture works again when the previous photo failed in an extension mode`() {
        // Arrange
        val callback = useExtensionSession()
        takePicture()
        callback().onCaptureFailed(extensionSession, extensionPhotos.last())
        idle()
        events.clear()

        // Act
        takePicture()
        deliverJpeg()
        callback().onCaptureSequenceCompleted(extensionSession, 2)
        idle()

        // Assert
        assertEquals(listOf("onStarted", "onPictureTaken", "onCompleted"), events)
    }

    @Test
    @Config(sdk = [35])
    fun `takePicture delivers the photo when a preview frame fails in an extension mode`() {
        // Arrange
        val callback = useExtensionSession()
        takePicture()
        val previewFrame = sut.testGetPreviewBuilder()!!.build()

        // Act
        callback().onCaptureFailed(extensionSession, previewFrame)
        callback().onCaptureFailed(extensionSession, previewFrame, CaptureFailure.REASON_ERROR)
        idle()
        deliverJpeg()
        callback().onCaptureSequenceCompleted(extensionSession, 1)
        idle()

        // Assert
        assertEquals(listOf("onStarted", "onPictureTaken", "onCompleted"), events)
    }

    /** Switches to a vendor extension such as Night; returns the callback given with the last photo. */
    private fun useExtensionSession(): () -> CameraExtensionSession.ExtensionCaptureCallback {
        lateinit var callback: CameraExtensionSession.ExtensionCaptureCallback
        every { extensionSession.capture(any(), any(), any()) } answers {
            extensionPhotos += firstArg<CaptureRequest>()
            callback = thirdArg()
            1
        }
        sut.sessionManager.clearCaptureSession()
        sut.sessionManager.onExtensionSessionConfigured(extensionSession)
        val sessionType = CameraController2::class.java.getDeclaredField("sessionType").type
        setField("sessionType", sessionType.enumConstants!!.single { it.toString() == "SESSIONTYPE_EXTENSION" })
        return { callback }
    }

    private fun runCameraThread(ms: Long) = repeat((ms / 100).toInt()) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(100))
        shadowOf(sut.handler!!.looper).idle()
    }

    private fun photosSent() = sent.count { it.request.tag != null }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun setField(name: String, value: Any?) =
        CameraController2::class.java.getDeclaredField(name).apply { isAccessible = true }.set(sut, value)

    private fun takePicture() = sut.takePicture(
        object : CameraController.PictureCallback {
            override fun onStarted() { events += "onStarted" }
            override fun onCompleted() { events += "onCompleted" }
            override fun onPictureTaken(data: ByteArray) { events += "onPictureTaken" }
            override fun onRawPictureTaken(rawImage: RawImage?) { events += "onRawPictureTaken" }
            override fun onBurstPictureTaken(images: List<ByteArray>) { events += "onBurstPictureTaken" }
            override fun onRawBurstPictureTaken(rawImages: List<RawImage>) { events += "onRawBurstPictureTaken" }
            override fun imageQueueWouldBlock(nRaw: Int, nJpegs: Int) = false
            override fun onFrontScreenTurnOn() {}
            override fun onExtensionProgress(progress: Int) {}
        },
        onError { events += "onError" }
    )

    private fun onError(action: () -> Unit) = object : CameraController.ErrorCallback {
        override fun onError() = action()
    }

    private fun deliverJpeg() {
        val plane = mockk<Image.Plane>()
        every { plane.buffer } returns ByteBuffer.wrap(ByteArray(8))
        val image = mockk<Image>(relaxed = true)
        every { image.planes } returns arrayOf(plane)
        val reader = mockk<ImageReader>()
        every { reader.acquireNextImage() } returns image
        val listener = CameraController2::class.java.getDeclaredField("onImageAvailableListener")
            .apply { isAccessible = true }.get(sut) as ImageReader.OnImageAvailableListener
        listener.onImageAvailable(reader)
    }

    private fun completeCapture(photo: Sent) {
        val result = mockk<TotalCaptureResult>(relaxed = true)
        every { result.get(any<CaptureResult.Key<Any>>()) } returns null
        photo.callback.onCaptureCompleted(session, photo.request, result)
        idle()
    }
}
