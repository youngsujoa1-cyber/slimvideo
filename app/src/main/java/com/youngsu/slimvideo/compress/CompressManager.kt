package com.youngsu.slimvideo.compress

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 압축 작업을 앱 전체에서 관리한다.
 *
 * v1.1.0 부터는 **여러 영상 대기열**을 한 번에 처리한다. 화면을 돌리거나 다른 탭으로 옮겨도
 * 작업은 계속되고, 알림 서비스도 이 상태를 본다.
 */
object CompressManager {

    private const val TAG = "CompressManager"

    enum class Stage { PREPARING, VIDEO, FINISHING }

    enum class ItemStatus { WAITING, RUNNING, DONE, FAILED }

    /** 대기열 한 칸 — 어떤 영상을, 지금 어디까지 했는지 */
    data class QueueItem(
        val request: CompressRequest,
        val status: ItemStatus = ItemStatus.WAITING,
        val progress: Int = 0,
        val error: CompressError? = null
    ) {
        val info: VideoInfo get() = request.info
    }

    data class Failed(val name: String, val error: CompressError, val detail: String? = null)

    sealed interface State {
        data object Idle : State

        data class Running(
            val items: List<QueueItem>,
            val index: Int,
            val progress: Int,
            val overall: Int,
            val stage: Stage
        ) : State {
            val current: QueueItem? get() = items.getOrNull(index)
            val total: Int get() = items.size
        }

        data class Success(
            val results: List<CompressResult>,
            val failed: List<Failed> = emptyList()
        ) : State

        data class Failure(
            val error: CompressError,
            val detail: String? = null,
            val audioDropped: Boolean = false
        ) : State

        data object Cancelled : State
    }

