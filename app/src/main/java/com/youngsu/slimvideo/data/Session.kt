package com.youngsu.slimvideo.data

import android.net.Uri
import com.youngsu.slimvideo.compress.VideoInfo

/**
 * 화면을 옮겨 다녀도 마지막으로 고른 동영상을 기억한다 (언어 변경·회전에도 유지).
 *
 * v1.1.0 부터는 여러 영상을 한꺼번에 고를 수 있어 목록으로 들고 있다.
 */
object Session {

    @Volatile
    var infos: List<VideoInfo> = emptyList()
        private set

    /** 처음 고른 영상 (도구 탭·전/후 비교에서 쓴다) */
    val info: VideoInfo? get() = infos.firstOrNull()
    val uri: Uri? get() = info?.uri

    val isMultiple: Boolean get() = infos.size > 1

    fun set(uri: Uri?, info: VideoInfo?) {
        infos = if (uri != null && info != null) listOf(info) else emptyList()
    }

    fun setAll(list: List<VideoInfo>) {
        infos = list
    }

    fun clear() {
        infos = emptyList()
    }
}
