package com.youngsu.slimvideo.ui

import android.graphics.Bitmap
import android.graphics.Color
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.RangeSlider
import com.youngsu.slimvideo.R
import com.youngsu.slimvideo.compress.CompressError
import com.youngsu.slimvideo.compress.CompressManager
import com.youngsu.slimvideo.compress.CompressMath
import com.youngsu.slimvideo.compress.CompressRequest
import com.youngsu.slimvideo.compress.CompressResult
import com.youngsu.slimvideo.compress.MediaProbe
import com.youngsu.slimvideo.compress.VideoInfo
import com.youngsu.slimvideo.data.AppPrefs
import com.youngsu.slimvideo.data.Session
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * 압축 탭 (v1.1.0).
 *
 * 고르기(한 개·여러 개) → 구간 자르기 → 옵션 → 진행(대기열) → 결과(전/후 비교).
 * 상태는 [CompressManager] 하나만 본다.
 */
class HomeScreen(host: MainActivity) : Screen(host) {

    override val view: FrameLayout = FrameLayout(host).apply {
        setBackgroundColor(host.getColor(R.color.bg))
    }

    private val prefs = AppPrefs.get(host)
    private val io = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var mode = prefs.defaultMode
    private var codec = prefs.defaultCodec
    private var targetMb = prefs.targetMegabytes
    private var hevcAvailable: Boolean? = null
    private val thumbCache = HashMap<Uri, Bitmap?>()
    private var lastRenderedKey: String? = null
    private var attachTop = 0

    /** 구간 자르기 — 원본 시각(마이크로초), 둘 다 0 이면 전체 */
    private var trimStartUs = 0L
    private var trimEndUs = 0L
    private var probing = false

    // 진행 화면에서 숫자만 바꾸기 위한 참조
    private var runningBuilt = false
    private var overallLabel: TextView? = null
    private var stageLabel: TextView? = null
    private var progressBar: ProgressBar? = null
    private var currentLabel: TextView? = null
    private var queueRows: MutableList<Pair<TextView, TextView>> = mutableListOf()

    // 구간 자르기 카드에서 숫자만 바꾸기 위한 참조
    private var trimStartLabel: TextView? = null
    private var trimEndLabel: TextView? = null
    private var trimLengthLabel: TextView? = null
    private var estimateLabel: TextView? = null
    private var rangeSlider: RangeSlider? = null

    init {
        checkHevcSupport()
        host.lifecycleScope.launch {
            CompressManager.state.collect { render() }
        }
    }

    // ------------------------------------------------------------------ API

    fun loadVideo(uri: Uri) = loadVideos(listOf(uri))

    /** 고른 영상(들)을 읽어 화면을 채운다 */
    fun loadVideos(uris: List<Uri>, onLoaded: (() -> Unit)? = null) {
        if (uris.isEmpty()) return
        CompressManager.reset()
        Session.clear()
        trimStartUs = 0L
        trimEndUs = 0L
        probing = true
        lastRenderedKey = null
        render()
        io.execute {
            val infos = ArrayList<VideoInfo>()
            var failed = 0
            for (uri in uris) {
                val info = runCatching { MediaProbe.probe(host, uri) }.getOrNull()
                if (info != null) infos.add(info) else failed++
            }
            mainHandler.post {
                probing = false
                Session.setAll(infos)
                if (infos.isEmpty()) {
                    host.toast(host.getString(R.string.error_unsupported))
                } else if (failed > 0) {
                    host.toast(host.getString(R.string.probe_partial, failed))
                }
                lastRenderedKey = null
                render()
                onLoaded?.invoke()
            }
        }
    }

    override fun refresh() {
        render()
    }

    /**
     * 상태바 높이가 바뀌면 **여백만** 고친다.
     * 화면을 통째로 다시 만들면(removeAllViews + addView) 아직 측정되지 않은 뷰가 그려져 빈 화면이 된다.
     */
    override fun setSystemInsets(top: Int) {
        if (top == attachTop) return
        attachTop = top
        val child = view.getChildAt(0) ?: return
        val content = if (child is ScrollView) child.getChildAt(0) else child
        (content as? View)?.updatePadding(top = attachTop + dp2(10f))
    }

    // --------------------------------------------------------------- render

