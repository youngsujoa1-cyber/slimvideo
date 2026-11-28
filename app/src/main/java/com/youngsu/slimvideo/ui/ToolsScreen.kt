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
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.slider.RangeSlider
import com.youngsu.slimvideo.R
import com.youngsu.slimvideo.compress.CompressMath
import com.youngsu.slimvideo.compress.GifMaker
import com.youngsu.slimvideo.compress.ToolError
import com.youngsu.slimvideo.compress.ToolManager
import com.youngsu.slimvideo.compress.VideoInfo
import com.youngsu.slimvideo.data.Session
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * 도구 탭 (v1.1.1) — 영상 → GIF 움짤, 영상 → 오디오(.m4a).
 *
 * 고른 영상에서 구간·해상도·FPS 를 정해 가볍게 만든다. 상태는 [ToolManager] 하나만 본다.
 *
 * v1.1.1 부터는 영상을 아직 고르지 않아도 두 도구 카드가 늘 보이고, 카드를 누르면
 * 바로 영상 선택창이 떠서 고른 영상으로 그 도구가 이어진다.
 */
class ToolsScreen(host: MainActivity) : Screen(host) {

    override val view: FrameLayout = FrameLayout(host).apply {
        setBackgroundColor(host.getColor(R.color.bg))
    }

    private val io = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var attachTop = 0
    private var lastRenderedKey: String? = null

    /** 고른 도구 (null 이면 아직 안 고름) */
    private var tool: ToolManager.Kind? = null
    /** 도구를 누른 뒤 옵션 화면으로 내려 줄지 */
    private var scrollToOptions = false
    private var gifShortSide = 360
    private var gifFps = 12
    /** 오디오: true 면 구간 선택 */
    private var audioPart = false
    private var trimStartUs = 0L
    private var trimEndUs = 0L

    private var trimStartLabel: TextView? = null
    private var trimEndLabel: TextView? = null
    private var trimLengthLabel: TextView? = null
    private var frameCountLabel: TextView? = null
    private var rangeSlider: RangeSlider? = null

    private var runningBuilt = false
    private var percentLabel: TextView? = null
    private var stageLabel: TextView? = null
    private var progressBar: ProgressBar? = null

    private val thumbCache = HashMap<Uri, Bitmap?>()

    init {
        host.lifecycleScope.launch {
            ToolManager.state.collect { render() }
        }
    }

    override fun refresh() {
        render()
    }

    override fun setSystemInsets(top: Int) {
        if (top == attachTop) return
        attachTop = top
        val child = view.getChildAt(0) ?: return
        val content = if (child is ScrollView) child.getChildAt(0) else child
        (content as? View)?.updatePadding(top = attachTop + dp(10f))
    }

    // --------------------------------------------------------------- render

