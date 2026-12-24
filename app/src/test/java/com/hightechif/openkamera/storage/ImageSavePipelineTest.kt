/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.storage

import com.hightechif.openkamera.cameracontroller.RawImage
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class ImageSavePipelineTest {

    @Test
    fun testPipelineTaskSubmissionAndDraining() = runTest {
        val executedCount = AtomicInteger(0)
        val pipeline = ImageSavePipeline(
            queueCapacity = 10,
            maxConcurrentWorkers = 2,
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            taskExecutor = {
                executedCount.incrementAndGet()
                true
            }
        )

        val task1 = SaveTask.Dummy()
        val task2 = SaveTask.Dummy()

        assertTrue(pipeline.submit(task1))
        assertTrue(pipeline.submit(task2))

        assertEquals(2, pipeline.currentPendingCost)
        advanceUntilIdle()

        assertEquals(2, executedCount.get())
        assertEquals(0, pipeline.currentPendingCost)

        pipeline.destroy()
    }

    @Test
    fun testPipelineQueueWouldBlock() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val pipeline = ImageSavePipeline(
            queueCapacity = 5,
            defaultDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            taskExecutor = { true }
        )
        assertFalse(pipeline.queueWouldBlock(1))

        // Submit tasks up to capacity without draining yet
        repeat(5) {
            pipeline.submit(SaveTask.Dummy())
        }

        assertEquals(5, pipeline.currentPendingCost)
        assertTrue(pipeline.queueWouldBlock(2))

        advanceUntilIdle()
        assertEquals(0, pipeline.currentPendingCost)
        assertFalse(pipeline.queueWouldBlock(1))

        pipeline.destroy()
    }

    @Test
    fun testPipelineErrorRecovery() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val successfulTasks = AtomicInteger(0)
        var shouldThrow = true

        val pipeline = ImageSavePipeline(
            queueCapacity = 10,
            maxConcurrentWorkers = 1,
            defaultDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            taskExecutor = {
                if (shouldThrow) {
                    shouldThrow = false
                    throw RuntimeException("Simulated IO disk write failure")
                } else {
                    successfulTasks.incrementAndGet()
                    true
                }
            }
        )

        val failingTask = SaveTask.Dummy()
        val successTask = SaveTask.Dummy()

        pipeline.submit(failingTask)
        pipeline.submit(successTask)
        assertEquals(2, pipeline.currentPendingCost)

        advanceUntilIdle()

        assertEquals(1, successfulTasks.get())
        assertEquals(0, pipeline.currentPendingCost)
        assertFalse(pipeline.queueStateFlow.value.isProcessing)

        pipeline.destroy()
    }

    @Test
    fun destroyDrainsTasksStillQueued() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val savedCount = AtomicInteger(0)
        val pipeline = ImageSavePipeline(
            queueCapacity = 10,
            maxConcurrentWorkers = 1,
            defaultDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            taskExecutor = {
                delay(1000L)
                savedCount.incrementAndGet()
                true
            }
        )
        repeat(5) { pipeline.submit(SaveTask.SaveRaw(rawImage = mockk(relaxed = true))) }

        pipeline.destroy()
        advanceUntilIdle()

        assertEquals(5, savedCount.get())
        assertEquals(0, pipeline.lostRealImageCount)
        assertEquals(0, pipeline.currentPendingCost)
    }

    @Test
    fun destroyTimeoutClosesAndCountsUnsavedImages() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val pipeline = ImageSavePipeline(
            queueCapacity = 10,
            maxConcurrentWorkers = 1,
            defaultDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            shutdownTimeoutMillis = 3000L,
            taskExecutor = {
                delay(2000L)
                true
            }
        )
        val rawImages = List(3) { mockk<RawImage>(relaxed = true) }
        rawImages.forEach { pipeline.submit(SaveTask.SaveRaw(rawImage = it)) }

        pipeline.destroy()
        advanceUntilIdle()

        // First saves at 2 s, second is mid-save at 3 s and ends at 4 s, third never starts.
        assertEquals(1, pipeline.lostRealImageCount)
        verify(exactly = 1) { rawImages[2].close() }
        assertEquals(0, pipeline.currentPendingCost)
        assertEquals(0, pipeline.currentRealImageCount)
    }

    @Test
    fun `destroy saves the photo the worker holds when shutdown times out between saves`() = runTest {
        // Arrange
        // Two dispatchers, as in the app: with a shared one, withContext() skips the dispatch
        // during which the worker can be cancelled.
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val savedIndices = mutableListOf<Int>()
        val rawImages = List(3) { mockk<RawImage>(relaxed = true) }
        val sut = ImageSavePipeline(
            queueCapacity = 10,
            maxConcurrentWorkers = 1,
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            ioDispatcher = ioDispatcher,
            shutdownTimeoutMillis = 3000L,
            taskExecutor = { task ->
                withContext(ioDispatcher) {
                    val index = rawImages.indexOf((task as SaveTask.SaveRaw).rawImage)
                    if (index == 0) delay(3000L)
                    savedIndices += index
                    true
                }
            }
        )
        rawImages.forEach { sut.submit(SaveTask.SaveRaw(rawImage = it)) }
        // Start the first save before destroy(), so it ends just before the timeout fires.
        runCurrent()

        // Act
        sut.destroy()
        advanceUntilIdle()

        // Assert
        assertEquals(listOf(0, 1), savedIndices)
        assertEquals(1, sut.lostRealImageCount)
        verify(exactly = 0) { rawImages[1].close() }
        verify(exactly = 1) { rawImages[2].close() }
        assertEquals(0, sut.currentPendingCost)
    }

    @Test
    fun rejectedRawTaskClosesItsImage() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val pipeline = ImageSavePipeline(
            queueCapacity = 10,
            defaultDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            taskExecutor = { true }
        )
        pipeline.destroy()
        val rawImage = mockk<RawImage>(relaxed = true)

        assertFalse(pipeline.submit(SaveTask.SaveRaw(rawImage = rawImage)))

        verify(exactly = 1) { rawImage.close() }
    }

    @Test
    fun rawBurstClosesImagesNotHandedOffAfterFailure() {
        val rawImages = List(4) { mockk<RawImage>(relaxed = true) }
        val attempted = mutableListOf<Int>()

        val success = ImageSaver.saveRawBurst(rawImages) { index, _ ->
            attempted += index
            index != 1
        }

        assertFalse(success)
        assertEquals(listOf(0, 1), attempted)
        verify(exactly = 0) { rawImages[0].close() }
        verify(exactly = 0) { rawImages[1].close() }
        verify(exactly = 1) { rawImages[2].close() }
        verify(exactly = 1) { rawImages[3].close() }
    }

    @Test
    fun workerSurvivesErrorAndKeepsDraining() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val savedCount = AtomicInteger(0)
        var shouldThrow = true
        val pipeline = ImageSavePipeline(
            queueCapacity = 10,
            maxConcurrentWorkers = 1,
            defaultDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            taskExecutor = {
                if (shouldThrow) {
                    shouldThrow = false
                    throw OutOfMemoryError("Simulated OOM decoding a burst")
                }
                savedCount.incrementAndGet()
                true
            }
        )

        pipeline.submit(SaveTask.Dummy())
        pipeline.submit(SaveTask.Dummy())
        advanceUntilIdle()

        assertEquals(1, savedCount.get())
        assertEquals(0, pipeline.currentPendingCost)
        assertFalse(pipeline.queueStateFlow.value.isProcessing)

        pipeline.destroy()
    }

    @Test
    fun testQueueWouldBlockCountsTaskCostNotTaskCount() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val pipeline = ImageSavePipeline(
            queueCapacity = 8,
            defaultDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            taskExecutor = { true }
        )
        val rawCost = ImageSaver.computeRequestCost(true, 1)

        pipeline.submit(SaveTask.SaveRaw(rawImage = null, cost = rawCost))

        assertEquals(rawCost, pipeline.currentPendingCost)
        // One pending DNG plus a JPEG burst of 4 exceeds a capacity of 8 cost units.
        assertTrue(pipeline.queueWouldBlock(ImageSaver.computeRequestCost(false, 4)))

        advanceUntilIdle()
        assertEquals(0, pipeline.currentPendingCost)
        pipeline.destroy()
    }

    @Test
    fun testSubmitBeyondCapacityKeepsEveryTask() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val executedCount = AtomicInteger(0)
        val pipeline = ImageSavePipeline(
            queueCapacity = 6,
            defaultDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            taskExecutor = {
                executedCount.incrementAndGet()
                true
            }
        )

        repeat(20) {
            assertTrue("task $it was rejected", pipeline.submit(SaveTask.Dummy()))
        }

        advanceUntilIdle()
        assertEquals(20, executedCount.get())
        assertEquals(0, pipeline.currentPendingCost)
        pipeline.destroy()
    }

    @Test
    fun testEmptyBatchStillCountsAsPending() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val pipeline = ImageSavePipeline(
            queueCapacity = 6,
            defaultDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            taskExecutor = { true }
        )

        pipeline.submit(SaveTask.SaveJpeg(jpegImages = mutableListOf()))

        // A waiting task must keep waitUntilDone() from returning early.
        assertEquals(1, pipeline.currentPendingCost)

        advanceUntilIdle()
        assertEquals(0, pipeline.currentPendingCost)
        pipeline.destroy()
    }

    @Test
    fun testSubmitAfterDestroyIsRejected() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val pipeline = ImageSavePipeline(
            queueCapacity = 6,
            defaultDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            taskExecutor = { true }
        )
        pipeline.destroy()

        assertFalse(pipeline.submit(SaveTask.Dummy()))
        assertEquals(0, pipeline.currentPendingCost)
    }
}
