package com.youngsu.slimvideo.compress;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 구간 자르기 계산 검증 — 화면 슬라이더 값이 인코딩 범위로 안전하게 바뀌는지 */
public class CompressMathTrimTest {

    private static final long SEC = 1_000_000L;

    @Test
    public void fullRangeWhenNoTrim() {
        long duration = 30 * SEC;
        assertEquals(0L, CompressMath.clampTrimStart(duration, 0, 0));
        assertEquals(duration, CompressMath.clampTrimEnd(duration, 0, 0));
        assertEquals(duration, CompressMath.effectiveDuration(duration, 0, 0));
        assertFalse(CompressMath.isTrimmed(duration, 0, 0));
    }

    @Test
    public void trimsStartAndEnd() {
        long duration = 60 * SEC;
        assertEquals(10 * SEC, CompressMath.clampTrimStart(duration, 10 * SEC, 40 * SEC));
        assertEquals(40 * SEC, CompressMath.clampTrimEnd(duration, 10 * SEC, 40 * SEC));
        assertEquals(30 * SEC, CompressMath.effectiveDuration(duration, 10 * SEC, 40 * SEC));
        assertTrue(CompressMath.isTrimmed(duration, 10 * SEC, 40 * SEC));
    }

    @Test
    public void negativeAndOversizedValuesAreSafe() {
        long duration = 20 * SEC;
        assertEquals(0L, CompressMath.clampTrimStart(duration, -5 * SEC, 10 * SEC));
        // 끝이 전체보다 크면 영상 끝으로 본다
        assertEquals(duration, CompressMath.clampTrimEnd(duration, 0, 99 * SEC));
        // 시작이 끝보다 크면 끝 바로 앞으로 밀린다
        long start = CompressMath.clampTrimStart(duration, 15 * SEC, 12 * SEC);
        long end = CompressMath.clampTrimEnd(duration, 15 * SEC, 12 * SEC);
        assertTrue(start < end);
        assertTrue(CompressMath.effectiveDuration(duration, 15 * SEC, 12 * SEC) >= 100_000L);
    }

    @Test
    public void unknownDurationFallsBack() {
        assertEquals(0L, CompressMath.clampTrimStart(0, 5 * SEC, 10 * SEC));
        assertEquals(0L, CompressMath.clampTrimEnd(0, 0, 10 * SEC));
        assertEquals(0L, CompressMath.effectiveDuration(0, 0, 10 * SEC));
        assertFalse(CompressMath.isTrimmed(0, 0, 10 * SEC));
    }

    @Test
    public void tinyTrimIsTreatedAsFull() {
        long duration = 30 * SEC;
        // 0.05초만 잘라내는 것은 전체로 본다
        assertFalse(CompressMath.isTrimmed(duration, 50_000L, duration));
        assertTrue(CompressMath.isTrimmed(duration, 300_000L, duration));
        assertTrue(CompressMath.isTrimmed(duration, 0, duration - 300_000L));
    }

    @Test
    public void progressIsRelativeToTrimWindow() {
        long start = 10 * SEC;
        long end = 20 * SEC;
        assertEquals(0f, CompressMath.trimmedProgress(start, start, end), 0.001f);
        assertEquals(0.5f, CompressMath.trimmedProgress(15 * SEC, start, end), 0.001f);
        assertEquals(1f, CompressMath.trimmedProgress(25 * SEC, start, end), 0.001f);
        assertEquals(0f, CompressMath.trimmedProgress(0, start, end), 0.001f);
    }

    @Test
    public void planUsesTrimmedDuration() {
        // 10분 4K 영상을 1분만 남기면 예상 용량도 1/10 수준이어야 한다
        long full = 600 * SEC;
        long trimmed = 60 * SEC;
        CompressMath.Plan fullPlan = CompressMath.plan(
                CompressMath.MODE_KEEP_QUALITY, CompressMath.CODEC_H264,
                1920, 1080, 0, 30, 8_000_000,
                full, 400L * 1024 * 1024, 0, true, "audio/mp4a-latm",
                "video/avc", 128_000);
        CompressMath.Plan trimPlan = CompressMath.plan(
                CompressMath.MODE_KEEP_QUALITY, CompressMath.CODEC_H264,
                1920, 1080, 0, 30, 8_000_000,
                trimmed, 400L * 1024 * 1024, 0, true, "audio/mp4a-latm",
                "video/avc", 128_000);
        assertTrue("자른 계획이 더 작아야 한다", trimPlan.estimatedBytes < fullPlan.estimatedBytes);
        double ratio = (double) trimPlan.estimatedBytes / fullPlan.estimatedBytes;
        assertTrue("용량 비율: " + ratio, ratio > 0.08 && ratio < 0.13);
    }
}
