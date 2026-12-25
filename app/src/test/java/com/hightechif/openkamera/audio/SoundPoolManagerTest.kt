/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.audio

import android.media.SoundPool
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SoundPoolManagerTest {

    private val soundPool = mockk<SoundPool>(relaxed = true)
    private val released = CountDownLatch(1)
    private val sut = SoundPoolManager(RuntimeEnvironment.getApplication()).also {
        SoundPoolManager::class.java.getDeclaredField("soundPool").apply { isAccessible = true }.set(it, soundPool)
    }

    @Test
    fun `releaseSound returns when the sound system is slow to release`() {
        // Arrange
        val soundSystemReady = CountDownLatch(1)
        every { soundPool.release() } answers {
            soundSystemReady.await(3, TimeUnit.SECONDS)
            released.countDown()
        }

        // Act
        sut.releaseSound()
        val stillReleasing = released.count == 1L
        soundSystemReady.countDown()

        // Assert
        assertTrue("releaseSound waited for the sound system", stillReleasing)
        assertTrue(released.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun `releaseSound releases the sounds once`() {
        // Arrange
        var releases = 0
        every { soundPool.release() } answers { releases++; released.countDown() }

        // Act
        sut.releaseSound()
        sut.releaseSound()

        // Assert
        assertTrue(released.await(5, TimeUnit.SECONDS))
        assertEquals(1, releases)
    }
}
