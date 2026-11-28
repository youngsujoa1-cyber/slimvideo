package com.youngsu.slimvideo.compress

import android.content.Context
import android.net.Uri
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
 * 도구 탭(움짤 GIF · 오디오 추출) 작업 상태.
 *
 * 압축과 달리 한 번에 하나만 돌리고, 화면은 이 상태만 본다.
 */
object ToolManager {

    private const val TAG = "ToolManager"

    enum class Kind { GIF, AUDIO }

    sealed interface State {
        data object Idle : State
        data class Running(val kind: Kind, val progress: Int) : State
        data class Success(
            val kind: Kind,
            val uri: Uri,
            val name: String,
            val bytes: Long,
            val elapsedMs: Long
        ) : State
        data class Failure(val kind: Kind, val error: ToolError, val detail: String? = null) : State
        data class Cancelled(val kind: Kind) : State
    }

    private val thread = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "slimvideo-tools")
    }
    private val scope = CoroutineScope(SupervisorJob() + thread.asCoroutineDispatcher())
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val cancelRequested = AtomicBoolean(false)
    @Volatile private var job: Job? = null

    val isRunning: Boolean get() = _state.value is State.Running

    /** 영상 → GIF */
    fun makeGif(
        context: Context,
        info: VideoInfo,
        startUs: Long,
        endUs: Long,
        maxShortSide: Int,
        fps: Int
    ): Boolean = launch(context, Kind.GIF) { appContext ->
        val temp = OutputStore.tempFile(appContext, "gif")
        try {
            GifMaker.make(
                context = appContext,
                info = info,
                startUs = startUs,
                endUs = endUs,
                maxShortSide = maxShortSide,
                fps = fps,
                targetFile = temp,
                onProgress = { ratio -> publish(Kind.GIF, ratio) },
                isCancelled = { cancelRequested.get() }
            )
            val name = OutputStore.targetGifName(info.displayName)
            val uri = OutputStore.saveGif(appContext, temp, name)
            val bytes = sizeOf(appContext, uri, temp)
            _state.value = State.Success(Kind.GIF, uri, name, bytes, elapsed())
        } finally {
            runCatching { temp.delete() }
        }
    }

    /** 영상 → 오디오(.m4a) */
    fun extractAudio(
        context: Context,
        info: VideoInfo,
        startUs: Long,
        endUs: Long
    ): Boolean = launch(context, Kind.AUDIO) { appContext ->
        val temp = OutputStore.tempFile(appContext, "m4a")
        try {
            AudioExtractor.extract(
                context = appContext,
                info = info,
                startUs = startUs,
                endUs = endUs,
                targetFile = temp,
                onProgress = { ratio -> publish(Kind.AUDIO, ratio) },
                isCancelled = { cancelRequested.get() }
            )
            val name = OutputStore.targetAudioName(info.displayName)
            val uri = OutputStore.saveAudio(appContext, temp, name)
            val bytes = sizeOf(appContext, uri, temp)
            _state.value = State.Success(Kind.AUDIO, uri, name, bytes, elapsed())
        } finally {
            runCatching { temp.delete() }
        }
    }

    fun cancel() {
        if (!isRunning) return
        cancelRequested.set(true)
    }

    fun reset() {
        if (isRunning) return
        _state.value = State.Idle
    }

    // --------------------------------------------------------------- helpers

    private var startedAt = 0L

    private fun elapsed(): Long = if (startedAt <= 0L) 0L else SystemClock.elapsedRealtime() - startedAt

    /** 공통 실행 틀 — 진행률·취소·실패를 한 곳에서 처리한다 */
    private fun launch(context: Context, kind: Kind, block: (Context) -> Unit): Boolean {
        if (isRunning) return false
        val appContext = context.applicationContext
        cancelRequested.set(false)
        startedAt = SystemClock.elapsedRealtime()
        _state.value = State.Running(kind, 0)
        job = scope.launch {
            try {
                block(appContext)
            } catch (cancelled: ToolException) {
                if (cancelled.error == ToolError.CANCELLED) {
                    _state.value = State.Cancelled(kind)
                } else {
                    Log.w(TAG, "도구 실패: ${cancelled.error} ${cancelled.detail ?: ""}", cancelled)
                    _state.value = State.Failure(kind, cancelled.error, cancelled.detail)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "도구 실패", t)
                _state.value = State.Failure(kind, ToolError.ENGINE, t.message)
            } finally {
                job = null
            }
        }
        return true
    }

    private fun publish(kind: Kind, ratio: Float) {
        val percent = (ratio * 100f).toInt().coerceIn(0, 100)
        val current = _state.value
        if (current is State.Running && current.kind == kind && current.progress == percent) return
        _state.value = State.Running(kind, percent)
    }

    private fun sizeOf(context: Context, uri: Uri, temp: java.io.File): Long =
        runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
        }.getOrNull().takeIf { it != null && it > 0 } ?: runCatching { temp.length() }.getOrDefault(0L)
}