    /**
     * 인코딩은 EGL 컨텍스트를 만든 스레드에서만 GL 을 부를 수 있다.
     * Dispatchers.Default 는 스레드가 바뀔 수 있으므로 전용 스레드 하나에서 돌린다.
     */
    private val engineThread = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "slimvideo-transcode")
    }
    private val scope = CoroutineScope(
        SupervisorJob() + engineThread.asCoroutineDispatcher()
    )
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val cancelRequested = AtomicBoolean(false)
    @Volatile private var job: Job? = null

    val isRunning: Boolean get() = _state.value is State.Running

    /** 지금 상태에 맞는 압축 계획을 계산한다 (화면에서 예상 용량을 미리 보여 줄 때도 쓴다) */
    fun plan(info: VideoInfo, mode: Int, codec: Int, targetBytes: Long, durationUs: Long = 0L): CompressMath.Plan =
        CompressMath.plan(
            mode,
            codec,
            info.width,
            info.height,
            info.rotation,
            info.fps,
            info.videoBitrate,
            if (durationUs > 0L) durationUs else info.durationUs,
            info.sizeBytes,
            targetBytes,
            info.hasAudio,
            info.audioMime,
            info.videoMime,
            info.audioBitrate
        )

    /** 요청 하나의 계획 (자른 구간 길이를 반영) */
    fun plan(request: CompressRequest): CompressMath.Plan =
        plan(request.info, request.mode, request.codec, request.targetBytes, request.effectiveDurationUs)

    fun start(context: Context, request: CompressRequest): Boolean =
        start(context, listOf(request))

    fun start(context: Context, requests: List<CompressRequest>): Boolean {
        if (isRunning || requests.isEmpty()) return false
        val appContext = context.applicationContext
        cancelRequested.set(false)
        _state.value = State.Running(
            items = requests.map { QueueItem(it) },
            index = 0,
            progress = 0,
            overall = 0,
            stage = Stage.PREPARING
        )

        job = scope.launch {
            val results = ArrayList<CompressResult>()
            val failed = ArrayList<Failed>()
            var cancelled = false

            for ((index, request) in requests.withIndex()) {
                if (cancelRequested.get()) {
                    cancelled = true
                    break
                }
                updateItem(index, ItemStatus.RUNNING, 0, null)
                val plan = plan(request)
                val startedAt = SystemClock.elapsedRealtime()

                if (!OutputStore.hasSpaceFor(appContext, request.info.sizeBytes)) {
                    failed.add(Failed(request.info.displayName, CompressError.STORAGE))
                    updateItem(index, ItemStatus.FAILED, 0, CompressError.STORAGE)
                    publish(index, 0, Stage.PREPARING, requests.size)
                    continue
                }

                val temp = OutputStore.tempFile(appContext)
                try {
                    val engine = TranscodeEngine(appContext)
                    var lastProgress = -1
                    val outcome = engine.run(
                        request = request,
                        plan = plan,
                        targetFile = temp,
                        onProgress = { ratio ->
                            val percent = (ratio * 100f).toInt().coerceIn(0, 99)
                            if (percent != lastProgress) {
                                lastProgress = percent
                                updateItem(
                                    index,
                                    ItemStatus.RUNNING,
                                    percent,
                                    null,
                                    stage = if (percent >= 93) Stage.FINISHING else Stage.VIDEO
                                )
                                publish(index, percent, if (percent >= 93) Stage.FINISHING else Stage.VIDEO, requests.size)
                            }
                        },
                        isCancelled = { cancelRequested.get() }
                    )

                    val name = OutputStore.targetName(request.info.displayName, request.mode)
                    val uri = OutputStore.save(appContext, outcome.file, name)
                    val outputBytes = runCatching {
                        appContext.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
                    }.getOrNull().takeIf { it != null && it > 0 }
                        ?: runCatching { outcome.file.length() }.getOrDefault(0L)

                    results.add(
                        CompressResult(
                            outputUri = uri,
                            displayName = name,
                            outputBytes = outputBytes,
                            sourceBytes = request.info.sizeBytes,
                            width = outcome.width,
                            height = outcome.height,
                            rotation = plan.rotation,
                            codec = outcome.codec,
                            durationUs = request.effectiveDurationUs,
                            audioDropped = outcome.audioDropped,
                            elapsedMs = SystemClock.elapsedRealtime() - startedAt,
                            sourceUri = request.uri,
                            sourceDurationUs = request.info.durationUs,
                            trimStartUs = request.rangeStartUs,
                            trimEndUs = if (request.isTrimmed) request.rangeEndUs else 0L
                        )
                    )
                    updateItem(index, ItemStatus.DONE, 100, null, stage = Stage.FINISHING)
                    publish(index, 100, Stage.FINISHING, requests.size)
                } catch (cancelledError: CompressException) {
                    if (cancelledError.error == CompressError.CANCELLED) {
                        cancelled = true
                        updateItem(index, ItemStatus.FAILED, 0, CompressError.CANCELLED)
                        break
                    }
                    Log.w(TAG, "압축 실패: ${cancelledError.error} ${cancelledError.detail ?: ""}", cancelledError)
                    failed.add(
                        Failed(request.info.displayName, cancelledError.error, cancelledError.detail)
                    )
                    updateItem(index, ItemStatus.FAILED, 0, cancelledError.error)
                    publish(index, 0, Stage.PREPARING, requests.size)
                } catch (t: Throwable) {
                    Log.w(TAG, "압축 실패", t)
                    failed.add(Failed(request.info.displayName, CompressError.ENGINE, t.brief()))
                    updateItem(index, ItemStatus.FAILED, 0, CompressError.ENGINE)
                    publish(index, 0, Stage.PREPARING, requests.size)
                } finally {
                    runCatching { temp.delete() }
                }
            }

            _state.value = when {
                cancelled -> State.Cancelled
                results.isNotEmpty() -> State.Success(results, failed)
                failed.isNotEmpty() -> State.Failure(
                    failed.first().error, failed.first().detail, audioDropped = false
                )
                else -> State.Failure(CompressError.ENGINE)
            }
            job = null
        }
        return true
    }

    fun cancel() {
        if (!isRunning) return
        cancelRequested.set(true)
    }

    /** 결과 화면을 닫고 처음 상태로 */
    fun reset() {
        if (isRunning) return
        _state.value = State.Idle
    }

    // --------------------------------------------------------------- helpers

    /** 대기열 한 칸의 상태를 바꾼다 */
    private fun updateItem(
        index: Int,
        status: ItemStatus,
        progress: Int,
        error: CompressError?,
        stage: Stage = Stage.VIDEO
    ) {
        val current = _state.value
        if (current !is State.Running) return
        if (index !in current.items.indices) return
        val items = current.items.toMutableList()
        items[index] = items[index].copy(status = status, progress = progress, error = error)
        _state.value = current.copy(
            items = items,
            index = index,
            progress = progress,
            stage = stage
        )
    }

    /** 전체 진행률(완료한 개수 + 지금 칸의 진행률)을 계산해 알린다 */
    private fun publish(index: Int, progress: Int, stage: Stage, total: Int) {
        val current = _state.value
        if (current !is State.Running) return
        val done = index
        val overall = (((done + progress / 100f) / total.toFloat()) * 100f).toInt().coerceIn(0, 100)
        _state.value = current.copy(
            index = index,
            progress = progress,
            overall = overall,
            stage = stage
        )
    }

    private fun Throwable.brief(): String {
        val message = this.message?.replace('\n', ' ')?.take(140).orEmpty()
        val name = this.javaClass.simpleName
        return if (message.isBlank()) name else "$name: $message"
    }
}
