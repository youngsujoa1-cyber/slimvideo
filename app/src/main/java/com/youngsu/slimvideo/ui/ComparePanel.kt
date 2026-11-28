package com.youngsu.slimvideo.ui

import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.android.material.slider.Slider
import com.youngsu.slimvideo.R
import com.youngsu.slimvideo.compress.CompressMath
import java.util.concurrent.Executors

/**
 * 압축 전·후 같은 시점을 **나란히** 보여 주는 비교 카드 (v1.1.0).
 *
 * 슬라이더를 움직이면 원본과 압축본에서 같은 순간의 프레임을 각각 꺼내 나란히 보여 준다.
 * (원본은 자른 구간 안에서, 압축본은 0 부터 시작하는 자기 시간축에서 같은 비율로 찾는다)
 */
class ComparePanel(
    private val host: MainActivity,
    private val sourceUri: Uri,
    private val outputUri: Uri,
    private val sourceBytes: Long,
    private val outputBytes: Long,
    private val sourceDurationUs: Long,
    private val outputDurationUs: Long,
    private val trimStartUs: Long,
    private val trimEndUs: Long
) {

    private val io = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var generation = 0

    private var sourceView: ImageView? = null
    private var outputView: ImageView? = null
    private var timeLabel: android.widget.TextView? = null
    private var slider: Slider? = null

    private var sourceRetriever: MediaMetadataRetriever? = null
    private var outputRetriever: MediaMetadataRetriever? = null

    private val spanUs: Long
        get() {
            val end = if (trimEndUs > trimStartUs) trimEndUs else sourceDurationUs
            return (end - trimStartUs).coerceAtLeast(1L)
        }

    fun build(): View {
        val card = Ui.column(host).apply {
            setPadding(host.dp(14f), host.dp(14f), host.dp(14f), host.dp(10f))
            background = Ui.rounded(
                host, host.getColor(R.color.surface), 22f, host.getColor(R.color.outline), ripple = false
            )
        }

        val head = Ui.row(host)
        head.addView(
            Ui.text(host, host.getString(R.string.compare_title), 13f, host.getColor(R.color.text_primary), bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        head.addView(
            Ui.pill(
                host,
                host.getString(R.string.compare_hint_short),
                host.getColor(R.color.surface_high),
                host.getColor(R.color.text_tertiary),
                9.5f
            )
        )
        card.addView(head)
        card.addView(Ui.spacing(host, 10f))

        val frames = Ui.row(host)
        val source = frameBox(host.getString(R.string.compare_original), CompressMath.formatBytes(sourceBytes), false)
        val output = frameBox(host.getString(R.string.compare_compressed), CompressMath.formatBytes(outputBytes), true)
        frames.addView(source, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = host.dp(6f)
        })
        frames.addView(output, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(frames)

        card.addView(Ui.spacing(host, 10f))

        val label = Ui.text(host, "", 11f, host.getColor(R.color.text_secondary)).apply {
            gravity = Gravity.CENTER
        }
        timeLabel = label
        card.addView(label)

        val bar = Slider(host).apply {
            valueFrom = 0f
            valueTo = 1000f
            value = 0f
            stepSize = 1f
            addOnChangeListener { _, value, fromUser ->
                if (fromUser) {
                    scheduleLoad(value / 1000f)
                }
            }
        }
        slider = bar
        card.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, host.dp(34f)))

        scheduleLoad(0f)
        return card
    }

    private fun frameBox(title: String, sizeLabel: String, highlight: Boolean): View {
        val col = Ui.column(host)
        val titleRow = Ui.row(host)
        titleRow.addView(
            Ui.text(
                host, title, 10.5f,
                if (highlight) host.getColor(R.color.emerald) else host.getColor(R.color.text_tertiary),
                bold = true
            ),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        titleRow.addView(
            Ui.text(host, sizeLabel, 10.5f, host.getColor(R.color.text_secondary), bold = true)
        )
        col.addView(titleRow)
        col.addView(Ui.spacing(host, 5f))

        val box = FrameLayout(host).apply {
            background = GradientDrawable().apply {
                cornerRadius = host.dpf(14f)
                setColor(host.getColor(R.color.surface_high))
            }
            clipToOutline = true
        }
        val image = ImageView(host).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        box.addView(image)
        val loading = Ui.text(host, host.getString(R.string.compare_loading), 9.5f, host.getColor(R.color.text_tertiary)).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
            )
        }
        box.addView(loading)
        box.tag = loading
        col.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, host.dp(118f)))

        if (highlight) outputView = image else sourceView = image
        return col
    }

    private var pending: Runnable? = null

    private fun scheduleLoad(position: Float) {
        pending?.let { mainHandler.removeCallbacks(it) }
        val task = Runnable { load(position) }
        pending = task
        mainHandler.postDelayed(task, 90L)
    }

    private fun load(position: Float) {
        val gen = ++generation
        val sourceTimeUs = trimStartUs + (spanUs * position).toLong()
        val outputTimeUs = (outputDurationUs * position).toLong()
        updateTimeLabel(sourceTimeUs)
        runCatching {
            io.execute {
            val source = frame(sourceUri, sourceTimeUs, isSource = true)
            val output = frame(outputUri, outputTimeUs, isSource = false)
            mainHandler.post {
                if (gen != generation) return@post
                if (source != null) {
                    sourceView?.setImageBitmap(source)
                    (sourceView?.parent as? View)?.let { hideLoading(it) }
                }
                if (output != null) {
                    outputView?.setImageBitmap(output)
                    (outputView?.parent as? View)?.let { hideLoading(it) }
                }
            }
            }
        }
    }

    private fun hideLoading(box: View) {
        if (box is FrameLayout && box.childCount > 1) box.getChildAt(1).visibility = View.GONE
    }

    private fun frame(uri: Uri, timeUs: Long, isSource: Boolean): Bitmap? {
        val retriever = if (isSource) {
            sourceRetriever ?: openRetriever(uri)?.also { sourceRetriever = it }
        } else {
            outputRetriever ?: openRetriever(uri)?.also { outputRetriever = it }
        } ?: return null
        return runCatching {
            retriever.getFrameAtTime(timeUs.coerceAtLeast(0L), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }.getOrNull()
    }

    private fun openRetriever(uri: Uri): MediaMetadataRetriever? {
        val retriever = MediaMetadataRetriever()
        return runCatching {
            retriever.setDataSource(host, uri)
            retriever
        }.getOrElse {
            runCatching { retriever.release() }
            null
        }
    }

    private fun updateTimeLabel(sourceTimeUs: Long) {
        val text = "${CompressMath.formatDuration(sourceTimeUs)} / ${CompressMath.formatDuration(trimStartUs + spanUs)}"
        timeLabel?.text = text
    }

    fun release() {
        pending?.let { mainHandler.removeCallbacks(it) }
        io.execute {
            runCatching { sourceRetriever?.release() }
            runCatching { outputRetriever?.release() }
            sourceRetriever = null
            outputRetriever = null
        }
        io.shutdown()
    }
}
