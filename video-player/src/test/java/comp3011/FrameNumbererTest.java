// Checks that frame digits stay complete and displayed pixels survive buffer reuse.

// OpenAI Codex assisted with testing this project.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import static org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_BGR24;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.JavaFXFrameConverter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javafx.scene.image.Image;

class FrameNumbererTest {
    // Each string lists the seven rows of a five-pixel digit tile.
    private static final String[] DIGITS = {
            "..... .###. .#.#. .#.#. .#.#. .###. .....",
            "..... ...#. ...#. ...#. ...#. ...#. .....",
            "..... .###. ...#. .###. .#... .###. .....",
            "..... .###. ...#. .###. ...#. .###. .....",
            "..... .#.#. .#.#. .###. ...#. ...#. .....",
            "..... .###. .#... .###. ...#. .###. .....",
            "..... .###. .#... .###. .#.#. .###. .....",
            "..... .###. ...#. ...#. ...#. ...#. .....",
            "..... .###. .#.#. .###. .#.#. .###. .....",
            "..... .###. .#.#. .###. ...#. .###. ....."
    };

    @TempDir
    Path temporaryDirectory;

    @Test
    void combinedEffectsProduceCompleteDigitsAndIndependentDisplayImages() throws Exception {
        Path video = Files.createFile(temporaryDirectory.resolve("movie.mp4"));
        CommandLineController shortForm = new CommandLineController(
                new String[] {video.toString(), "-sfbn"});
        CommandLineController longForm = new CommandLineController(new String[] {
                video.toString(), "--scratch-frames", "--flicker-frames",
                "--bleed-frames", "--number-frames"});
        assertEquals(0, shortForm.getExitCode());
        assertEquals(0, longForm.getExitCode());
        assertEquals(List.of(EffectOption.SCRATCH, EffectOption.FLICKER,
                EffectOption.BLEED, EffectOption.NUMBER), shortForm.getEffectOptions());
        assertEquals(shortForm.getEffectOptions(), longForm.getEffectOptions());

        List<FrameProcessor> processors = shortForm.getEffectOptions().stream()
                .map(EffectOption::createProcessor).toList();
        try (Frame source = new Frame(64, 32, Frame.DEPTH_UBYTE, 3);
                JavaFXFrameConverter converter = new JavaFXFrameConverter()) {
            InfoVideo metadata = new InfoVideo("movie", 1_090, 64, 32,
                    source.imageDepth, 3, source.imageStride, 24, 24,
                    41_667, AV_PIX_FMT_BGR24);
            for (FrameProcessor processor : processors) {
                processor.initialise(metadata);
            }

            ByteBuffer pixels = (ByteBuffer) source.image[0];
            for (int number = 620; number <= 629; number++) {
                for (int index = 0; index < pixels.capacity(); index++) {
                    pixels.put(index, (byte) 200);
                }
                InfoFrame info = new InfoFrame(number, number * 41_667L);
                for (FrameProcessor processor : processors) {
                    processor.process(source, info);
                }
                Image image = converter.convert(source);
                assertDigits(image, number);

                // The display image must survive decoder-buffer reuse.
                for (int index = 0; index < pixels.capacity(); index++) {
                    pixels.put(index, (byte) 0);
                }
                assertDigits(image, number);
            }
        }
    }

    private static void assertDigits(Image image, int number) {
        String text = Integer.toString(number);
        int startX = (int) image.getWidth() - 1 - (text.length() * 6 - 1);
        int startY = (int) image.getHeight() - 8;
        for (int digit = 0; digit < text.length(); digit++) {
            String[] rows = DIGITS[text.charAt(digit) - '0'].split(" ");
            for (int y = 0; y < 7; y++) {
                for (int x = 0; x < 5; x++) {
                    int expected = rows[y].charAt(x) == '#' ? 0xffffffff : 0xff000000;
                    assertEquals(expected, image.getPixelReader().getArgb(
                            startX + digit * 6 + x, startY + y),
                            "Frame " + number + ", digit " + digit + ", pixel " + x + "," + y);
                }
            }
        }
    }
}
