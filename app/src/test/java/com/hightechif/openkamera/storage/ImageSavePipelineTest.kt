/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.storage

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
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