    private fun render() {
        if (view.isInLayout) {
            view.post { render() }
            return
        }
        val state = ToolManager.state.value
        if (state is ToolManager.State.Running && runningBuilt) {
            percentLabel?.text = host.getString(R.string.progress_percent, state.progress)
            progressBar?.progress = state.progress
            return
        }
        runningBuilt = false

        val key = stateKey(state)
        if (key == lastRenderedKey) return
        lastRenderedKey = key

        val scrollPos = (view.getChildAt(0) as? ScrollView)?.scrollY ?: 0
        view.removeAllViews()
        val child: View = when (state) {
            is ToolManager.State.Running -> buildRunning(state)
            is ToolManager.State.Success -> buildSuccess(state)
            else -> buildIdle(state)
        }
        view.addView(
            child,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        (child as? ScrollView)?.scrollTo(0, scrollPos)
    }

    private fun stateKey(state: ToolManager.State): String = when (state) {
        is ToolManager.State.Running -> "run-${state.kind}-${state.progress}"
        is ToolManager.State.Success -> "ok-${state.kind}-${state.uri}"
        is ToolManager.State.Failure -> "fail-${state.kind}-${state.error}-${state.detail}"
        is ToolManager.State.Cancelled -> "cancel-${state.kind}"
        ToolManager.State.Idle ->
            "idle-" + (Session.info?.uri?.toString() ?: "-") + "-$tool-$gifShortSide-$gifFps-$audioPart-$trimStartUs-$trimEndUs"
    }

    // ---------------------------------------------------------------- idle

    private fun buildIdle(state: ToolManager.State): View {
        val scroll = ScrollView(host).apply { isFillViewport = true }
        val col = Ui.column(host).apply {
            setPadding(dp(20f), attachTop + dp(10f), dp(20f), dp(28f))
        }
        scroll.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        col.addView(
            Ui.text(host, host.getString(R.string.tools_title), 21f, host.getColor(R.color.text_primary), bold = true)
        )
        col.addView(
            Ui.text(host, host.getString(R.string.tools_subtitle), 12f, host.getColor(R.color.text_secondary)).apply {
                setPadding(0, dp(4f), 0, 0)
            }
        )
        col.addView(Ui.spacing(host, 14f))

        if (state is ToolManager.State.Failure) {
            col.addView(buildBanner(toolErrorText(state.error), error = true))
            col.addView(Ui.spacing(host, 12f))
        }
        if (state is ToolManager.State.Cancelled) {
            col.addView(buildBanner(host.getString(R.string.cancelled), error = false))
            col.addView(Ui.spacing(host, 12f))
        }

        val info = Session.info
        if (info == null) {
            // v1.1.1 — 영상을 아직 고르지 않아도 도구 목록은 늘 보여 준다
            col.addView(buildPickCard())
            col.addView(Ui.spacing(host, 18f))
            addToolOptions(col)
            if (tool != null) {
                col.addView(Ui.spacing(host, 12f))
                col.addView(
                    Ui.text(host, host.getString(R.string.tool_need_video), 11.5f, host.getColor(R.color.text_tertiary)).apply {
                        setLineSpacing(dp(2f).toFloat(), 1f)
                    }
                )
            }
            return scroll
        }

        col.addView(buildVideoCard(info))
        col.addView(Ui.spacing(host, 18f))

        addToolOptions(col)

        var optionsView: View? = null
        when (tool) {
            ToolManager.Kind.GIF -> {
                col.addView(Ui.spacing(host, 16f))
                val options = buildGifOptions(info)
                col.addView(options)
                optionsView = options
            }
            ToolManager.Kind.AUDIO -> {
                col.addView(Ui.spacing(host, 16f))
                val options = buildAudioOptions(info)
                col.addView(options)
                optionsView = options
            }
            null -> Unit
        }
        val target = optionsView
        if (scrollToOptions && target != null) {
            scrollToOptions = false
            scroll.post { scroll.smoothScrollTo(0, (target.top - dp(6f)).coerceAtLeast(0)) }
        }
        return scroll
    }

    /** 도구 목록 — 영상이 있든 없든 늘 같은 두 장을 보여 준다 */
    private fun addToolOptions(col: LinearLayout) {
        col.addView(Ui.sectionTitle(host, host.getString(R.string.tools_choose)))
        col.addView(Ui.spacing(host, 8f))
        col.addView(toolOption(ToolManager.Kind.GIF, R.string.tool_gif_title, R.string.tool_gif_desc, R.drawable.ic_gif))
        col.addView(Ui.spacing(host, 8f))
        col.addView(toolOption(ToolManager.Kind.AUDIO, R.string.tool_audio_title, R.string.tool_audio_desc, R.drawable.ic_music))
    }

    private fun buildPickCard(): View {
        val card = Ui.row(host).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16f), dp(18f), dp(16f), dp(18f))
            background = Ui.rounded(host, host.getColor(R.color.surface_alt), 22f, host.getColor(R.color.outline))
        }
        val circle = Ui.circle(host, 48f, host.getColor(R.color.accent_dim))
        circle.addView(Ui.icon(host, R.drawable.ic_video, 24f, host.getColor(R.color.accent)).apply {
            layoutParams = FrameLayout.LayoutParams(dp(24f), dp(24f), Gravity.CENTER)
        })
        card.addView(circle)
        val texts = Ui.column(host).apply {
            addView(Ui.text(host, host.getString(R.string.pick_video), 16f, host.getColor(R.color.text_primary), bold = true))
            addView(Ui.text(host, host.getString(R.string.tool_pick_hint), 11.5f, host.getColor(R.color.text_tertiary)).apply {
                setPadding(0, dp(4f), 0, 0)
            })
        }
        card.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(14f)
        })
        card.addView(Ui.icon(host, R.drawable.ic_arrow_down, 18f, host.getColor(R.color.text_tertiary)).apply {
            rotation = -90f
        })
        Ui.clickable(card) { host.pickVideos() }
        return card
    }

    private fun buildVideoCard(info: VideoInfo): View {
        val card = Ui.row(host).apply {
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            background = Ui.rounded(host, host.getColor(R.color.surface_alt), 20f, host.getColor(R.color.outline))
        }
        val thumb = Ui.roundedImage(host, 14f)
        card.addView(thumb, LinearLayout.LayoutParams(dp(64f), dp(64f)))
        loadThumbnail(info.uri, thumb)
        val texts = Ui.column(host).apply {
            addView(Ui.text(host, info.displayName, 13f, host.getColor(R.color.text_primary), bold = true, maxLines = 1))
            addView(
                Ui.text(
                    host,
                    CompressMath.formatBytes(info.sizeBytes) + " · " +
                        CompressMath.formatDuration(info.durationUs) +
                        if (info.hasAudio) "" else " · " + host.getString(R.string.info_audio_none),
                    10.5f,
                    host.getColor(R.color.text_secondary)
                ).apply { setPadding(0, dp(3f), 0, 0) }
            )
        }
        card.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(10f)
        })
        val change = Ui.text(host, host.getString(R.string.pick_change), 11f, host.getColor(R.color.accent), bold = true).apply {
            setPadding(dp(8f), dp(6f), 0, dp(6f))
        }
        Ui.clickable(change) { host.pickVideos() }
        card.addView(change)
        return card
    }

    private fun toolOption(kind: ToolManager.Kind, titleRes: Int, descRes: Int, iconRes: Int): View {
        val selected = tool == kind
        val card = Ui.row(host).apply {
            setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
            background = Ui.rounded(
                host,
                if (selected) host.getColor(R.color.accent_dim) else host.getColor(R.color.surface),
                18f,
                if (selected) host.getColor(R.color.accent) else host.getColor(R.color.outline)
            )
        }
        val circle = Ui.circle(host, 38f, if (selected) host.getColor(R.color.accent) else host.getColor(R.color.surface_high))
        circle.addView(
            Ui.icon(host, iconRes, 18f, if (selected) host.getColor(R.color.on_accent) else host.getColor(R.color.text_secondary)).apply {
                layoutParams = FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.CENTER)
            }
        )
        card.addView(circle)
        val texts = Ui.column(host).apply {
            addView(Ui.text(host, host.getString(titleRes), 14f, host.getColor(R.color.text_primary), bold = true))
            addView(Ui.text(host, host.getString(descRes), 11f, host.getColor(R.color.text_secondary)).apply {
                setPadding(0, dp(3f), 0, 0)
            })
        }
        card.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(12f)
        })
        Ui.clickable(card) {
            tool = kind
            scrollToOptions = true
            lastRenderedKey = null
            render()
            // 영상이 아직 없으면 곧바로 선택창을 띄운다 — 고르면 이 도구로 이어진다
            if (Session.info == null) host.pickVideos()
        }
        return card
    }

    // ------------------------------------------------------------- GIF

    private fun buildGifOptions(info: VideoInfo): View {
        val wrap = Ui.column(host)
        wrap.addView(buildTrimCard(info))
        wrap.addView(Ui.spacing(host, 14f))

        wrap.addView(Ui.sectionTitle(host, host.getString(R.string.gif_size)))
        wrap.addView(Ui.spacing(host, 8f))
        val sizes = listOf(480, 360, 240)
        val sizeRow = Ui.row(host)
        sizes.forEachIndexed { index, px ->
            val selected = gifShortSide == px
            val chip = chip(host.getString(R.string.gif_size_value, px), selected)
            Ui.clickable(chip) {
                gifShortSide = px
                lastRenderedKey = null
                render()
            }
            sizeRow.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index < sizes.size - 1) rightMargin = dp(8f)
            })
        }
        wrap.addView(sizeRow)
        wrap.addView(Ui.spacing(host, 14f))

        wrap.addView(Ui.sectionTitle(host, host.getString(R.string.gif_fps)))
        wrap.addView(Ui.spacing(host, 8f))
        val fpsList = listOf(15, 12, 8)
        val fpsRow = Ui.row(host)
        fpsList.forEachIndexed { index, value ->
            val selected = gifFps == value
            val chip = chip("$value fps", selected)
            Ui.clickable(chip) {
                gifFps = value
                lastRenderedKey = null
                render()
            }
            fpsRow.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index < fpsList.size - 1) rightMargin = dp(8f)
            })
        }
        wrap.addView(fpsRow)

        val range = trimRange(info)
        val spanUs = range[1] - range[0]
        val frames = GifMaker.frameCount(spanUs, gifFps)
        val estimate = Ui.text(
            host,
            host.getString(R.string.gif_frames, frames) + " · " +
                host.getString(R.string.gif_size_estimate, estimateGifSize(frames, gifShortSide)),
            11f,
            host.getColor(R.color.text_tertiary)
        ).apply {
            setPadding(0, dp(10f), 0, 0)
            setLineSpacing(dp(2f).toFloat(), 1f)
        }
        frameCountLabel = estimate
        wrap.addView(estimate)
        wrap.addView(Ui.spacing(host, 12f))

        wrap.addView(
            Ui.button(host, host.getString(R.string.gif_make), primary = true, iconRes = R.drawable.ic_gif) {
                host.beginTool {
                    ToolManager.makeGif(host, info, range[0], range[1], gifShortSide, gifFps)
                }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        return wrap
    }

    /** 프레임 수·크기로 대략적인 GIF 용량 (색 256개 기준, 경험값) */
    private fun estimateGifSize(frames: Int, shortSide: Int): String {
        val longSide = (shortSide * 16 / 9.0).toInt()
        val pixels = shortSide.toLong() * longSide
        // 한 프레임당 평균 0.22바이트/픽셀 정도로 압축된다
        val bytes = frames * (pixels * 0.22).toLong() + 4096L
        return CompressMath.formatBytes(bytes)
    }

    // ------------------------------------------------------------- AUDIO

    private fun buildAudioOptions(info: VideoInfo): View {
        val wrap = Ui.column(host)
        wrap.addView(Ui.sectionTitle(host, host.getString(R.string.audio_range)))
        wrap.addView(Ui.spacing(host, 8f))
        val row = Ui.row(host)
        val whole = chip(host.getString(R.string.audio_whole), !audioPart)
        Ui.clickable(whole) {
            audioPart = false
            trimStartUs = 0L
            trimEndUs = 0L
            lastRenderedKey = null
            render()
        }
        row.addView(whole, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8f) })
        val part = chip(host.getString(R.string.audio_part), audioPart)
        Ui.clickable(part) {
            audioPart = true
            lastRenderedKey = null
            render()
        }
        row.addView(part, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        wrap.addView(row)

        if (!info.hasAudio) {
            wrap.addView(Ui.spacing(host, 12f))
            wrap.addView(buildBanner(host.getString(R.string.audio_failed), error = true))
            return wrap
        }

        if (audioPart) {
            wrap.addView(Ui.spacing(host, 12f))
            wrap.addView(buildTrimCard(info))
        }

        wrap.addView(Ui.spacing(host, 14f))
        val range = if (audioPart) trimRange(info) else longArrayOf(0L, info.durationUs)
        val format = if (info.audioMime == "audio/mp4a-latm") "AAC" else info.audioCodecLabel.ifBlank { "AAC" }
        wrap.addView(
            Ui.text(
                host,
                host.getString(R.string.audio_info, format, CompressMath.formatDuration(range[1] - range[0])),
                11f,
                host.getColor(R.color.text_tertiary)
            )
        )
        wrap.addView(Ui.spacing(host, 12f))
        wrap.addView(
            Ui.button(host, host.getString(R.string.audio_make), primary = true, iconRes = R.drawable.ic_music) {
                host.beginTool { ToolManager.extractAudio(host, info, range[0], range[1]) }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        return wrap
    }

    // ------------------------------------------------------------- trim

    private fun trimRange(info: VideoInfo): LongArray {
        val start = if (trimStartUs in 0 until info.durationUs) trimStartUs else 0L
        val end = if (trimEndUs in (start + 1)..info.durationUs) trimEndUs else info.durationUs
        return longArrayOf(start, end)
    }

    private fun buildTrimCard(info: VideoInfo): View {
        val durationSec = (info.durationUs / 1_000_000.0).toFloat().coerceAtLeast(1f)
        val range = trimRange(info)
        val card = Ui.column(host).apply {
            setPadding(dp(14f), dp(12f), dp(14f), dp(6f))
            background = Ui.rounded(host, host.getColor(R.color.surface_alt), 20f, host.getColor(R.color.outline), ripple = false)
        }
        val head = Ui.row(host)
        head.addView(
            Ui.text(host, host.getString(R.string.section_trim), 12.5f, host.getColor(R.color.text_primary), bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val reset = Ui.pill(
            host,
            host.getString(R.string.trim_full),
            host.getColor(R.color.surface_high),
            host.getColor(R.color.text_secondary),
            10f
        )
        Ui.clickable(reset) {
            trimStartUs = 0L
            trimEndUs = 0L
            rangeSlider?.values = listOf(0f, durationSec)
            updateTrimLabels(info)
        }
        head.addView(reset)
        card.addView(head)
        card.addView(
            Ui.text(host, host.getString(R.string.trim_hint), 10.5f, host.getColor(R.color.text_tertiary)).apply {
                setPadding(0, dp(4f), 0, 0)
            }
        )

        val times = Ui.row(host).apply { setPadding(0, dp(6f), 0, 0) }
        val startLabel = Ui.text(host, "", 11.5f, host.getColor(R.color.accent), bold = true)
        val endLabel = Ui.text(host, "", 11.5f, host.getColor(R.color.accent), bold = true).apply { gravity = Gravity.END }
        times.addView(startLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        times.addView(endLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(times)
        trimStartLabel = startLabel
        trimEndLabel = endLabel

        val slider = RangeSlider(host).apply {
            valueFrom = 0f
            valueTo = durationSec
            values = listOf(range[0] / 1_000_000f, range[1] / 1_000_000f)
            addOnChangeListener { _, _, fromUser ->
                if (!fromUser) return@addOnChangeListener
                val current = this@apply.values
                val start = current.firstOrNull() ?: 0f
                val end = current.lastOrNull() ?: durationSec
                if (end - start < 0.5f) return@addOnChangeListener
                trimStartUs = if (start < 0.1f) 0L else (start * 1_000_000L).toLong()
                trimEndUs = if (end > durationSec - 0.1f) 0L else (end * 1_000_000L).toLong()
                updateTrimLabels(info)
                lastRenderedKey = null
                updateFrameEstimate(info)
            }
        }
        rangeSlider = slider
        card.addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36f)))

        val lengthLabel = Ui.text(host, "", 10.5f, host.getColor(R.color.text_secondary)).apply {
            gravity = Gravity.CENTER
        }
        trimLengthLabel = lengthLabel
        card.addView(lengthLabel)
        updateTrimLabels(info)
        return card
    }

    private fun updateTrimLabels(info: VideoInfo) {
        val range = trimRange(info)
        trimStartLabel?.text = CompressMath.formatDuration(range[0])
        trimEndLabel?.text = CompressMath.formatDuration(range[1])
        trimLengthLabel?.text = host.getString(R.string.trim_selected, CompressMath.formatDuration(range[1] - range[0]))
    }

    private fun updateFrameEstimate(info: VideoInfo) {
        val range = trimRange(info)
        val frames = GifMaker.frameCount(range[1] - range[0], gifFps)
        frameCountLabel?.text = host.getString(R.string.gif_frames, frames) + " · " +
            host.getString(R.string.gif_size_estimate, estimateGifSize(frames, gifShortSide))
    }

    // ------------------------------------------------------------ running

    private fun buildRunning(state: ToolManager.State.Running): View {
        runningBuilt = true
        val col = Ui.column(host).apply {
            gravity = Gravity.CENTER
            setPadding(dp(28f), attachTop + dp(24f), dp(28f), dp(28f))
        }
        val circle = Ui.circle(host, 180f, host.getColor(R.color.surface_alt), host.getColor(R.color.outline))
        val progress = ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            this.progress = state.progress
            progressDrawable = host.getDrawable(R.drawable.progress_compress)
        }
        val percent = Ui.text(
            host, host.getString(R.string.progress_percent, state.progress), 42f,
            host.getColor(R.color.text_primary), bold = true
        ).apply { gravity = Gravity.CENTER }
        val stage = Ui.text(
            host,
            host.getString(
                if (state.kind == ToolManager.Kind.GIF) R.string.gif_making else R.string.audio_making
            ),
            11.5f,
            host.getColor(R.color.text_secondary)
        ).apply { gravity = Gravity.CENTER }
        percentLabel = percent
        stageLabel = stage
        progressBar = progress

        circle.addView(percent, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER; topMargin = dp(-12f) })
        circle.addView(stage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER; topMargin = dp(44f) })
        circle.addView(progress, FrameLayout.LayoutParams(dp(132f), dp(9f), Gravity.CENTER).apply {
            topMargin = dp(72f)
        })
        col.addView(circle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER_HORIZONTAL })
        col.addView(Ui.spacing(host, 22f))
        col.addView(
            Ui.text(host, host.getString(R.string.compressing_hint), 11f, host.getColor(R.color.text_tertiary)).apply {
                gravity = Gravity.CENTER
                setLineSpacing(dp(2f).toFloat(), 1f)
            }
        )
        col.addView(Ui.spacing(host, 22f))
        col.addView(
            Ui.button(host, host.getString(R.string.cancel), primary = false) { ToolManager.cancel() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        return col
    }

    // ------------------------------------------------------------ success

    private fun buildSuccess(state: ToolManager.State.Success): View {
        val scroll = ScrollView(host).apply { isFillViewport = true }
        val col = Ui.column(host).apply {
            setPadding(dp(20f), attachTop + dp(10f), dp(20f), dp(28f))
        }
        scroll.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val head = Ui.row(host)
        val check = Ui.circle(host, 34f, host.getColor(R.color.emerald_dim))
        check.addView(Ui.icon(host, R.drawable.ic_check, 18f, host.getColor(R.color.emerald)).apply {
            layoutParams = FrameLayout.LayoutParams(dp(18f), dp(18f), Gravity.CENTER)
        })
        head.addView(check)
        head.addView(
            Ui.text(
                host,
                host.getString(if (state.kind == ToolManager.Kind.GIF) R.string.gif_done else R.string.audio_done),
                19f,
                host.getColor(R.color.text_primary),
                bold = true
            ).apply { setPadding(dp(10f), 0, 0, 0) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        col.addView(head)
        col.addView(Ui.spacing(host, 16f))

        val card = Ui.column(host).apply {
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
            background = Ui.rounded(host, host.getColor(R.color.surface_alt), 20f, host.getColor(R.color.outline), ripple = false)
        }
        card.addView(
            Ui.text(host, state.name, 13f, host.getColor(R.color.text_primary), bold = true, maxLines = 2)
        )
        card.addView(
            Ui.text(
                host,
                CompressMath.formatBytes(state.bytes) + " · " +
                    if (state.kind == ToolManager.Kind.GIF) "GIF" else "M4A",
                11.5f,
                host.getColor(R.color.text_secondary)
            ).apply { setPadding(0, dp(4f), 0, 0) }
        )
        card.addView(
            Ui.text(
                host,
                host.getString(
                    if (state.kind == ToolManager.Kind.GIF) R.string.gif_save_folder else R.string.audio_save_folder
                ),
                10.5f,
                host.getColor(R.color.text_tertiary)
            ).apply { setPadding(0, dp(6f), 0, 0) }
        )
        col.addView(card)
        col.addView(Ui.spacing(host, 14f))

        val actions = Ui.row(host)
        val share = Ui.button(host, host.getString(R.string.share), primary = false, iconRes = R.drawable.ic_share) {
            host.shareFile(state.uri, if (state.kind == ToolManager.Kind.GIF) "image/gif" else "audio/mp4")
        }
        val open = Ui.button(host, host.getString(R.string.open), primary = false, iconRes = R.drawable.ic_play) {
            if (state.kind == ToolManager.Kind.GIF) {
                host.openFile(state.uri, "image/gif")
            } else {
                host.openFile(state.uri, "audio/mp4")
            }
        }
        actions.addView(share, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(8f) })
        actions.addView(open, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(actions)

        col.addView(Ui.spacing(host, 10f))
        col.addView(
            Ui.button(host, host.getString(R.string.tool_another), primary = true) {
                ToolManager.reset()
                lastRenderedKey = null
                render()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        return scroll
    }

    // ------------------------------------------------------------ helpers

    private fun chip(label: String, selected: Boolean): TextView =
        Ui.text(
            host,
            label,
            12f,
            if (selected) host.getColor(R.color.on_accent) else host.getColor(R.color.text_primary),
            bold = true
        ).apply {
            gravity = Gravity.CENTER
            setPadding(dp(10f), dp(11f), dp(10f), dp(11f))
            background = GradientDrawable().apply {
                cornerRadius = host.dpf(14f)
                setColor(if (selected) host.getColor(R.color.accent) else host.getColor(R.color.surface_high))
            }
        }

    private fun buildBanner(message: String, error: Boolean): View {
        val bg = if (error) host.getColor(R.color.danger_dim) else host.getColor(R.color.surface_alt)
        val fg = if (error) host.getColor(R.color.danger) else host.getColor(R.color.text_secondary)
        return Ui.text(host, message, 12f, fg).apply {
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = Ui.rounded(host, bg, 14f, ripple = false)
        }
    }

    private fun toolErrorText(error: ToolError): String = when (error) {
        ToolError.NO_AUDIO -> host.getString(R.string.audio_failed)
        ToolError.UNREADABLE -> host.getString(R.string.error_read)
        ToolError.STORAGE -> host.getString(R.string.error_storage)
        ToolError.CANCELLED -> host.getString(R.string.cancelled)
        ToolError.ENGINE -> host.getString(R.string.gif_failed)
    }

    private fun loadThumbnail(uri: Uri, target: ImageView) {
        if (thumbCache.containsKey(uri)) {
            thumbCache[uri]?.let { target.setImageBitmap(it) }
            return
        }
        io.execute {
            val retriever = MediaMetadataRetriever()
            val bitmap: Bitmap? = try {
                retriever.setDataSource(host, uri)
                retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } catch (t: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            }
            mainHandler.post {
                thumbCache[uri] = bitmap
                if (bitmap != null) target.setImageBitmap(bitmap)
            }
        }
    }

    private fun dp(value: Float): Int = host.dp(value)
}
