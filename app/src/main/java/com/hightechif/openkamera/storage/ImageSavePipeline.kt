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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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
    private val maxConcurrentWorkers: Int = 2,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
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
    private val concurrencySemaphore = Semaphore(maxConcurrentWorkers.coerceAtLeast(1))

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
                }
            }
            workerJobs.add(job)
        }
    }

    private suspend fun processTask(workerIndex: Int, task: SaveTask) {
        concurrencySemaphore.withPermit {
            activeWorkerCount.incrementAndGet()
            updateState()
            try {
                if (MyDebug.LOG) Log.d(TAG, "Worker $workerIndex executing task: $task")
                withContext(ioDispatcher) {
                    taskExecutor?.invoke(task)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error processing task $task on worker $workerIndex", e)
            } finally {
                activeWorkerCount.decrementAndGet()
                decrementTaskCounts(task)
            }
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
     */
    fun submit(task: SaveTask): Boolean {
        if (isDestroyed) {
            Log.w(TAG, "Cannot submit task: pipeline is destroyed")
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
     * Closes the pipeline and cancels background coroutines gracefully.
     */
    fun destroy() {
        if (isDestroyed) return
        isDestroyed = true
        if (MyDebug.LOG) Log.d(TAG, "Destroying ImageSavePipeline")
        channel.close()
        pipelineScope.launch {
            withTimeoutOrNull(3000L.milliseconds) {
                workerJobs.joinAll()
            }
            pipelineScope.cancel()
        }
    }
}
