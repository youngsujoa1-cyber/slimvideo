package com.youngsu.slimvideo.compress

import android.net.Uri

/**
 * 압축 요청 — 무엇을, 어떤 방식으로, 어느 구간을.
 *
 * `trimStartUs` / `trimEndUs` 는 원본 영상 안에서의 시각(마이크로초)이고, 둘 다 0 이면 전체 영상이다.
 * (v1.1.0 의 구간 자르기)
 */
data class CompressRequest(
    val uri: Uri,
    val info: VideoInfo,
    val mode: Int,
    val codec: Int,
    val targetBytes: Long,
    val trimStartUs: Long = 0L,
    val trimEndUs: Long = 0L
) {
    /** 잘라낸 뒤 실제로 인코딩할 길이 */
    val effectiveDurationUs: Long
        get() = CompressMath.effectiveDuration(info.durationUs, trimStartUs, trimEndUs)

    /** 전체가 아니라 일부만 자르는지 */
    val isTrimmed: Boolean
        get() = CompressMath.isTrimmed(info.durationUs, trimStartUs, trimEndUs)

    /** 구간을 반영한 원본 시각 범위 */
    val rangeStartUs: Long
        get() = if (isTrimmed) CompressMath.clampTrimStart(info.durationUs, trimStartUs, trimEndUs) else 0L

    val rangeEndUs: Long
        get() = if (isTrimmed) CompressMath.clampTrimEnd(info.durationUs, trimStartUs, trimEndUs)
        else if (info.durationUs > 0) info.durationUs else 0L
}

/** 압축 결과 */
data class CompressResult(
    val outputUri: Uri,
    val displayName: String,
    val outputBytes: Long,
    val sourceBytes: Long,
    val width: Int,
    val height: Int,
    val rotation: Int,
    val codec: Int,
    val durationUs: Long,
    val audioDropped: Boolean,
    val elapsedMs: Long,
    /** 원본 영상 (전/후 비교와 원본 정리에 쓴다) */
    val sourceUri: Uri? = null,
    /** 원본 전체 길이 */
    val sourceDurationUs: Long = durationUs,
    /** 잘라낸 구간의 시작 (원본 시각) */
    val trimStartUs: Long = 0L,
    /** 잘라낸 구간의 끝 (원본 시각, 0 이면 전체) */
    val trimEndUs: Long = 0L
) {
    val reductionPercent: Double get() = CompressMath.reductionPercent(sourceBytes, outputBytes)
    val savedBytes: Long get() = (sourceBytes - outputBytes).coerceAtLeast(0L)
    val resolutionLabel: String
        get() {
            val display = CompressMath.displaySize(width, height, rotation)
            return "${display[0]} × ${display[1]}"
        }
    val codecLabel: String get() = if (codec == CompressMath.CODEC_HEVC) "H.265" else "H.264"
    val isTrimmed: Boolean get() = trimStartUs > 0L || (trimEndUs > 0L && trimEndUs < sourceDurationUs)
}

/** 압축 실패 이유 — 화면 문구로 바뀐다 */
enum class CompressError {
    NO_VIDEO_TRACK,
    UNREADABLE,
    UNSUPPORTED_CODEC,
    NO_ENCODER,
    STORAGE,
    ENGINE,
    CANCELLED
}

class CompressException(
    val error: CompressError,
    cause: Throwable? = null,
    val detail: String? = null
) : Exception(detail ?: error.name, cause)
