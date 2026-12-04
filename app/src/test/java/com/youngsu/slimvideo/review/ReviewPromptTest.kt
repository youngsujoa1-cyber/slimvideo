package com.youngsu.slimvideo.review

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 인앱 리뷰를 물어도 되는 순간의 규칙 (v1.1.2).
 *
 * 별점 팝업은 같은 버전에서 한 번만, 압축을 한 번 이상 끝낸 뒤에만 묻는다.
 */
class ReviewPromptTest {

    @Test
    fun asksOncePerVersionAfterFirstFinishedWork() {
        assertTrue(
            ReviewPrompt.shouldAsk(
                askedVersion = 0,
                currentVersion = 6,
                hasFinishedWork = true,
                onboarded = true
            )
        )
        assertFalse(
            ReviewPrompt.shouldAsk(
                askedVersion = 6,
                currentVersion = 6,
                hasFinishedWork = true,
                onboarded = true
            )
        )
        assertTrue(
            ReviewPrompt.shouldAsk(
                askedVersion = 6,
                currentVersion = 7,
                hasFinishedWork = true,
                onboarded = true
            )
        )
    }

    @Test
    fun staysQuietBeforeOnboardingOrBeforeAnyFinishedWork() {
        assertFalse(
            ReviewPrompt.shouldAsk(
                askedVersion = 0,
                currentVersion = 6,
                hasFinishedWork = true,
                onboarded = false
            )
        )
        assertFalse(
            ReviewPrompt.shouldAsk(
                askedVersion = 0,
                currentVersion = 6,
                hasFinishedWork = false,
                onboarded = true
            )
        )
        assertFalse(
            ReviewPrompt.shouldAsk(
                askedVersion = 0,
                currentVersion = 0,
                hasFinishedWork = true,
                onboarded = true
            )
        )
    }
}
