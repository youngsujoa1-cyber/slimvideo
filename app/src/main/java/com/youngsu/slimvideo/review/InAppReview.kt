package com.youngsu.slimvideo.review

import android.app.Activity
import android.util.Log
import com.google.android.play.core.review.ReviewManagerFactory

/**
 * v1.1.2 — Google Play 인앱 리뷰(별점 팝업).
 *
 * `com.google.android.play:review-ktx` 의 [ReviewManagerFactory] 로 인앱 리뷰 흐름을 띄운다.
 * 이 흐름은 Play 스토어 앱이 있고 사용자가 아직 리뷰를 남기지 않았을 때만 실제 창이 뜨며
 * (언제 띄울지는 구글이 정한다), 그 밖에는 아무 일도 일어나지 않는다 — 그래서 결과 화면을 막지 않는다.
 *
 * PlayCore 가 없는 기기·에뮬레이터에서도 앱이 죽지 않도록 전부 try/catch 로 감싼다.
 */
object InAppReview {

    private const val TAG = "SlimVideoReview"

    /** 테스트에서 갈아 끼우는 자리 */
    var launcher: ((Activity) -> Unit)? = null

    /** 별점 팝업을 요청한다 — 실패해도 조용히 넘어간다 */
    fun request(activity: Activity) {
        val custom = launcher
        if (custom != null) {
            runCatching { custom(activity) }
            return
        }
        runCatching {
            val manager = ReviewManagerFactory.create(activity)
            manager.requestReviewFlow().addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    runCatching {
                        manager.launchReviewFlow(activity, task.result)
                            .addOnFailureListener { e -> Log.w(TAG, "리뷰 창을 띄우지 못했다", e) }
                    }.onFailure { e -> Log.w(TAG, "리뷰 창 오류", e) }
                } else {
                    Log.w(TAG, "인앱 리뷰를 쓸 수 없다", task.exception)
                }
            }
        }.onFailure { e ->
            // Play 스토어가 없는 기기·에뮬레이터 — 앱은 그대로 쓴다
            Log.w(TAG, "인앱 리뷰 요청 실패", e)
        }
    }
}

/**
 * 별점 팝업을 물어도 되는지 판단하는 순수 규칙 (기기·Play 없이도 테스트한다).
 *
 * - 첫 실행 언어 선택을 마쳤고
 * - 압축을 한 번 이상 끝내 봤을 때(앱을 실제로 써 봤을 때)
 * - 같은 versionCode 에서는 한 번만
 */
object ReviewPrompt {

    fun shouldAsk(
        askedVersion: Int,
        currentVersion: Int,
        hasFinishedWork: Boolean,
        onboarded: Boolean
    ): Boolean {
        if (!onboarded) return false
        if (!hasFinishedWork) return false
        if (currentVersion <= 0) return false
        return askedVersion < currentVersion
    }
}
