package com.youngsu.slimvideo.compress;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 움짤(GIF) 인코더 검증.
 *
 * 만든 바이트를 GIF89a 구조(머리말·전역 팔레트·그래픽 제어·이미지 설명자·LZW 서브블록·꼬리표)로
 * 직접 풀어 프레임 수·지연·크기·색을 확인한다. (기기 없이 JVM 에서 도는 단위 테스트)
 *
 * ImageIO 로 실제 디코딩되는지는 tools/logic-check/GifWriterCheck.java 에서 한 번 더 확인한다.
 */
public class GifWriterTest {

    /** 구조를 푼 결과 */
    private static final class Parsed {
        int width;
        int height;
        int frames;
        int delayCentis = -1;
        int lzwMinCodeSize = -1;
        List<int[]> palette = new ArrayList<>();
        boolean loopExtension;
        boolean terminated;
    }

    private static int[][] frames(int count, int width, int height) {
        int[][] frames = new int[count][];
        for (int f = 0; f < count; f++) {
            int[] px = new int[width * height];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    if (x < width / 3) {
                        px[y * width + x] = 0xE02020;           // 빨강
                    } else if (x < width * 2 / 3) {
                        px[y * width + x] = 0x20C040;           // 초록
                    } else {
                        px[y * width + x] = 0x2040E0;           // 파랑
                    }
                }
            }
            // 프레임마다 아래쪽 한 줄을 바꿔 움직임을 만든다
            for (int x = 0; x < width; x++) {
                px[(height - 1 - f) * width + x] = 0x101010;
            }
            frames[f] = px;
        }
        return frames;
    }

    /** GIF89a 바이트를 구조 단위로 읽는다 */
    private static Parsed parse(byte[] data) {
        Parsed parsed = new Parsed();
        assertEquals("GIF89a", new String(data, 0, 6, java.nio.charset.StandardCharsets.US_ASCII));
        parsed.width = (data[6] & 0xFF) | ((data[7] & 0xFF) << 8);
        parsed.height = (data[8] & 0xFF) | ((data[9] & 0xFF) << 8);
        int packed = data[10] & 0xFF;
        int pos = 13;
        if ((packed & 0x80) != 0) {
            int entries = 1 << ((packed & 0x07) + 1);
            for (int i = 0; i < entries && pos + 2 < data.length; i++) {
                int c = ((data[pos] & 0xFF) << 16) | ((data[pos + 1] & 0xFF) << 8) | (data[pos + 2] & 0xFF);
                parsed.palette.add(new int[]{c});
                pos += 3;
            }
        }
        while (pos < data.length) {
            int block = data[pos++] & 0xFF;
            if (block == 0x3B) {
                parsed.terminated = true;
                break;
            }
            if (block == 0x21) {
                int label = data[pos++] & 0xFF;
                if (label == 0xF9) {
                    int size = data[pos++] & 0xFF;
                    int delay = (data[pos + 1] & 0xFF) | ((data[pos + 2] & 0xFF) << 8);
                    if (parsed.delayCentis < 0) parsed.delayCentis = delay;
                    pos += size;
                    pos += 1; // 블록 끝 0x00
                } else if (label == 0xFF) {
                    int size = data[pos++] & 0xFF;
                    String app = new String(data, pos, size, java.nio.charset.StandardCharsets.US_ASCII);
                    if (app.contains("NETSCAPE")) parsed.loopExtension = true;
                    pos += size;
                    pos = skipSubBlocks(data, pos);
                } else {
                    pos = skipSubBlocks(data, pos);
                }
                continue;
            }
            if (block == 0x2C) {
                parsed.frames++;
                pos += 8; // left, top, width, height (각 2바이트)
                int imagePacked = data[pos++] & 0xFF;
                if ((imagePacked & 0x80) != 0) {
                    int entries = 1 << ((imagePacked & 0x07) + 1);
                    pos += entries * 3;
                }
                parsed.lzwMinCodeSize = data[pos++] & 0xFF;
                pos = skipSubBlocks(data, pos);
                continue;
            }
            throw new AssertionError("알 수 없는 블록 0x" + Integer.toHexString(block) + " @" + (pos - 1));
        }
        return parsed;
    }

    private static int skipSubBlocks(byte[] data, int pos) {
        while (pos < data.length) {
            int size = data[pos++] & 0xFF;
            if (size == 0) return pos;
            pos += size;
        }
        throw new AssertionError("서브블록이 끝나지 않았습니다");
    }

    @Test
    public void writesValidGifStructure() throws Exception {
        int width = 30;
        int height = 18;
        int[][] frames = frames(3, width, height);
        int[] palette = GifWriter.buildPalette(frames, 256);
        assertTrue("팔레트가 비면 안 된다", palette.length > 0);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        GifWriter writer = new GifWriter(out, width, height, palette, 120);
        for (int[] frame : frames) writer.addFrame(frame);
        writer.finish();

        Parsed parsed = parse(out.toByteArray());
        assertEquals(width, parsed.width);
        assertEquals(height, parsed.height);
        assertEquals("프레임 수", 3, parsed.frames);
        assertTrue("무한 반복 확장", parsed.loopExtension);
        assertTrue("꼬리표", parsed.terminated);
        assertEquals("LZW 최소 코드 크기", 8, parsed.lzwMinCodeSize);
        assertEquals("전역 팔레트 256색", 256, parsed.palette.size());
        assertEquals("지연 120ms = 12", 12, parsed.delayCentis);
    }

    @Test
    public void paletteKeepsFrameColors() throws Exception {
        int[][] frames = frames(1, 30, 18);
        int[] palette = GifWriter.buildPalette(frames, 256);
        Set<Integer> colors = new HashSet<>();
        for (int c : palette) colors.add(c);
        assertTrue("빨강 유지", colors.contains(0xE02020));
        assertTrue("초록 유지", colors.contains(0x20C040));
        assertTrue("파랑 유지", colors.contains(0x2040E0));
    }

    @Test
    public void singleFrameAndTinySize() throws Exception {
        int width = 8;
        int height = 8;
        int[] px = new int[width * height];
        java.util.Arrays.fill(px, 0x808080);
        int[] palette = GifWriter.buildPalette(new int[][]{px}, 16);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        GifWriter writer = new GifWriter(out, width, height, palette, 50);
        writer.addFrame(px);
        writer.finish();
        writer.finish(); // 두 번 불러도 꼬리표는 한 번만

        Parsed parsed = parse(out.toByteArray());
        assertEquals(1, parsed.frames);
        assertEquals(5, parsed.delayCentis);
        byte[] data = out.toByteArray();
        assertEquals("마지막 바이트가 꼬리표", 0x3B, data[data.length - 1] & 0xFF);
    }

    @Test
    public void paletteFallsBackToGrayscale() {
        int[] palette = GifWriter.buildPalette(null, 256);
        assertTrue(palette.length >= 2);
        for (int c : palette) {
            assertEquals("회색조", (c >> 16) & 0xFF, c & 0xFF);
        }
    }

    @Test
    public void paletteOfTwoColorsStaysTwo() {
        int[][] sample = new int[2][];
        int[] a = new int[120];
        int[] b = new int[120];
        java.util.Arrays.fill(a, 0xFF0000);
        java.util.Arrays.fill(b, 0x00FF00);
        sample[0] = a;
        sample[1] = b;
        int[] palette = GifWriter.buildPalette(sample, 256);
        assertEquals(2, palette.length);
        Set<Integer> colors = new HashSet<>();
        for (int c : palette) colors.add(c);
        assertTrue(colors.contains(0xFF0000));
        assertTrue(colors.contains(0x00FF00));
    }

    @Test
    public void rejectsWrongFrameSize() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int[] palette = GifWriter.buildPalette(null, 8);
        GifWriter writer = new GifWriter(out, 10, 10, palette, 100);
        try {
            writer.addFrame(new int[10]);
            throw new AssertionError("크기가 다른 프레임은 거부해야 한다");
        } catch (IllegalArgumentException expected) {
            // 정상
        } catch (Exception other) {
            throw new AssertionError(other);
        }
    }

    @Test
    public void rejectsBadSize() {
        try {
            new GifWriter(new ByteArrayOutputStream(), 0, 10, new int[]{0}, 100);
            throw new AssertionError("0 크기는 거부해야 한다");
        } catch (IllegalArgumentException expected) {
            // 정상
        }
    }

    @Test
    public void oddFrameValuesDoNotBreak() throws Exception {
        int width = 7;
        int height = 5;
        int[] frame = new int[width * height];
        for (int i = 0; i < frame.length; i++) frame[i] = (i * 37) & 0xFFFFFF;
        int[] palette = GifWriter.buildPalette(new int[][]{frame}, 32);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        GifWriter writer = new GifWriter(out, width, height, palette, 90);
        writer.addFrame(frame);
        writer.finish();
        Parsed parsed = parse(out.toByteArray());
        assertEquals(1, parsed.frames);
        assertEquals(width, parsed.width);
        assertEquals(height, parsed.height);
        assertEquals(9, parsed.delayCentis);
    }

    @Test
    public void manyFramesKeepCounting() throws Exception {
        int width = 12;
        int height = 12;
        int[][] frames = frames(6, width, height);
        int[] palette = GifWriter.buildPalette(frames, 64);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        GifWriter writer = new GifWriter(out, width, height, palette, 80);
        for (int[] frame : frames) writer.addFrame(frame);
        writer.finish();
        assertEquals(6, parse(out.toByteArray()).frames);
    }
}
