import com.youngsu.slimvideo.compress.GifWriter;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import javax.imageio.ImageReader;
import javax.imageio.ImageIO;
import javax.imageio.stream.ImageInputStream;

/**
 * 앱에 들어가는 그대로의 GifWriter 를 JVM 에서 검증하는 프로그램.
 *
 *   javac -d /tmp/gifcheck app/src/main/java/com/youngsu/slimvideo/compress/GifWriter.java \
 *         tools/logic-check/GifWriterCheck.java
 *   java -cp /tmp/gifcheck GifWriterCheck /tmp/out.gif
 *
 * Java ImageIO 로 다시 읽어 프레임 수·크기·색을 확인하고, 만든 파일 경로를 출력한다.
 * (PIL 등 다른 디코더로도 열어 볼 수 있게 파일을 남긴다)
 */
public class GifWriterCheck {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        String outPath = args.length > 0 ? args[0] : "/tmp/slimvideo-check.gif";
        int width = 160;
        int height = 90;
        int frameCount = 8;

        int[][] frames = new int[frameCount][];
        for (int f = 0; f < frameCount; f++) {
            int[] px = new int[width * height];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int r = (x * 255) / width;
                    int g = (y * 255) / height;
                    int b = (f * 255) / frameCount;
                    px[y * width + x] = (r << 16) | (g << 8) | b;
                }
            }
            // 움직이는 사각형
            int cx = (f * width) / frameCount;
            for (int y = height / 3; y < height * 2 / 3; y++) {
                for (int x = cx; x < Math.min(width, cx + 20); x++) {
                    px[y * width + x] = 0xFFFFFF;
                }
            }
            frames[f] = px;
        }

        int[] palette = GifWriter.buildPalette(frames, 256);
        check("팔레트 크기 <= 256", palette.length <= 256 && palette.length >= 2);

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        GifWriter writer = new GifWriter(buffer, width, height, palette, 120);
        for (int[] frame : frames) writer.addFrame(frame);
        writer.finish();
        byte[] data = buffer.toByteArray();
        Files.write(new File(outPath).toPath(), data);
        check("파일 저장", new File(outPath).length() > 0);

        ImageReader reader = ImageIO.getImageReadersByFormatName("gif").next();
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            reader.setInput(input);
            int count = reader.getNumImages(true);
            check("ImageIO 프레임 수 = " + frameCount + " (실제 " + count + ")", count == frameCount);
            BufferedImage first = reader.read(0);
            check("크기 " + width + "x" + height, first.getWidth() == width && first.getHeight() == height);
            BufferedImage last = reader.read(frameCount - 1);
            check("마지막 프레임 읽기", last != null);
            int rgb = first.getRGB(width / 2, height / 2) & 0xFFFFFF;
            System.out.println("  첫 프레임 가운데 색 = #" + String.format("%06X", rgb));
            check("그라데이션 색이 살아 있음", ((rgb >> 16) & 0xFF) > 100 && ((rgb >> 8) & 0xFF) > 40);
        } finally {
            reader.dispose();
        }

        System.out.println("RESULT passed=" + passed + " failed=" + failed + " file=" + outPath);
        if (failed > 0) System.exit(1);
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("PASS " + name);
        } else {
            failed++;
            System.out.println("FAIL " + name);
        }
    }
}
