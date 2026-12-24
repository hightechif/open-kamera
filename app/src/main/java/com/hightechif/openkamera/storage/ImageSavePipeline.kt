/*
 * OpenKamera - Modern Kotlin port of Open Camera
 *
 * Copyright (C) 2026 Ridhan Fadhilah
 * Licensed under the GNU General Public License v3.0 (GPLv3).
 */
package com.hightechif.openkamera.storage

import android.util.Log
import com.hightechif.openkamera.utils.MyDebug
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

/**
 * Modern, application-scoped Kotlin Coroutines pipeline for asynchronous photo saving,
 * bounded parallel burst processing, and reactive queue state tracking.
 *
 * The queue is measured in cost units (see [ImageSaver.computeRequestCost]), not tasks.
 * Callers apply back-pressure by checking [queueWouldBlock] before capturing; an accepted
 * task is never dropped, so [submit] only fails once the pipeline is destroyed.
 */
class ImageSavePipeline(
    val queueCapacity: Int,
    private val maxConcurrentWorkers: Int = 1,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val shutdownTimeoutMillis: Long = 10_000L,
    private val onQueueChanged: (() -> Unit)? = null,
    private val taskExecutor: (suspend (SaveTask) -> Boolean)? = null
) {
    companion object {
        private const val TAG = "ImageSavePipeline"
    }

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable !is CancellationException) {
            Log.e(TAG, "Unhandled exception in ImageSavePipeline coroutine", throwable)
        }
    }

    private val pipelineScope = CoroutineScope(SupervisorJob() + defaultDispatcher + exceptionHandler)
    private val channel = Channel<SaveTask>(capacity = Channel.UNLIMITED)

    private val pendingCost = AtomicInteger(0)
    private val realImageCount = AtomicInteger(0)
    private val activeWorkerCount = AtomicInteger(0)
    private val lostRealImages = AtomicInteger(0)

    private val _queueStateFlow = MutableStateFlow(
        ImageSaveQueueState(
            pendingCount = 0,
            realImageCount = 0,
            isProcessing = false,
            isBlocked = false,
            queueCapacity = queueCapacity
        )
    )
    val queueStateFlow: StateFlow<ImageSaveQueueState> = _queueStateFlow.asStateFlow()

    private val workerJobs = mutableListOf<Job>()

    @Volatile
    var isDestroyed: Boolean = false
        private set

    init {
        if (MyDebug.LOG) Log.d(TAG, "Initializing ImageSavePipeline: capacity=$queueCapacity, maxWorkers=$maxConcurrentWorkers")
        startWorkers()
    }

    private fun startWorkers() {
        repeat(maxConcurrentWorkers.coerceAtLeast(1)) { workerIndex ->
            val job = pipelineScope.launch {
                for (task in channel) {
                    if (task is SaveTask.OnDestroy) {
                        if (MyDebug.LOG) Log.d(TAG, "Worker $workerIndex encountered OnDestroy task")
                        decrementTaskCounts(task)
                        break
                    }
                    processTask(workerIndex, task)
                    // hasNext() does not check for cancellation while tasks are buffered
                    ensureActive()
                }
            }
            workerJobs.add(job)
        }
    }

    private suspend fun processTask(workerIndex: Int, task: SaveTask) {
        activeWorkerCount.incrementAndGet()
        updateState()
        try {
            if (MyDebug.LOG) Log.d(TAG, "Worker $workerIndex executing task: $task")
            // NonCancellable: this task has left the channel, so if destroy() cancelled the worker
            // before the save started, discardUnstartedTasks() could not count the image as lost.
            withContext(NonCancellable + ioDispatcher) {
                taskExecutor?.invoke(task)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            // Errors too (e.g. OutOfMemoryError on a large burst): a dead worker would stop the
            // queue draining and block new photos until the app restarts.
            Log.e(TAG, "Error processing task $task on worker $workerIndex", t)
        } finally {
            activeWorkerCount.decrementAndGet()
            decrementTaskCounts(task)
        }
    }

    /** Every queued task counts as at least 1, so an empty batch still keeps the queue non-idle. */
    private val SaveTask.queueCost: Int get() = cost.coerceAtLeast(1)

    private fun decrementTaskCounts(task: SaveTask) {
        pendingCost.addAndGet(-task.queueCost)
        if (task.isRealImage) {
            realImageCount.decrementAndGet()
        }
        updateState()
        onQueueChanged?.invoke()
    }

    private fun updateState() {
        val pending = pendingCost.get()
        val real = realImageCount.get()
        val active = activeWorkerCount.get()
        val blocked = queueWouldBlock(ImageSaver.computeRequestCost(false, 1))

        _queueStateFlow.update {
            it.copy(
                pendingCount = pending,
                realImageCount = real,
                isProcessing = active > 0 || pending > 0,
                isBlocked = blocked
            )
        }
    }

    /**
     * Submits a save task to the pipeline. Returns false only if the pipeline is destroyed.
     * The pipeline owns [task] either way: a rejected task is discarded.
     */
    fun submit(task: SaveTask): Boolean {
        if (isDestroyed) {
            Log.w(TAG, "Cannot submit task: pipeline is destroyed")
            task.discard()
            return false
        }
        pendingCost.addAndGet(task.queueCost)
        if (task.isRealImage) {
            realImageCount.incrementAndGet()
        }
        updateState()

        val result = channel.trySend(task)
        if (!result.isSuccess) {
            Log.e(TAG, "Failed to send task to channel: $task, isClosed=${result.isClosed}")
            decrementTaskCounts(task)
            task.discard()
            return false
        }
        onQueueChanged?.invoke()
        return true
    }

    /**
     * Checks whether an incoming batch/photo of a given cost would exceed the capacity.
     */
    fun queueWouldBlock(photoCost: Int): Boolean {
        val current = pendingCost.get()
        if (current == 0) return false
        return (current + photoCost > queueCapacity + 1)
    }

    val currentPendingCost: Int get() = pendingCost.get()
    val currentRealImageCount: Int get() = realImageCount.get()

    /** Real images that were still queued when shutdown timed out, and so were never saved. */
    val lostRealImageCount: Int get() = lostRealImages.get()

    /**
     * Suspends until all currently queued tasks are processed or timeout is reached.
     */
    suspend fun joinAllTasks(timeoutMillis: Long = 10000L): Boolean {
        return withTimeoutOrNull(timeoutMillis.milliseconds) {
            while (pendingCost.get() > 0 || activeWorkerCount.get() > 0) {
                delay(50.milliseconds)
            }
            true
        } ?: false
    }

    /**
     * Stops accepting tasks and lets the workers drain the queue. If draining takes longer than
     * [shutdownTimeoutMillis], the workers stop after the task they hold and the tasks still queued are
     * discarded and counted in [lostRealImageCount].
     */
    fun destroy() {
        if (isDestroyed) return
        isDestroyed = true
        if (MyDebug.LOG) Log.d(TAG, "Destroying ImageSavePipeline")
        channel.close()
        pipelineScope.launch {
            val drained = withTimeoutOrNull(shutdownTimeoutMillis.milliseconds) {
                workerJobs.joinAll()
            } != null
            if (!drained) {
                workerJobs.forEach { it.cancel() }
                workerJobs.joinAll()
                discardUnstartedTasks()
            }
            pipelineScope.cancel()
        }
    }

    private fun discardUnstartedTasks() {
        var lost = 0
        while (true) {
            val task = channel.tryReceive().getOrNull() ?: break
            if (task.isRealImage) lost++
            task.discard()
            decrementTaskCounts(task)
        }
        if (lost > 0) {
            lostRealImages.addAndGet(lost)
            Log.e(TAG, "Shutdown timed out after ${shutdownTimeoutMillis}ms: $lost queued image(s) were not saved")
        }
    }
}
