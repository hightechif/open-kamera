/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Looper
import android.view.View
import com.hightechif.openkamera.preview.ApplicationInterface.VideoMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The gallery thumbnail after a recording stops, on a phone that is slow to read the video. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [VideoThumbnailTest.SlowVideoReader::class])
class VideoThumbnailTest {

    private lateinit var activity: MainActivity
    private lateinit var sut: MyApplicationInterface

    @Before
    fun setUp() {
        reading = CountDownLatch(1)
        videoReady = CountDownLatch(1)
        readerClosed = CountDownLatch(1)
        activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        activity.findViewById<View>(R.id.gallery).layout(0, 0, frame.width, frame.height)
        sut = activity.applicationInterface
    }

    @Test
    fun `stoppedVideo returns before the thumbnail is ready and shows it later`() {
        // Arrange
        activity.isAppPaused = false

        // Act
        sut.stoppedVideo(VideoMethod.FILE, null, "/video.mp4")
        val stillReading = readerClosed.count == 1L
        videoReady.countDown()

        // Assert
        assertTrue("stoppedVideo waited for the thumbnail", stillReading)
        assertTrue(readerClosed.await(5, TimeUnit.SECONDS))
        waitForThumbnail()
        assertSame(frame, activity.galleryBitmap)
    }

    @Test
    fun `stoppedVideo reads no thumbnail when the app is pausing`() {
        // Arrange
        activity.isAppPaused = true
        videoReady.countDown()

        // Act
        sut.stoppedVideo(VideoMethod.FILE, null, "/video.mp4")

        // Assert
        reading.await(500, TimeUnit.MILLISECONDS)
        assertEquals(1L, reading.count)
        assertNull(activity.galleryBitmap)
    }

    private fun waitForThumbnail() {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (activity.galleryBitmap == null && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Implements(MediaMetadataRetriever::class)
    class SlowVideoReader {
        @Implementation
        fun setDataSource(@Suppress("UNUSED_PARAMETER") path: String) = Unit

        @Implementation
        fun getFrameAtTime(@Suppress("UNUSED_PARAMETER") timeUs: Long): Bitmap {
            reading.countDown()
            videoReady.await(3, TimeUnit.SECONDS)
            return frame
        }

        @Implementation
        fun release() = readerClosed.countDown()
    }

    private companion object {
        val frame: Bitmap by lazy { Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888) }
        lateinit var reading: CountDownLatch
        lateinit var videoReady: CountDownLatch
        lateinit var readerClosed: CountDownLatch
    }
}
