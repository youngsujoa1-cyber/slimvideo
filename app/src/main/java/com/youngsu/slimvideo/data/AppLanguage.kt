package com.youngsu.slimvideo.data

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.youngsu.slimvideo.R

/**
 * 앱 안에서 고르는 언어 (v1.1.0 에서 5개 → 12개 + 기기 언어).
 *
 * AppCompatDelegate.setApplicationLocales 로 열려 있는 화면을 모두 새 언어로 다시 만든다.
 * 액티비티가 모두 AppCompatActivity 라 Android 8~15 어디서나 같은 방식으로 동작하고,
 * Android 13 부터의 '앱별 언어' 시스템 설정에도 같은 값이 보인다.
 *
 * 기기 언어를 따르는 선택은 빈 태그("") 로 표현한다.
 */
object AppLanguage {

    /** 언어 하나 — 이름은 그 언어로, 영어 이름은 목록의 보조 설명으로 쓴다 */
    data class Language(
        val tag: String,
        val nativeName: String,
        val englishName: String,
        val flagRes: Int
    )

    val LANGUAGES: List<Language> = listOf(
        Language("ko", "한국어", "Korean", R.drawable.flag_ko),
        Language("en", "English", "English", R.drawable.flag_en),
        Language("ja", "日本語", "Japanese", R.drawable.flag_ja),
        Language("zh", "中文", "Chinese", R.drawable.flag_zh),
        Language("es", "Español", "Spanish", R.drawable.flag_es),
        Language("pt", "Português", "Portuguese", R.drawable.flag_pt),
        Language("fr", "Français", "French", R.drawable.flag_fr),
        Language("de", "Deutsch", "German", R.drawable.flag_de),
        Language("id", "Bahasa Indonesia", "Indonesian", R.drawable.flag_id),
        Language("vi", "Tiếng Việt", "Vietnamese", R.drawable.flag_vi),
        Language("hi", "हिन्दी", "Hindi", R.drawable.flag_hi),
        Language("ar", "العربية", "Arabic", R.drawable.flag_ar)
    )

    /** 선택 목록 순서 — "" 는 '기기 언어 따르기' */
    val TAGS: List<String> = listOf("") + LANGUAGES.map { it.tag }

    private fun find(tag: String): Language? = LANGUAGES.firstOrNull { it.tag == tag }

    /** 지금 적용 중인 태그. 기기 언어를 따르면 "" */
    fun currentTag(): String {
        val locales = AppCompatDelegate.getApplicationLocales()
        if (locales.isEmpty) return ""
        val language = locales.toLanguageTags().substringBefore(',').substringBefore('-')
        return if (language in TAGS) language else ""
    }

    /** 목록에 보여 줄 이름 — 각 언어는 그 언어로 적는다 */
    fun label(context: Context, tag: String): String =
        find(tag)?.nativeName ?: context.getString(R.string.language_system)

    fun englishName(tag: String): String = find(tag)?.englishName.orEmpty()

    /** 원형 국기 — 기기 언어는 지구본 아이콘 */
    fun flagRes(tag: String): Int = find(tag)?.flagRes ?: R.drawable.flag_system

    /** 언어 적용 — 화면은 곧바로 새 언어로 다시 그려진다 */
    fun apply(tag: String) {
        AppCompatDelegate.setApplicationLocales(
            if (tag.isEmpty()) LocaleListCompat.getEmptyLocaleList()
            else LocaleListCompat.forLanguageTags(tag)
        )
    }
}
