package com.youngsu.slimvideo.ui

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.updatePadding
import com.youngsu.slimvideo.R
import com.youngsu.slimvideo.data.AppLanguage

/**
 * 언어 고르기 화면 — **원형 국기 + 이름 + 라디오** 한 줄씩 (v1.1.0, 12개 언어).
 *
 * 첫 실행 때는 닫을 수 없고(고르기 전에는 앱을 쓸 수 없다), 설정에서 열 때는 X 로 닫는다.
 * 줄을 누르면 그 자리에서 바로 그 언어로 바뀐다(AppCompat 로케일).
 */
class LanguagePicker(
    private val host: MainActivity,
    private val canClose: Boolean = false,
    private val onPick: (String) -> Unit
) {

    /** 설정에서 열었을 때 X 를 눌렀을 때 할 일 */
    var onClose: (() -> Unit)? = null

    val view: FrameLayout = FrameLayout(host).apply {
        setBackgroundColor(host.getColor(R.color.bg))
        isClickable = true
        isFocusable = true
    }

    init {
        val scroll = ScrollView(host).apply { isFillViewport = true }
        val col = Ui.column(host).apply {
            setPadding(host.dp(20f), host.dp(14f), host.dp(20f), host.dp(24f))
        }
        scroll.addView(
            col,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        val header = Ui.row(host)
        header.addView(
            Ui.text(
                host,
                host.getString(R.string.choose_language_title),
                23f,
                host.getColor(R.color.text_primary),
                bold = true
            ),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        if (canClose) {
            val close = FrameLayout(host).apply {
                layoutParams = LinearLayout.LayoutParams(host.dp(38f), host.dp(38f))
                background = Ui.rounded(host, host.getColor(R.color.surface_alt), 19f, ripple = true)
            }
            close.addView(Ui.icon(host, R.drawable.ic_close, 17f, host.getColor(R.color.text_secondary)).apply {
                layoutParams = FrameLayout.LayoutParams(host.dp(17f), host.dp(17f), Gravity.CENTER)
            })
            Ui.clickable(close) { onClose?.invoke() }
            header.addView(close)
        }
        col.addView(header)
        col.addView(
            Ui.text(
                host,
                host.getString(R.string.choose_language_hint),
                12.5f,
                host.getColor(R.color.text_secondary)
            ).apply { setPadding(0, host.dp(8f), 0, 0) }
        )
        col.addView(Ui.spacing(host, 16f))

        val current = AppLanguage.currentTag()
        col.addView(buildRow(host, "", current = current.isEmpty()))
        AppLanguage.LANGUAGES.forEach { language ->
            col.addView(buildRow(host, language.tag, current = language.tag == current))
        }

        col.addView(Ui.spacing(host, 10f))
        col.addView(
            Ui.text(
                host,
                host.getString(R.string.choose_language_note),
                11.5f,
                host.getColor(R.color.text_tertiary)
            ).apply { gravity = Gravity.CENTER }
        )

        view.addView(
            scroll,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    }

    private fun buildRow(host: MainActivity, tag: String, current: Boolean): View {
        val row = Ui.row(host).apply {
            setPadding(host.dp(12f), host.dp(9f), host.dp(12f), host.dp(9f))
            background = Ui.rounded(
                host,
                if (current) host.getColor(R.color.accent_dim) else host.getColor(R.color.surface_alt),
                16f,
                if (current) host.getColor(R.color.accent) else null
            )
        }
        val flag = ImageView(host).apply {
            setImageResource(AppLanguage.flagRes(tag))
            contentDescription = AppLanguage.label(host, tag)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(host.dp(30f), host.dp(30f))
        }
        row.addView(flag)

        val names = Ui.column(host).apply {
            addView(
                Ui.text(host, AppLanguage.label(host, tag), 15f, host.getColor(R.color.text_primary), bold = true)
            )
            if (tag.isNotEmpty()) {
                addView(
                    Ui.text(host, AppLanguage.englishName(tag), 10.5f, host.getColor(R.color.text_tertiary)).apply {
                        setPadding(0, host.dp(1f), 0, 0)
                    }
                )
            }
        }
        row.addView(names, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = host.dp(12f)
        })

        // 라디오 — 고른 것만 보라 테두리 + 가운데 점
        val radio = FrameLayout(host).apply {
            layoutParams = LinearLayout.LayoutParams(host.dp(22f), host.dp(22f))
        }
        radio.addView(View(host).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(host.dp(1.6f), if (current) host.getColor(R.color.accent) else host.getColor(R.color.outline))
            }
            layoutParams = FrameLayout.LayoutParams(host.dp(20f), host.dp(20f), Gravity.CENTER)
        })
        if (current) {
            radio.addView(View(host).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(host.getColor(R.color.accent))
                }
                layoutParams = FrameLayout.LayoutParams(host.dp(10f), host.dp(10f), Gravity.CENTER)
            })
        }
        row.addView(radio)

        Ui.clickable(row) { onPick(tag) }
        return row
    }

    /** 화면 전체 여백 — 상태바·내비게이션 바 */
    fun applyInsets(top: Int, bottom: Int) {
        (view.getChildAt(0) as? ScrollView)?.let { scroll ->
            (scroll.getChildAt(0) as? View)?.updatePadding(
                left = host.dp(20f), top = top + host.dp(14f),
                right = host.dp(20f), bottom = bottom + host.dp(24f)
            )
        }
    }
}