    private fun render() {
        if (view.isInLayout) {
            view.post { render() }
            return
        }
        val state = CompressManager.state.value

        if (state is CompressManager.State.Running && runningBuilt) {
            updateRunning(state)
            return
        }
        runningBuilt = false

        val key = stateKey(state)
        if (key == lastRenderedKey) return
        lastRenderedKey = key

        val scrollPos = (view.getChildAt(0) as? ScrollView)?.scrollY ?: 0
        view.removeAllViews()
        val child: View = when (state) {
            is CompressManager.State.Running -> buildRunning(state)
            is CompressManager.State.Success -> buildResult(state)
            else -> buildIdle(state)
        }
        view.addView(
            child,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        (child as? ScrollView)?.scrollTo(0, scrollPos)
        applyTopInset(child)
    }

    private fun applyTopInset(child: View) {
        if (child is ScrollView && child.childCount > 0) {
            child.getChildAt(0).updatePadding(top = attachTop + dp2(10f))
        }
    }

    private fun stateKey(state: CompressManager.State): String = when (state) {
        is CompressManager.State.Running -> "run-${state.index}-${state.items.size}"
        is CompressManager.State.Success ->
            "ok-" + state.results.joinToString("|") { it.outputUri.toString() } + "-" + state.failed.size
        is CompressManager.State.Failure -> "fail-${state.error}-${state.detail}"
        CompressManager.State.Cancelled -> "cancel"
        CompressManager.State.Idle ->
            "idle-" + Session.infos.joinToString("|") { it.uri.toString() + it.sizeBytes } +
                "-$mode-$codec-$targetMb-$trimStartUs-$trimEndUs-$probing"
    }

    // ---------------------------------------------------------------- idle

    private fun buildIdle(state: CompressManager.State): View {
        val scroll = ScrollView(host).apply { isFillViewport = true }
        val col = Ui.column(host).apply {
            setPadding(dp2(20f), attachTop + dp2(10f), dp2(20f), dp2(28f))
        }
        scroll.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        col.addView(buildHeader())
        col.addView(Ui.spacing(host, 18f))

        if (state is CompressManager.State.Failure) {
            col.addView(buildBanner(errorText(state.error), error = true))
            val detail = state.detail?.takeIf { text -> text.isNotBlank() }
            if (detail != null) {
                col.addView(
                    Ui.text(
                        host,
                        host.getString(R.string.error_detail, detail.take(180)),
                        10.5f,
                        host.getColor(R.color.text_tertiary)
                    ).apply {
                        setPadding(dp2(4f), dp2(6f), dp2(4f), 0)
                        setLineSpacing(dp2(2f).toFloat(), 1f)
                    }
                )
            }
            col.addView(Ui.spacing(host, 14f))
        }
        if (state is CompressManager.State.Cancelled) {
            col.addView(buildBanner(host.getString(R.string.cancelled), error = false))
            col.addView(Ui.spacing(host, 14f))
        }

        val infos = Session.infos
        when {
            probing -> col.addView(buildBanner(host.getString(R.string.probe_reading), error = false))
            infos.isEmpty() -> col.addView(buildPickCard())
            infos.size == 1 -> col.addView(buildSingleVideoCard(infos.first()))
            else -> col.addView(buildQueueCard(infos))
        }
        col.addView(Ui.spacing(host, 18f))

        if (infos.size == 1 && infos.first().durationUs > 1_000_000L) {
            col.addView(buildTrimCard(infos.first()))
            col.addView(Ui.spacing(host, 20f))
        }

        col.addView(Ui.sectionTitle(host, host.getString(R.string.section_mode)))
        col.addView(Ui.spacing(host, 10f))
        ModeOption.entries.forEach { option ->
            col.addView(buildModeCard(option))
            col.addView(Ui.spacing(host, 8f))
        }

        col.addView(Ui.spacing(host, 12f))
        col.addView(Ui.sectionTitle(host, host.getString(R.string.section_codec)))
        col.addView(Ui.spacing(host, 10f))
        col.addView(buildCodecSelector())

        if (mode == CompressMath.MODE_TARGET) {
            col.addView(Ui.spacing(host, 18f))
            col.addView(Ui.sectionTitle(host, host.getString(R.string.section_target)))
            col.addView(Ui.spacing(host, 10f))
            col.addView(buildTargetChips())
            col.addView(Ui.spacing(host, 8f))
            col.addView(
                Ui.label(host, host.getString(R.string.target_hint), host.getColor(R.color.text_tertiary)).apply {
                    setLineSpacing(dp2(2f).toFloat(), 1f)
                }
            )
        }

        col.addView(Ui.spacing(host, 20f))
        col.addView(buildEstimate())
        col.addView(Ui.spacing(host, 14f))
        col.addView(buildStartButton())
        return scroll
    }

    private fun buildHeader(): View {
        val row = Ui.row(host)
        val logo = ImageView(host).apply {
            setImageResource(R.drawable.hero_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        row.addView(logo, LinearLayout.LayoutParams(dp2(46f), dp2(46f)))

        val titles = Ui.column(host).apply {
            addView(
                Ui.text(host, host.getString(R.string.home_title), 22f, host.getColor(R.color.text_primary), bold = true)
            )
            addView(
                Ui.text(host, host.getString(R.string.home_subtitle), 12.5f, host.getColor(R.color.text_secondary)).apply {
                    setPadding(0, dp2(3f), 0, 0)
                }
            )
        }
        row.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp2(12f)
        })
        return row
    }

    private fun buildBanner(message: String, error: Boolean): View {
        val bg = if (error) host.getColor(R.color.danger_dim) else host.getColor(R.color.surface_alt)
        val fg = if (error) host.getColor(R.color.danger) else host.getColor(R.color.text_secondary)
        return Ui.text(host, message, 12.5f, fg).apply {
            setPadding(dp2(14f), dp2(11f), dp2(14f), dp2(11f))
            background = Ui.rounded(host, bg, 14f, ripple = false)
        }
    }

    private fun buildPickCard(): View {
        val card = Ui.row(host).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp2(16f), dp2(18f), dp2(16f), dp2(18f))
            background = Ui.rounded(host, host.getColor(R.color.surface_alt), 22f, host.getColor(R.color.outline))
        }
        val circle = Ui.circle(host, 48f, host.getColor(R.color.accent_dim))
        circle.addView(Ui.icon(host, R.drawable.ic_video, 24f, host.getColor(R.color.accent)).apply {
            layoutParams = FrameLayout.LayoutParams(dp2(24f), dp2(24f), Gravity.CENTER)
        })
        card.addView(circle)
        val texts = Ui.column(host).apply {
            addView(Ui.text(host, host.getString(R.string.pick_video), 16f, host.getColor(R.color.text_primary), bold = true))
            addView(Ui.text(host, host.getString(R.string.pick_hint), 11.5f, host.getColor(R.color.text_tertiary)).apply {
                setPadding(0, dp2(4f), 0, 0)
            })
        }
        card.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp2(14f)
        })
        card.addView(Ui.icon(host, R.drawable.ic_arrow_down, 18f, host.getColor(R.color.text_tertiary)).apply {
            rotation = -90f
        })
        Ui.clickable(card) { host.pickVideos() }
        return card
    }

    private fun buildSingleVideoCard(info: VideoInfo): View {
        val card = Ui.row(host).apply {
            setPadding(dp2(12f), dp2(12f), dp2(12f), dp2(12f))
            background = Ui.rounded(host, host.getColor(R.color.surface_alt), 22f, host.getColor(R.color.outline))
        }
        val thumb = Ui.roundedImage(host, 16f)
        card.addView(thumb, LinearLayout.LayoutParams(dp2(76f), dp2(76f)))
        loadThumbnail(info.uri, thumb)

        val texts = Ui.column(host).apply {
            addView(
                Ui.text(host, info.displayName, 14f, host.getColor(R.color.text_primary), bold = true, maxLines = 1)
            )
            addView(
                Ui.text(
                    host,
                    "${info.resolutionLabel} · ${CompressMath.formatDuration(info.durationUs)} · " +
                        info.videoCodecLabel,
                    11.5f,
                    host.getColor(R.color.text_secondary)
                ).apply { setPadding(0, dp2(4f), 0, 0) }
            )
            addView(
                Ui.text(
                    host,
                    CompressMath.formatBytes(info.sizeBytes) +
                        if (info.hasAudio) " · ${info.audioCodecLabel}" else " · " + host.getString(R.string.info_audio_none),
                    11.5f,
                    host.getColor(R.color.text_tertiary)
                ).apply { setPadding(0, dp2(2f), 0, 0) }
            )
        }
        card.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp2(12f)
        })

        val change = Ui.text(host, host.getString(R.string.pick_change), 11.5f, host.getColor(R.color.accent), bold = true).apply {
            setPadding(dp2(10f), dp2(8f), dp2(4f), dp2(8f))
        }
        Ui.clickable(change) { host.pickVideos() }
        card.addView(change)
        return card
    }

    /** 여러 영상 대기열 카드 — 고른 영상 목록과 총 용량 */
    private fun buildQueueCard(infos: List<VideoInfo>): View {
        val card = Ui.column(host).apply {
            setPadding(dp2(14f), dp2(13f), dp2(14f), dp2(12f))
            background = Ui.rounded(host, host.getColor(R.color.surface_alt), 22f, host.getColor(R.color.outline), ripple = false)
        }
        val totalBytes = infos.sumOf { it.sizeBytes }
        val head = Ui.row(host)
        head.addView(
            Ui.text(host, host.getString(R.string.queue_total, infos.size, CompressMath.formatBytes(totalBytes)),
                13.5f, host.getColor(R.color.text_primary), bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        val change = Ui.text(host, host.getString(R.string.pick_change), 11.5f, host.getColor(R.color.accent), bold = true)
        Ui.clickable(change) { host.pickVideos() }
        head.addView(change)
        card.addView(head)
        card.addView(Ui.spacing(host, 10f))

        infos.take(20).forEach { info ->
            val row = Ui.row(host).apply { setPadding(0, dp2(5f), 0, dp2(5f)) }
            val thumb = Ui.roundedImage(host, 10f)
            row.addView(thumb, LinearLayout.LayoutParams(dp2(44f), dp2(44f)))
            loadThumbnail(info.uri, thumb)
            val texts = Ui.column(host).apply {
                addView(Ui.text(host, info.displayName, 12f, host.getColor(R.color.text_primary), bold = true, maxLines = 1))
                addView(
                    Ui.text(host, CompressMath.formatBytes(info.sizeBytes) + " · " +
                        CompressMath.formatDuration(info.durationUs), 10.5f, host.getColor(R.color.text_tertiary)).apply {
                        setPadding(0, dp2(2f), 0, 0)
                    }
                )
            }
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp2(10f)
            })
            card.addView(row)
        }
        if (infos.size > 20) {
            card.addView(
                Ui.text(host, host.getString(R.string.queue_more, infos.size - 20), 10.5f, host.getColor(R.color.text_tertiary)).apply {
                    setPadding(0, dp2(6f), 0, 0)
                }
            )
        }
        return card
    }

    // ------------------------------------------------------------- trim

    private fun buildTrimCard(info: VideoInfo): View {
        val durationSec = (info.durationUs / 1_000_000.0).toFloat().coerceAtLeast(1f)
        val card = Ui.column(host).apply {
            setPadding(dp2(14f), dp2(13f), dp2(14f), dp2(8f))
            background = Ui.rounded(host, host.getColor(R.color.surface_alt), 20f, host.getColor(R.color.outline), ripple = false)
        }
        val head = Ui.row(host)
        head.addView(
            Ui.text(host, host.getString(R.string.section_trim), 13f, host.getColor(R.color.text_primary), bold = true),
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
            rangeSlider?.let {
                it.values = listOf(0f, durationSec)
            }
            updateTrimLabels(info)
            refreshEstimate()
        }
        head.addView(reset)
        card.addView(head)
        card.addView(
            Ui.text(host, host.getString(R.string.trim_hint), 10.5f, host.getColor(R.color.text_tertiary)).apply {
                setPadding(0, dp2(5f), 0, 0)
            }
        )
        card.addView(Ui.spacing(host, 8f))

        val times = Ui.row(host)
        val startLabel = Ui.text(host, "", 12f, host.getColor(R.color.accent), bold = true)
        val endLabel = Ui.text(host, "", 12f, host.getColor(R.color.accent), bold = true).apply {
            gravity = Gravity.END
        }
        times.addView(startLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        times.addView(endLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(times)
        trimStartLabel = startLabel
        trimEndLabel = endLabel

        val slider = RangeSlider(host).apply {
            valueFrom = 0f
            valueTo = durationSec
            values = listOf(
                if (trimStartUs > 0) (trimStartUs / 1_000_000.0).toFloat() else 0f,
                if (trimEndUs > 0) (trimEndUs / 1_000_000.0).toFloat() else durationSec
            )
            addOnChangeListener { _, _, fromUser ->
                if (!fromUser) return@addOnChangeListener
                val current = this@apply.values
                val start = current.firstOrNull() ?: 0f
                val end = current.lastOrNull() ?: durationSec
                if (end - start < 0.5f) return@addOnChangeListener
                trimStartUs = if (start < 0.1f) 0L else (start * 1_000_000L).toLong()
                trimEndUs = if (end > durationSec - 0.1f) 0L else (end * 1_000_000L).toLong()
                updateTrimLabels(info)
                refreshEstimate()
                lastRenderedKey = null
            }
        }
        rangeSlider = slider
        card.addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp2(40f)))

        val lengthLabel = Ui.text(host, "", 11f, host.getColor(R.color.text_secondary)).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp2(6f))
        }
        trimLengthLabel = lengthLabel
        card.addView(lengthLabel)
        updateTrimLabels(info)
        return card
    }

    private fun updateTrimLabels(info: VideoInfo) {
        val startUs = if (trimStartUs > 0L) trimStartUs else 0L
        val endUs = if (trimEndUs > 0L) trimEndUs else info.durationUs
        trimStartLabel?.text = CompressMath.formatDuration(startUs)
        trimEndLabel?.text = CompressMath.formatDuration(endUs)
        val length = (endUs - startUs).coerceAtLeast(0L)
        trimLengthLabel?.text = host.getString(R.string.trim_selected, CompressMath.formatDuration(length))
    }

    // ------------------------------------------------------------- options

    private fun buildModeCard(option: ModeOption): View {
        val selected = option.mode == mode
        val card = Ui.column(host).apply {
            setPadding(dp2(14f), dp2(12f), dp2(14f), dp2(12f))
            background = Ui.rounded(
                host,
                if (selected) host.getColor(R.color.accent_dim) else host.getColor(R.color.surface),
                18f,
                if (selected) host.getColor(R.color.accent) else host.getColor(R.color.outline),
                if (selected) 1.5f else 1f
            )
        }
        val titleRow = Ui.row(host)
        val radio = FrameLayout(host).apply {
            layoutParams = LinearLayout.LayoutParams(dp2(20f), dp2(20f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (selected) host.getColor(R.color.accent) else Color.TRANSPARENT)
                setStroke(dp2(1.5f), if (selected) host.getColor(R.color.accent) else host.getColor(R.color.outline))
            }
        }
        if (selected) {
            radio.addView(View(host).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(host.getColor(R.color.on_accent))
                }
                layoutParams = FrameLayout.LayoutParams(dp2(8f), dp2(8f), Gravity.CENTER)
            })
        }
        titleRow.addView(radio)
        titleRow.addView(
            Ui.text(host, host.getString(option.titleRes), 14.5f, host.getColor(R.color.text_primary), bold = true).apply {
                setPadding(dp2(10f), 0, 0, 0)
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        if (option.badgeRes != null) {
            titleRow.addView(
                Ui.pill(
                    host,
                    host.getString(option.badgeRes),
                    host.getColor(R.color.emerald_dim),
                    host.getColor(R.color.emerald),
                    10f
                )
            )
        }
        card.addView(titleRow)
        card.addView(
            Ui.text(host, host.getString(option.descRes), 11.5f, host.getColor(R.color.text_secondary)).apply {
                setPadding(dp2(30f), dp2(5f), 0, 0)
            }
        )
        Ui.clickable(card) {
            mode = option.mode
            prefs.defaultMode = option.mode
            lastRenderedKey = null
            render()
        }
        return card
    }

    private fun buildCodecSelector(): View {
        val hevcOk = hevcAvailable != false
        val row = Ui.row(host)
        val gap = dp2(8f)
        row.addView(
            codecOption(CompressMath.CODEC_HEVC, host.getString(R.string.codec_hevc), hevcOk),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = gap }
        )
        row.addView(
            codecOption(CompressMath.CODEC_H264, host.getString(R.string.codec_h264), true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        val wrap = Ui.column(host)
        wrap.addView(row)
        val hint = when {
            !hevcOk -> host.getString(R.string.hevc_unsupported)
            codec == CompressMath.CODEC_HEVC -> host.getString(R.string.codec_hevc_hint)
            else -> host.getString(R.string.codec_h264_hint)
        }
        wrap.addView(Ui.text(host, hint, 11f, host.getColor(R.color.text_tertiary)).apply {
            setPadding(0, dp2(8f), 0, 0)
            setLineSpacing(dp2(2f).toFloat(), 1f)
        })
        return wrap
    }

    private fun codecOption(codecValue: Int, label: String, enabled: Boolean): View {
        val selected = codec == codecValue && enabled
        val text = Ui.text(
            host,
            label,
            12.5f,
            if (!enabled) host.getColor(R.color.text_tertiary)
            else if (selected) host.getColor(R.color.text_primary)
            else host.getColor(R.color.text_secondary),
            bold = selected
        ).apply {
            gravity = Gravity.CENTER
            setPadding(dp2(10f), dp2(13f), dp2(10f), dp2(13f))
            background = Ui.rounded(
                host,
                if (selected) host.getColor(R.color.accent_dim) else host.getColor(R.color.surface),
                14f,
                if (selected) host.getColor(R.color.accent) else host.getColor(R.color.outline)
            )
        }
        if (enabled) {
            Ui.clickable(text) {
                codec = codecValue
                prefs.defaultCodec = codecValue
                lastRenderedKey = null
                render()
            }
        }
        return text
    }

    private fun buildTargetChips(): View {
        val row = Ui.row(host)
        listOf(10, 25, 50, 100).forEachIndexed { index, mb ->
            val selected = targetMb == mb
            val chip = Ui.text(
                host,
                host.getString(R.string.target_under, "$mb MB"),
                12f,
                if (selected) host.getColor(R.color.on_accent) else host.getColor(R.color.text_primary),
                bold = true
            ).apply {
                gravity = Gravity.CENTER
                setPadding(dp2(12f), dp2(10f), dp2(12f), dp2(10f))
                background = GradientDrawable().apply {
                    cornerRadius = dpf2(999f)
                    setColor(if (selected) host.getColor(R.color.accent) else host.getColor(R.color.surface_high))
                }
            }
            Ui.clickable(chip) {
                targetMb = mb
                prefs.targetMegabytes = mb
                lastRenderedKey = null
                render()
            }
            row.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index < 3) rightMargin = dp2(8f)
            })
        }
        return row
    }

    private fun effectiveCodec(): Int =
        if (codec == CompressMath.CODEC_HEVC && hevcAvailable == false) CompressMath.CODEC_H264 else codec

    /** 지금 고른 영상(들)의 계획 */
    private fun currentPlans(): List<CompressMath.Plan> {
        val infos = Session.infos
        if (infos.isEmpty()) return emptyList()
        val codecNow = effectiveCodec()
        return infos.map { info ->
            val duration = if (infos.size == 1) {
                CompressMath.effectiveDuration(info.durationUs, trimStartUs, trimEndUs)
            } else {
                info.durationUs
            }
            CompressManager.plan(info, mode, codecNow, targetMb.toLong() * 1024 * 1024, duration)
        }
    }

    private fun buildEstimate(): View {
        val card = Ui.column(host).apply {
            setPadding(dp2(14f), dp2(12f), dp2(14f), dp2(12f))
            background = Ui.rounded(host, host.getColor(R.color.surface), 16f, host.getColor(R.color.outline_soft), ripple = false)
        }
        val plans = currentPlans()
        if (plans.isEmpty()) {
            card.addView(Ui.text(host, host.getString(R.string.est_background), 11.5f, host.getColor(R.color.text_tertiary)))
            return card
        }
        val row = Ui.row(host)
        val estimated = plans.sumOf { it.estimatedBytes }
        val source = Session.infos.sumOf { it.sizeBytes }
        val reduction = CompressMath.reductionPercent(source, estimated).toInt()
        val label = Ui.text(
            host,
            host.getString(R.string.est_output, CompressMath.formatBytes(estimated), reduction),
            13f,
            host.getColor(R.color.text_primary),
            bold = true
        )
        estimateLabel = label
        row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val first = plans.first()
        row.addView(
            Ui.pill(
                host,
                if (Session.isMultiple) {
                    host.getString(R.string.queue_count, Session.infos.size)
                } else {
                    "${first.displayWidth}×${first.displayHeight} · " +
                        if (first.codec == CompressMath.CODEC_HEVC) "H.265" else "H.264"
                },
                host.getColor(R.color.surface_high),
                host.getColor(R.color.text_secondary),
                10f
            )
        )
        card.addView(row)
        return card
    }

    private fun refreshEstimate() {
        val plans = currentPlans()
        if (plans.isEmpty()) return
        val estimated = plans.sumOf { it.estimatedBytes }
        val source = Session.infos.sumOf { it.sizeBytes }
        val reduction = CompressMath.reductionPercent(source, estimated).toInt()
        estimateLabel?.text = host.getString(R.string.est_output, CompressMath.formatBytes(estimated), reduction)
    }

    private fun buildStartButton(): View {
        val ready = Session.infos.isNotEmpty() && !probing
        val label = when {
            !ready -> if (probing) host.getString(R.string.probe_reading) else host.getString(R.string.pick_video)
            Session.isMultiple -> host.getString(R.string.start_compress_many, Session.infos.size)
            else -> host.getString(R.string.start_compress)
        }
        val button = Ui.button(host, label, primary = true, iconRes = R.drawable.ic_bolt) {
            val infos = Session.infos
            if (infos.isEmpty()) {
                host.pickVideos()
                return@button
            }
            val codecNow = effectiveCodec()
            val requests = infos.map { info ->
                CompressRequest(
                    uri = info.uri,
                    info = info,
                    mode = mode,
                    codec = codecNow,
                    targetBytes = targetMb.toLong() * 1024 * 1024,
                    trimStartUs = if (infos.size == 1) trimStartUs else 0L,
                    trimEndUs = if (infos.size == 1) trimEndUs else 0L
                )
            }
            host.beginCompression(requests)
        }
        if (!ready) button.alpha = 0.85f
        return button
    }

    // ------------------------------------------------------------- running

    private fun buildRunning(state: CompressManager.State.Running): View {
        runningBuilt = true
        queueRows = mutableListOf()

        val scroll = ScrollView(host).apply { isFillViewport = true }
        val col = Ui.column(host).apply {
            setPadding(dp2(22f), attachTop + dp2(10f), dp2(22f), dp2(24f))
        }
        scroll.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val circle = Ui.circle(host, 176f, host.getColor(R.color.surface_alt), host.getColor(R.color.outline))
        val progress = ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            this.progress = state.overall
            progressDrawable = host.getDrawable(R.drawable.progress_compress)
        }
        val percent = Ui.text(
            host,
            host.getString(R.string.progress_percent, state.overall),
            42f,
            host.getColor(R.color.text_primary),
            bold = true
        ).apply { gravity = Gravity.CENTER }
        val stage = Ui.text(host, stageText(state.stage), 11.5f, host.getColor(R.color.text_secondary)).apply {
            gravity = Gravity.CENTER
        }
        overallLabel = percent
        stageLabel = stage
        progressBar = progress

        circle.addView(percent, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER; topMargin = dp2(-12f) })
        circle.addView(stage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER; topMargin = dp2(44f) })
        circle.addView(progress, FrameLayout.LayoutParams(dp2(132f), dp2(9f), Gravity.CENTER).apply {
            topMargin = dp2(72f)
        })
        col.addView(circle, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER_HORIZONTAL })
        col.addView(Ui.spacing(host, 18f))

        val title = if (state.total > 1) {
            host.getString(R.string.batch_running_title, state.index + 1, state.total)
        } else {
            host.getString(R.string.compressing)
        }
        col.addView(Ui.text(host, title, 17f, host.getColor(R.color.text_primary), bold = true).apply {
            gravity = Gravity.CENTER
        })
        val current = Ui.text(host, state.current?.info?.displayName.orEmpty(), 12.5f, host.getColor(R.color.text_secondary), maxLines = 2).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp2(6f), 0, 0)
        }
        currentLabel = current
        col.addView(current)

        col.addView(Ui.spacing(host, 14f))
        col.addView(
            Ui.text(host, host.getString(R.string.compressing_hint), 11f, host.getColor(R.color.text_tertiary)).apply {
                gravity = Gravity.CENTER
                setLineSpacing(dp2(2f).toFloat(), 1f)
            }
        )

        if (state.total > 1) {
            col.addView(Ui.spacing(host, 18f))
            val listCard = Ui.column(host).apply {
                setPadding(dp2(12f), dp2(10f), dp2(12f), dp2(10f))
                background = Ui.rounded(host, host.getColor(R.color.surface), 18f, host.getColor(R.color.outline_soft), ripple = false)
            }
            state.items.forEach { item ->
                listCard.addView(buildRunningRow(item))
            }
            col.addView(listCard)
        }

        col.addView(Ui.spacing(host, 20f))
        col.addView(
            Ui.button(host, host.getString(R.string.cancel), primary = false) { host.cancelCompression() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        return scroll
    }

    private fun buildRunningRow(item: CompressManager.QueueItem): View {
        val row = Ui.row(host).apply { setPadding(0, dp2(6f), 0, dp2(6f)) }
        val name = Ui.text(host, item.info.displayName, 12f, host.getColor(R.color.text_primary), maxLines = 1)
        val status = Ui.text(host, itemStatusText(item), 11f, statusColor(item), bold = true)
        row.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(status)
        queueRows.add(name to status)
        return row
    }

    private fun itemStatusText(item: CompressManager.QueueItem): String = when (item.status) {
        CompressManager.ItemStatus.WAITING -> host.getString(R.string.queue_waiting)
        CompressManager.ItemStatus.RUNNING -> host.getString(R.string.progress_percent, item.progress)
        CompressManager.ItemStatus.DONE -> host.getString(R.string.queue_done)
        CompressManager.ItemStatus.FAILED -> host.getString(R.string.queue_failed)
    }

    private fun statusColor(item: CompressManager.QueueItem): Int = when (item.status) {
        CompressManager.ItemStatus.DONE -> host.getColor(R.color.emerald)
        CompressManager.ItemStatus.FAILED -> host.getColor(R.color.danger)
        CompressManager.ItemStatus.RUNNING -> host.getColor(R.color.accent)
        CompressManager.ItemStatus.WAITING -> host.getColor(R.color.text_tertiary)
    }

    private fun updateRunning(state: CompressManager.State.Running) {
        if (queueRows.size != state.items.size) {
            runningBuilt = false
            lastRenderedKey = null
            render()
            return
        }
        overallLabel?.text = host.getString(R.string.progress_percent, state.overall)
        stageLabel?.text = stageText(state.stage)
        progressBar?.progress = state.overall
        currentLabel?.text = state.current?.info?.displayName.orEmpty()
        state.items.forEachIndexed { index, item ->
            val pair = queueRows.getOrNull(index) ?: return@forEachIndexed
            pair.second.text = itemStatusText(item)
            pair.second.setTextColor(statusColor(item))
        }
    }

    // -------------------------------------------------------------- result

    private fun buildResult(state: CompressManager.State.Success): View {
        return if (state.results.size == 1) {
            buildSingleResult(state.results.first(), state.failed)
        } else {
            buildBatchResult(state)
        }
    }

    private fun buildSingleResult(
        result: CompressResult,
        failed: List<CompressManager.Failed> = emptyList()
    ): View {
        val scroll = ScrollView(host).apply { isFillViewport = true }
        val col = Ui.column(host).apply {
            setPadding(dp2(20f), attachTop + dp2(10f), dp2(20f), dp2(28f))
        }
        scroll.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        col.addView(buildDoneHeader(host.getString(R.string.done_title)))
        col.addView(Ui.spacing(host, 16f))

        if (failed.isNotEmpty()) {
            col.addView(buildBanner(host.getString(R.string.batch_failed_note, failed.size), error = true))
            col.addView(Ui.spacing(host, 12f))
        }

        col.addView(buildSizeCompare(result))
        col.addView(Ui.spacing(host, 10f))

        val pillRow = Ui.row(host)
        pillRow.addView(
            Ui.pill(
                host,
                host.getString(R.string.reduction_percent, result.reductionPercent.toInt()),
                host.getColor(R.color.emerald_dim),
                host.getColor(R.color.emerald),
                12f
            )
        )
        pillRow.addView(
            Ui.pill(
                host,
                host.getString(R.string.saved_amount, CompressMath.formatBytes(result.savedBytes)),
                host.getColor(R.color.surface_high),
                host.getColor(R.color.text_secondary),
                11f
            ),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp2(8f)
            }
        )
        col.addView(pillRow)

        // 전/후 같은 시점 비교
        val sourceUri = result.sourceUri
        if (sourceUri != null) {
            col.addView(Ui.spacing(host, 14f))
            val panel = ComparePanel(
                host = host,
                sourceUri = sourceUri,
                outputUri = result.outputUri,
                sourceBytes = result.sourceBytes,
                outputBytes = result.outputBytes,
                sourceDurationUs = result.sourceDurationUs,
                outputDurationUs = result.durationUs,
                trimStartUs = result.trimStartUs,
                trimEndUs = result.trimEndUs
            )
            col.addView(panel.build())
        }

        col.addView(Ui.spacing(host, 14f))
        col.addView(
            Ui.text(
                host,
                "${result.resolutionLabel} · ${result.codecLabel} · ${CompressMath.formatDuration(result.durationUs)}" +
                    if (result.isTrimmed) " · " + host.getString(R.string.trim_badge) else "",
                12f,
                host.getColor(R.color.text_secondary)
            )
        )
        if (result.audioDropped) {
            col.addView(Ui.spacing(host, 8f))
            col.addView(buildBanner(host.getString(R.string.audio_dropped), error = false))
        }

        col.addView(Ui.spacing(host, 16f))
        val actions = Ui.row(host)
        val share = Ui.button(host, host.getString(R.string.share), primary = false, iconRes = R.drawable.ic_share) {
            host.shareVideo(result.outputUri)
        }
        val play = Ui.button(host, host.getString(R.string.play), primary = false, iconRes = R.drawable.ic_play) {
            host.playVideo(result.outputUri)
        }
        actions.addView(share, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp2(8f)
        })
        actions.addView(play, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(actions)

        col.addView(Ui.spacing(host, 10f))
        col.addView(
            Ui.button(host, host.getString(R.string.compress_another), primary = true) {
                startOver()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        if (sourceUri != null) {
            col.addView(Ui.spacing(host, 8f))
            val delete = Ui.text(
                host, host.getString(R.string.delete_original_one), 11.5f, host.getColor(R.color.text_tertiary)
            ).apply { gravity = Gravity.CENTER }
            Ui.clickable(delete) { host.confirmDeleteOriginals(listOf(sourceUri)) }
            col.addView(delete)
        }
        return scroll
    }

    private fun buildBatchResult(state: CompressManager.State.Success): View {
        val scroll = ScrollView(host).apply { isFillViewport = true }
        val col = Ui.column(host).apply {
            setPadding(dp2(20f), attachTop + dp2(10f), dp2(20f), dp2(28f))
        }
        scroll.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        col.addView(buildDoneHeader(host.getString(R.string.batch_done_title)))
        val sourceBytes = state.results.sumOf { it.sourceBytes }
        val outputBytes = state.results.sumOf { it.outputBytes }
        val saved = (sourceBytes - outputBytes).coerceAtLeast(0L)
        col.addView(
            Ui.text(
                host,
                host.getString(R.string.batch_summary, state.results.size, CompressMath.formatBytes(saved)),
                12.5f,
                host.getColor(R.color.text_secondary)
            ).apply { setPadding(0, dp2(6f), 0, 0) }
        )
        col.addView(Ui.spacing(host, 14f))

        col.addView(buildSizeCompare(state.results.first(), sourceBytes, outputBytes))
        col.addView(Ui.spacing(host, 14f))

        state.results.forEach { result ->
            col.addView(buildBatchRow(result))
            col.addView(Ui.spacing(host, 8f))
        }

        if (state.failed.isNotEmpty()) {
            col.addView(Ui.spacing(host, 6f))
            col.addView(
                buildBanner(host.getString(R.string.batch_failed_note, state.failed.size), error = true)
            )
            state.failed.take(3).forEach { failure ->
                col.addView(
                    Ui.text(host, "· ${failure.name}", 10.5f, host.getColor(R.color.text_tertiary)).apply {
                        setPadding(dp2(4f), dp2(4f), 0, 0)
                    }
                )
            }
        }

        col.addView(Ui.spacing(host, 16f))
        val uris = state.results.mapNotNull { it.sourceUri }.distinct()
        if (uris.isNotEmpty()) {
            val delete = Ui.button(
                host,
                host.getString(R.string.delete_originals),
                primary = false,
                iconRes = R.drawable.ic_trash
            ) { host.confirmDeleteOriginals(uris) }
            col.addView(delete, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            col.addView(
                Ui.text(host, host.getString(R.string.delete_originals_hint), 10.5f, host.getColor(R.color.text_tertiary)).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp2(6f), 0, 0)
                }
            )
            col.addView(Ui.spacing(host, 10f))
        }

        col.addView(
            Ui.button(host, host.getString(R.string.compress_another), primary = true) { startOver() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        return scroll
    }

    private fun buildDoneHeader(title: String): View {
        val headRow = Ui.row(host)
        val check = Ui.circle(host, 34f, host.getColor(R.color.emerald_dim))
        check.addView(Ui.icon(host, R.drawable.ic_check, 18f, host.getColor(R.color.emerald)).apply {
            layoutParams = FrameLayout.LayoutParams(dp2(18f), dp2(18f), Gravity.CENTER)
        })
        headRow.addView(check)
        headRow.addView(
            Ui.text(host, title, 21f, host.getColor(R.color.text_primary), bold = true).apply {
                setPadding(dp2(10f), 0, 0, 0)
            }
        )
        return headRow
    }

    private fun buildSizeCompare(
        result: CompressResult,
        beforeBytes: Long = result.sourceBytes,
        afterBytes: Long = result.outputBytes
    ): View {
        val compare = Ui.row(host).apply {
            setPadding(dp2(16f), dp2(16f), dp2(16f), dp2(16f))
            background = Ui.rounded(host, host.getColor(R.color.surface_alt), 22f, host.getColor(R.color.outline), ripple = false)
        }
        val before = Ui.column(host).apply {
            addView(Ui.text(host, host.getString(R.string.before), 11f, host.getColor(R.color.text_tertiary), bold = true))
            addView(Ui.text(host, CompressMath.formatBytes(beforeBytes), 17f, host.getColor(R.color.text_secondary), bold = true).apply {
                setPadding(0, dp2(6f), 0, 0)
            })
        }
        val after = Ui.column(host).apply {
            addView(Ui.text(host, host.getString(R.string.after), 11f, host.getColor(R.color.emerald), bold = true))
            addView(Ui.text(host, CompressMath.formatBytes(afterBytes), 24f, host.getColor(R.color.text_primary), bold = true).apply {
                setPadding(0, dp2(2f), 0, 0)
            })
        }
        compare.addView(before, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        compare.addView(Ui.icon(host, R.drawable.ic_arrow_down, 20f, host.getColor(R.color.text_tertiary)).apply {
            rotation = -90f
        }, LinearLayout.LayoutParams(dp2(24f), dp2(24f)))
        compare.addView(after, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            gravity = Gravity.END
        })
        return compare
    }

    private fun buildBatchRow(result: CompressResult): View {
        val card = Ui.column(host).apply {
            setPadding(dp2(12f), dp2(10f), dp2(10f), dp2(10f))
            background = Ui.rounded(host, host.getColor(R.color.surface_alt), 16f, host.getColor(R.color.outline), ripple = false)
        }
        val top = Ui.row(host)
        val thumb = Ui.roundedImage(host, 12f)
        top.addView(thumb, LinearLayout.LayoutParams(dp2(56f), dp2(56f)))
        loadThumbnail(result.outputUri, thumb)
        val texts = Ui.column(host).apply {
            addView(Ui.text(host, result.displayName, 12f, host.getColor(R.color.text_primary), bold = true, maxLines = 1))
            addView(
                Ui.text(
                    host,
                    CompressMath.formatBytes(result.sourceBytes) + " → " + CompressMath.formatBytes(result.outputBytes) +
                        " · " + host.getString(R.string.reduction_percent, result.reductionPercent.toInt()),
                    10.5f,
                    host.getColor(R.color.emerald)
                ).apply { setPadding(0, dp2(3f), 0, 0) }
            )
        }
        top.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp2(10f)
        })
        card.addView(top)

        val buttons = Ui.row(host).apply { setPadding(0, dp2(6f), 0, 0) }
        val compareBtn = Ui.text(host, host.getString(R.string.compare_open), 11f, host.getColor(R.color.accent), bold = true).apply {
            setPadding(dp2(4f), dp2(6f), dp2(10f), dp2(6f))
        }
        Ui.clickable(compareBtn) { showCompareDialog(result) }
        buttons.addView(compareBtn)
        val playBtn = Ui.text(host, host.getString(R.string.play), 11f, host.getColor(R.color.text_secondary), bold = true).apply {
            setPadding(dp2(4f), dp2(6f), dp2(10f), dp2(6f))
        }
        Ui.clickable(playBtn) { host.playVideo(result.outputUri) }
        buttons.addView(playBtn)
        val shareBtn = Ui.text(host, host.getString(R.string.share), 11f, host.getColor(R.color.text_secondary), bold = true).apply {
            setPadding(dp2(4f), dp2(6f), dp2(10f), dp2(6f))
        }
        Ui.clickable(shareBtn) { host.shareVideo(result.outputUri) }
        buttons.addView(shareBtn)
        card.addView(buttons)
        return card
    }

    private fun showCompareDialog(result: CompressResult) {
        val sourceUri = result.sourceUri ?: return
        val panel = ComparePanel(
            host = host,
            sourceUri = sourceUri,
            outputUri = result.outputUri,
            sourceBytes = result.sourceBytes,
            outputBytes = result.outputBytes,
            sourceDurationUs = result.sourceDurationUs,
            outputDurationUs = result.durationUs,
            trimStartUs = result.trimStartUs,
            trimEndUs = result.trimEndUs
        )
        val dialog = MaterialAlertDialogBuilder(host)
            .setTitle(R.string.compare_title)
            .setView(panel.build())
            .setNegativeButton(R.string.close, null)
            .create()
        dialog.setOnDismissListener { panel.release() }
        dialog.show()
    }

    private fun startOver() {
        Session.clear()
        CompressManager.reset()
        trimStartUs = 0L
        trimEndUs = 0L
        lastRenderedKey = null
        host.pickVideos()
    }

    // -------------------------------------------------------------- helpers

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

    private fun checkHevcSupport() {
        io.execute {
            val available = MediaProbe.hevcEncoderAvailable()
            mainHandler.post {
                hevcAvailable = available
                if (!available && codec == CompressMath.CODEC_HEVC) {
                    codec = CompressMath.CODEC_H264
                }
                lastRenderedKey = null
                render()
            }
        }
    }

    private fun stageText(stage: CompressManager.Stage): String = when (stage) {
        CompressManager.Stage.PREPARING -> host.getString(R.string.compressing_stage_audio)
        CompressManager.Stage.VIDEO -> host.getString(R.string.compressing_stage_video)
        CompressManager.Stage.FINISHING -> host.getString(R.string.compressing_stage_finish)
    }

    private fun errorText(error: CompressError): String = when (error) {
        CompressError.NO_VIDEO_TRACK -> host.getString(R.string.error_no_video_track)
        CompressError.UNREADABLE -> host.getString(R.string.error_read)
        CompressError.UNSUPPORTED_CODEC -> host.getString(R.string.error_unsupported)
        CompressError.NO_ENCODER -> host.getString(R.string.error_encoder)
        CompressError.STORAGE -> host.getString(R.string.error_storage)
        CompressError.CANCELLED -> host.getString(R.string.cancelled)
        CompressError.ENGINE -> host.getString(R.string.error_generic)
    }

    private fun dp2(value: Float): Int = host.dp(value)

    private fun dpf2(value: Float): Float = host.dpf(value)

    /** 압축 방식 4가지 */
    private enum class ModeOption(
        val mode: Int,
        val titleRes: Int,
        val descRes: Int,
        val badgeRes: Int?
    ) {
        QUALITY(CompressMath.MODE_KEEP_QUALITY, R.string.mode_quality_title, R.string.mode_quality_desc, R.string.mode_quality_badge),
        BALANCE(CompressMath.MODE_BALANCE, R.string.mode_balance_title, R.string.mode_balance_desc, null),
        LIGHT(CompressMath.MODE_LIGHT, R.string.mode_light_title, R.string.mode_light_desc, null),
        TARGET(CompressMath.MODE_TARGET, R.string.mode_target_title, R.string.mode_target_desc, null)
    }
}
