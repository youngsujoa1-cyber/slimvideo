package com.youngsu.slimvideo.compress

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import java.io.File

/**
 * 동영상의 한 구간을 움짤(GIF)로 만든다.
 *
 * 프레임을 [MediaMetadataRetriever] 로 하나씩 꺼내 [GifWriter] 에 바로 넘기므로
 * 긴 구간도 메모리를 적게 쓴다. 팔레트는 앞쪽 표본 12장에서만 뽑는다.
 */
object GifMaker {

    private const val TAG = "GifMaker"
    /** 움짤 한 장에 담는 최대 프레임 수 — 이보다 길면 프레임 간격을 늘린다 */
    const val MAX_FRAMES = 240
    /** 팔레트를 뽑을 때 보는 표본 프레임 수 */
    private const val PALETTE_SAMPLES = 12

    /** 이 구간·fps 로 만들 프레임 수 */
    fun frameCount(spanUs: Long, fps: Int): Int {
        if (spanUs <= 0L) return 0
        val raw = Math.round(spanUs / 1_000_000.0 * fps.coerceIn(1, 30)).toInt()
        return raw.coerceIn(1, MAX_FRAMES)
    }

    /** 구간 안에서 이 fps 로 담을 수 있는 최대 길이(마이크로초) */
    fun maxSpanUs(fps: Int): Long = (MAX_FRAMES.toLong() * 1_000_000L) / fps.coerceIn(1, 30)

    fun make(
        context: Context,
        info: VideoInfo,
        startUs: Long,
        endUs: Long,
        maxShortSide: Int,
        fps: Int,
        targetFile: File,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean
    ): Long {
        val spanUs = (endUs - startUs).coerceAtLeast(1L)
        val count = frameCount(spanUs, fps)
        if (count <= 0) throw ToolException(ToolError.ENGINE, "구간이 너무 짧습니다")
        val intervalUs = spanUs / count

        val size = targetSize(info, maxShortSide)
        val width = size[0]
        val height = size[1]

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, info.uri)
        } catch (t: Throwable) {
            runCatching { retriever.release() }
            throw ToolException(ToolError.UNREADABLE, t.message)
        }

        try {
            // 1) 팔레트용 표본
            val samples = ArrayList<IntArray>(PALETTE_SAMPLES)
            val sampleStep = (count.toFloat() / PALETTE_SAMPLES).coerceAtLeast(1f)
            var s = 0
            while (s < count && samples.size < PALETTE_SAMPLES) {
                if (isCancelled()) throw ToolException(ToolError.CANCELLED, null)
                val timeUs = startUs + (s * intervalUs)
                frameAt(retriever, timeUs, info.rotation, width, height)?.let { samples.add(it) }
                s += sampleStep.toInt().coerceAtLeast(1)
                onProgress(0.02f + 0.13f * (samples.size / PALETTE_SAMPLES.toFloat()))
            }
            val palette = GifWriter.buildPalette(samples.toTypedArray(), 256)

            // 2) 실제 프레임
            targetFile.outputStream().buffered(256 * 1024).use { out ->
                val writer = GifWriter(out, width, height, palette, (1000f / fps.coerceIn(1, 30)).toInt())
                for (i in 0 until count) {
                    if (isCancelled()) throw ToolException(ToolError.CANCELLED, null)
                    val timeUs = startUs + i * intervalUs
                    val pixels = frameAt(retriever, timeUs, info.rotation, width, height)
                        ?: throw ToolException(ToolError.ENGINE, "프레임을 읽지 못했습니다 ($i)")
                    writer.addFrame(pixels)
                    onProgress(0.15f + 0.85f * ((i + 1f) / count))
                }
                writer.finish()
            }
        } catch (t: ToolException) {
            runCatching { targetFile.delete() }
            throw t
        } catch (t: Throwable) {
            Log.w(TAG, "GIF 만들기 실패", t)
            runCatching { targetFile.delete() }
            throw ToolException(ToolError.ENGINE, t.message)
        } finally {
            runCatching { retriever.release() }
        }

        onProgress(1f)
        if (!targetFile.exists() || targetFile.length() <= 0L) {
            throw ToolException(ToolError.ENGINE, "결과 파일이 비었습니다")
        }
        return targetFile.length()
    }

    /** 화면에서 보는 방향·크기로 줄인 GIF 크기 (짧은 변 기준) */
    fun targetSize(info: VideoInfo, maxShortSide: Int): IntArray {
        val display = CompressMath.displaySize(
            info.width.coerceAtLeast(2), info.height.coerceAtLeast(2), info.rotation
        )
        val shortSide = Math.min(display[0], display[1])
        val limit = if (maxShortSide <= 0) shortSide else maxShortSide
        val ratio = if (shortSide > limit) limit.toDouble() / shortSide else 1.0
        val w = Math.max(2, ((display[0] * ratio).toInt() / 2) * 2)
        val h = Math.max(2, ((display[1] * ratio).toInt() / 2) * 2)
        return intArrayOf(w, h)
    }

    /** 한 시점의 프레임을 회전·축소해 ARGB 배열로 */
    private fun frameAt(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        rotation: Int,
        width: Int,
        height: Int
    ): IntArray? {
        val raw = runCatching {
            retriever.getFrameAtTime(timeUs.coerceAtLeast(0L), MediaMetadataRetriever.OPTION_CLOSEST)
        }.getOrNull() ?: return null

        var bitmap: Bitmap = raw
        try {
            if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                if (rotated !== bitmap) {
                    bitmap.recycle()
                    bitmap = rotated
                }
            }
            if (bitmap.width != width || bitmap.height != height) {
                val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
                if (scaled !== bitmap) {
                    bitmap.recycle()
                    bitmap = scaled
                }
            }
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            return pixels
        } catch (t: Throwable) {
            Log.w(TAG, "프레임 변환 실패", t)
            return null
        } finally {
            runCatching { if (!bitmap.isRecycled) bitmap.recycle() }
        }
    }
}
