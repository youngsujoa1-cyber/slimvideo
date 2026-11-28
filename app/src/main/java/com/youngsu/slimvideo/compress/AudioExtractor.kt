package com.youngsu.slimvideo.compress

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

/** 도구(움짤·오디오) 실패 이유 */
enum class ToolError { NO_AUDIO, UNREADABLE, ENGINE, STORAGE, CANCELLED }

class ToolException(val error: ToolError, val detail: String? = null) : Exception(detail ?: error.name)

/**
 * 영상에서 소리 트랙만 `.m4a` 로 뽑는다.
 *
 * · 원본이 AAC 면 압축된 샘플을 그대로 옮긴다(음질 손실 없음, 가장 빠름)
 * · Opus·Vorbis·AMR 등이면 [AudioAacConverter] 로 AAC 로 다시 만든다
 * · 구간을 고르면 그 부분만 0 부터 시작하는 파일로 만든다
 */
object AudioExtractor {

    private const val TAG = "AudioExtractor"
    private const val BUFFER_BYTES = 512 * 1024

    fun extract(
        context: Context,
        info: VideoInfo,
        startUs: Long,
        endUs: Long,
        targetFile: File,
        bitrate: Int = CompressMath.AUDIO_BITRATE,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): Long {
        if (!info.hasAudio) throw ToolException(ToolError.NO_AUDIO)

        val mime = info.audioMime
        if (mime == null || mime != MediaFormat.MIMETYPE_AUDIO_AAC) {
            val ok = AudioAacConverter.convert(
                context, info.uri, targetFile, bitrate, startUs, endUs, isCancelled
            )
            if (!ok || !targetFile.exists() || targetFile.length() <= 0L) {
                runCatching { targetFile.delete() }
                throw ToolException(ToolError.ENGINE, "오디오를 AAC 로 바꾸지 못했습니다")
            }
            onProgress(1f)
            return targetFile.length()
        }

        var extractor: MediaExtractor? = null
        var muxer: MediaMuxer? = null
        try {
            extractor = MediaExtractor().apply { setDataSource(context, info.uri, null) }
            val track = findAudioTrack(extractor)
                ?: throw ToolException(ToolError.NO_AUDIO)
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val spanUs = if (endUs > startUs) endUs - startUs else (info.durationUs - startUs)
            if (startUs > 0L) {
                runCatching { extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }
            }

            val muxerLocal = MediaMuxer(targetFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = muxerLocal
            val outTrack = muxerLocal.addTrack(format)
            muxerLocal.start()

            val buffer = ByteBuffer.allocateDirect(BUFFER_BYTES)
            val sampleInfo = MediaCodec.BufferInfo()
            var lastUs = -1L
            var written = 0

            while (true) {
                if (isCancelled()) throw ToolException(ToolError.CANCELLED)
                buffer.clear()
                val size = runCatching { extractor.readSampleData(buffer, 0) }.getOrDefault(-1)
                if (size < 0) break
                val timeUs = extractor.sampleTime.coerceAtLeast(0L)
                if (endUs > 0L && timeUs >= endUs) break
                if (timeUs >= startUs) {
                    var rel = (timeUs - startUs).coerceAtLeast(0L)
                    if (rel <= lastUs) rel = lastUs + 1
                    lastUs = rel
                    buffer.position(0)
                    buffer.limit(size)
                    sampleInfo.set(0, size, rel, runCatching { extractor.sampleFlags }.getOrDefault(0))
                    muxerLocal.writeSampleData(outTrack, buffer, sampleInfo)
                    written++
                    if (spanUs > 0L) onProgress((rel.toFloat() / spanUs).coerceIn(0f, 0.97f))
                }
                extractor.advance()
            }

            if (written == 0) throw ToolException(ToolError.NO_AUDIO)
            muxerLocal.stop()
            runCatching { muxerLocal.release() }
            muxer = null
            onProgress(1f)
            return targetFile.length()
        } catch (t: ToolException) {
            runCatching { targetFile.delete() }
            throw t
        } catch (t: Throwable) {
            Log.w(TAG, "오디오 추출 실패", t)
            runCatching { if (muxer != null) muxer.stop() }
            runCatching { targetFile.delete() }
            throw ToolException(ToolError.ENGINE, t.message)
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor?.release() }
        }
    }

    private fun findAudioTrack(extractor: MediaExtractor): Int? {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) return i
        }
        return null
    }
}
