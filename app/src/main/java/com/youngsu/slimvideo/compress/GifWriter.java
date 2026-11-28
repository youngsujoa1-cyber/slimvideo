package com.youngsu.slimvideo.compress;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * GIF89a 인코더 — 외부 라이브러리 없이 동영상 프레임을 움짤(GIF)로 만든다.
 *
 * Android 클래스에 기대지 않는 순수 Java 라서 기기 없이 JVM 에서 그대로 검증한다
 * (검증 프로그램: app/src/test/java/.../GifWriterTest.java — ImageIO 로 다시 읽어 확인).
 *
 * · 팔레트: 표본 프레임의 색을 모아 median cut 으로 256색을 고른다
 * · LZW: 8비트 인덱스를 가변 길이 코드(9~12비트)로 압축한다
 * · 반복: 무한 반복(NETSCAPE2.0), 프레임 지연은 1/100초 단위
 *
 * 프레임을 한 장씩 받아 바로 쓰므로 긴 구간도 메모리를 적게 쓴다.
 */
public final class GifWriter {

    private static final int MAX_COLORS = 256;
    private static final int CLEAR_CODE = 256;
    private static final int EOI_CODE = 257;

    private final OutputStream out;
    private final int width;
    private final int height;
    private final int[] palette;
    private final int delayCentiseconds;
    private final int[] lookup = new int[1 << 15];
    private boolean headerWritten = false;
    private boolean finished = false;

    /**
     * @param out    GIF 를 쓸 스트림 (닫지 않는다)
     * @param width  가로 (2 이상)
     * @param height 세로 (2 이상)
     * @param palette 전역 팔레트 (최대 256색, 0xRRGGBB)
     * @param delayMs 프레임 하나를 보여 줄 시간(밀리초)
     */
    public GifWriter(OutputStream out, int width, int height, int[] palette, int delayMs) {
        if (width < 2 || height < 2) throw new IllegalArgumentException("잘못된 크기: " + width + "x" + height);
        if (palette == null || palette.length == 0) throw new IllegalArgumentException("팔레트가 비었습니다");
        this.out = out;
        this.width = width;
        this.height = height;
        this.palette = new int[MAX_COLORS];
        System.arraycopy(palette, 0, this.palette, 0, Math.min(palette.length, MAX_COLORS));
        this.delayCentiseconds = Math.max(2, Math.min(65535, Math.round(delayMs / 10f)));
        for (int i = 0; i < lookup.length; i++) lookup[i] = -1;
    }

    /** 머리말 + 전역 팔레트 + 무한 반복 설정을 쓴다 (첫 프레임 전에 한 번) */
    private void writeHeader() throws IOException {
        if (headerWritten) return;
        headerWritten = true;
        out.write(new byte[]{'G', 'I', 'F', '8', '9', 'a'});
        writeShort(width);
        writeShort(height);
        out.write(0xF7); // 전역 색 표 있음 · 8비트 · 256색
        out.write(0);    // 배경색 인덱스
        out.write(0);    // 종횡비
        for (int i = 0; i < MAX_COLORS; i++) {
            int c = palette[i];
            out.write((c >> 16) & 0xFF);
            out.write((c >> 8) & 0xFF);
            out.write(c & 0xFF);
        }
        // 무한 반복
        out.write(0x21);
        out.write(0xFF);
        out.write(0x0B);
        out.write(new byte[]{'N', 'E', 'T', 'S', 'C', 'A', 'P', 'E', '2', '.', '0'});
        out.write(0x03);
        out.write(0x01);
        out.write(0x00);
        out.write(0x00);
        out.write(0x00);
    }

    /** 프레임 한 장 (0x00RRGGBB 또는 0xAARRGGBB 배열, 길이 = width*height) */
    public void addFrame(int[] argb) throws IOException {
        if (argb == null || argb.length < width * height) {
            throw new IllegalArgumentException("프레임 크기가 맞지 않습니다");
        }
        writeHeader();
        int[] indices = new int[width * height];
        for (int i = 0; i < indices.length; i++) {
            int c = argb[i] & 0xFFFFFF;
            int key = (((c >> 19) & 31) << 10) | (((c >> 11) & 31) << 5) | ((c >> 3) & 31);
            int v = lookup[key];
            if (v < 0) {
                v = nearest(palette, c);
                lookup[key] = v;
            }
            indices[i] = v;
        }

        // 그래픽 제어 — 지연 + 처리 방법(이전 프레임 유지)
        out.write(0x21);
        out.write(0xF9);
        out.write(0x04);
        out.write(0x04);
        out.write(delayCentiseconds & 0xFF);
        out.write((delayCentiseconds >> 8) & 0xFF);
        out.write(0x00);
        out.write(0x00);
        // 이미지 설명자
        out.write(0x2C);
        out.write(0);
        out.write(0);
        out.write(0);
        out.write(0);
        writeShort(width);
        writeShort(height);
        out.write(0x00);
        out.write(8); // LZW 최소 코드 크기
        lzw(indices);
    }

    /** 꼬리표(0x3B)를 쓰고 끝낸다. 여러 번 불러도 한 번만 쓴다. */
    public void finish() throws IOException {
        if (finished) return;
        finished = true;
        writeHeader();
        out.write(0x3B);
        out.flush();
    }

    // ------------------------------------------------------------------ 팔레트

    /**
     * 표본 프레임들에서 median cut 으로 팔레트를 만든다.
     * 표본이 없으면 회색조 8단계를 돌려준다.
     */
    public static int[] buildPalette(int[][] sampleFrames, int max) {
        HashMap<Integer, Integer> counts = new HashMap<>(4096);
        if (sampleFrames != null) {
            for (int[] px : sampleFrames) {
                if (px == null) continue;
                // 너무 촘촘히 보지 않도록 3픽셀마다 센다
                for (int i = 0; i < px.length; i += 3) {
                    int c = px[i] & 0xFFFFFF;
                    Integer prev = counts.get(c);
                    counts.put(c, prev == null ? 1 : prev + 1);
                }
            }
        }
        if (counts.isEmpty()) {
            int[] gray = new int[8];
            for (int i = 0; i < 8; i++) {
                int v = i * 255 / 7;
                gray[i] = (v << 16) | (v << 8) | v;
            }
            return gray;
        }

        int[] allColors = new int[counts.size()];
        int n = 0;
        for (Integer c : counts.keySet()) allColors[n++] = c;

        java.util.List<Box> boxes = new java.util.ArrayList<>();
        boxes.add(new Box(allColors, counts));
        int target = Math.max(2, Math.min(MAX_COLORS, max));
        while (boxes.size() < target) {
            int pick = -1;
            long best = -1L;
            for (int i = 0; i < boxes.size(); i++) {
                Box b = boxes.get(i);
                if (b.colors.length < 2) continue;
                long span = b.span();
                if (span > best) {
                    best = span;
                    pick = i;
                }
            }
            if (pick < 0) break;
            Box box = boxes.remove(pick);
            Box[] pair = box.split();
            boxes.add(pair[0]);
            boxes.add(pair[1]);
        }
        int[] palette = new int[boxes.size()];
        for (int i = 0; i < boxes.size(); i++) palette[i] = boxes.get(i).average();
        return palette;
    }

    private static final class Box {
        final int[] colors;
        private final Map<Integer, Integer> counts;
        private int rMin = 255, rMax = 0;
        private int gMin = 255, gMax = 0;
        private int bMin = 255, bMax = 0;

        Box(int[] colors, Map<Integer, Integer> counts) {
            this.colors = colors;
            this.counts = counts;
            for (int c : colors) {
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                if (r < rMin) rMin = r;
                if (r > rMax) rMax = r;
                if (g < gMin) gMin = g;
                if (g > gMax) gMax = g;
                if (b < bMin) bMin = b;
                if (b > bMax) bMax = b;
            }
        }

        long span() {
            return Math.max(rMax - rMin, Math.max(gMax - gMin, bMax - bMin));
        }

        int average() {
            long r = 0, g = 0, b = 0, n = 0;
            for (int c : colors) {
                Integer w = counts.get(c);
                long weight = w == null ? 1 : w;
                r += ((c >> 16) & 0xFF) * weight;
                g += ((c >> 8) & 0xFF) * weight;
                b += (c & 0xFF) * weight;
                n += weight;
            }
            if (n == 0) return 0;
            return (((int) (r / n)) << 16) | (((int) (g / n)) << 8) | (int) (b / n);
        }

        Box[] split() {
            int rSpan = rMax - rMin;
            int gSpan = gMax - gMin;
            int bSpan = bMax - bMin;
            final int shift;
            if (rSpan >= gSpan && rSpan >= bSpan) shift = 16;
            else if (gSpan >= bSpan) shift = 8;
            else shift = 0;

            Integer[] boxed = new Integer[colors.length];
            for (int i = 0; i < colors.length; i++) boxed[i] = colors[i];
            java.util.Arrays.sort(boxed, (a, b) -> Integer.compare((a >> shift) & 0xFF, (b >> shift) & 0xFF));
            int mid = boxed.length / 2;
            int[] left = new int[mid];
            int[] right = new int[boxed.length - mid];
            for (int i = 0; i < mid; i++) left[i] = boxed[i];
            for (int i = mid; i < boxed.length; i++) right[i - mid] = boxed[i];
            return new Box[]{new Box(left, counts), new Box(right, counts)};
        }
    }

    private static int nearest(int[] palette, int c) {
        int r = (c >> 16) & 0xFF;
        int g = (c >> 8) & 0xFF;
        int b = c & 0xFF;
        int best = 0;
        int bestD = Integer.MAX_VALUE;
        for (int i = 0; i < palette.length; i++) {
            int pc = palette[i];
            int dr = r - ((pc >> 16) & 0xFF);
            int dg = g - ((pc >> 8) & 0xFF);
            int db = b - (pc & 0xFF);
            int d = dr * dr + dg * dg + db * db;
            if (d < bestD) {
                bestD = d;
                best = i;
                if (d == 0) break;
            }
        }
        return best;
    }

    // --------------------------------------------------------------------- LZW

    private void lzw(int[] data) throws IOException {
        BitWriter bits = new BitWriter(out);
        bits.write(CLEAR_CODE, 9);
        int codeSize = 9;
        int next = 258;
        HashMap<Integer, Integer> dict = new HashMap<>(4096);
        int prefix = data[0];
        for (int i = 1; i < data.length; i++) {
            int k = data[i];
            int key = (prefix << 8) | k;
            Integer found = dict.get(key);
            if (found != null) {
                prefix = found;
            } else {
                bits.write(prefix, codeSize);
                if (next < 4096) {
                    dict.put(key, next);
                    next++;
                    if (next > (1 << codeSize) && codeSize < 12) codeSize++;
                } else {
                    bits.write(CLEAR_CODE, codeSize);
                    dict = new HashMap<>(4096);
                    codeSize = 9;
                    next = 258;
                }
                prefix = k;
            }
        }
        bits.write(prefix, codeSize);
        bits.write(EOI_CODE, codeSize);
        bits.flush();
        out.write(0x00); // 데이터 블록 끝
    }

    /** LSB 우선 비트 기록기 — 255바이트 서브블록으로 나눠 쓴다 */
    private static final class BitWriter {
        private final OutputStream out;
        private final ByteArrayOutputStream block = new ByteArrayOutputStream(256);
        private int acc = 0;
        private int bits = 0;

        BitWriter(OutputStream out) {
            this.out = out;
        }

        void write(int code, int size) throws IOException {
            acc |= (code << bits);
            bits += size;
            while (bits >= 8) {
                block.write(acc & 0xFF);
                acc >>>= 8;
                bits -= 8;
                if (block.size() == 255) flushBlock();
            }
        }

        private void flushBlock() throws IOException {
            if (block.size() == 0) return;
            out.write(block.size());
            block.writeTo(out);
            block.reset();
        }

        void flush() throws IOException {
            if (bits > 0) {
                block.write(acc & 0xFF);
                acc = 0;
                bits = 0;
            }
            flushBlock();
        }
    }

    private void writeShort(int value) throws IOException {
        out.write(value & 0xFF);
        out.write((value >> 8) & 0xFF);
    }
}
