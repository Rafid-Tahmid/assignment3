// Checks CLI options and compares help output with the exact text in cli-help.txt.

// OpenAI Codex assisted with testing this project.

/*
 * COMP3011 Assignment 2 regression tests.
 * Author: Rafid — a1933540
 */
package comp3011;

import static comp3011.EffectOption.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

// The CLI writes to System.out. Keep capture exclusive if parallel tests are enabled later.
@ResourceLock(Resources.SYSTEM_OUT)
class CommandLineControllerTest {
    @TempDir
    Path temporaryDirectory;

    private Path video;

    @BeforeEach
    void createInputFile() throws IOException {
        // Parsing checks existence only; no decoder or real video is needed.
        video = Files.createFile(temporaryDirectory.resolve("test movie.mp4"));
    }

    static Stream<Arguments> equivalentOptions() {
        return Stream.of(
                Arguments.of((Object) new String[] {"--jitter-frames", "--flicker-frames",
                        "--dust-frames", "--dust-frames", "--number-frames"}),
                Arguments.of((Object) new String[] {"-j", "-f", "-d", "-d", "-n"}),
                Arguments.of((Object) new String[] {"-jfddn"}),
                Arguments.of((Object) new String[] {"-jf", "--dust-frames", "-d", "--number-frames"}));
    }

    @ParameterizedTest
    @MethodSource("equivalentOptions")
    void equivalentFormsPreserveOrderAndRepetition(String[] options) {
        CommandLineController cli = parseWithVideo(options);

        assertValidLaunch(cli);
        assertEquals(List.of(JITTER, FLICKER, DUST, DUST, NUMBER), cli.getEffectOptions());
    }

    @Test
    void allElevenEffectsHaveTheSpecifiedShortAndLongOptions() {
        List<EffectOption> expected = List.of(NUMBER, SCRATCH, FLICKER, BLACK_AND_WHITE,
                YELLOW, VIGNETTE, DUST, JITTER, MOTTLE, BLEED, PEPPER);
        CommandLineController shortOptions = parseWithVideo("-nsfwyvdjmbp");
        CommandLineController longOptions = parseWithVideo("--number-frames", "--scratch-frames",
                "--flicker-frames", "--black-and-white", "--yellow-frames", "--vignette-frames",
                "--dust-frames", "--jitter-frames", "--mottle-frames", "--bleed-frames", "--pepper-frames");

        assertValidLaunch(shortOptions);
        assertValidLaunch(longOptions);
        assertEquals(expected, shortOptions.getEffectOptions());
        assertEquals(expected, longOptions.getEffectOptions());
    }

    @Test
    void helpExamplePreservesBothRepeatedEffects() {
        CommandLineController cli = parseWithVideo("-nssnfwyvdjmbp");

        assertValidLaunch(cli);
        assertEquals(List.of(NUMBER, SCRATCH, SCRATCH, NUMBER, FLICKER, BLACK_AND_WHITE,
                YELLOW, VIGNETTE, DUST, JITTER, MOTTLE, BLEED, PEPPER), cli.getEffectOptions());
    }

    @ParameterizedTest
    @ValueSource(strings = {"-ax2Ssns", "--audio --maximise --monitor-2 --subtitle-frames -sns"})
    void launchOptionsWorkAlongsideEffects(String options) {
        CommandLineController cli = parseWithVideo(options.split(" "));

        assertValidLaunch(cli);
        assertTrue(cli.isAudioRequested());
        assertTrue(cli.isSubtitlesRequested());
        assertTrue(cli.isMaximiseRequested());
        assertEquals(Integer.valueOf(2), cli.getDisplayId());
        assertEquals(List.of(SCRATCH, NUMBER, SCRATCH), cli.getEffectOptions());
    }

    @Test
    void noEffectsLeavesTheProcessorSelectionEmpty() {
        CommandLineController cli = parseWithVideo();

        assertValidLaunch(cli);
        assertTrue(cli.getEffectOptions().isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"--unknown-effect", "-q", "-nq", "-"})
    void unknownOptionsPreventLaunch(String option) {
        CommandLineController cli = parseWithVideo(option);

        assertEquals(1, cli.getExitCode());
        assertFalse(cli.shouldLaunchApplication());
        assertTrue(cli.getErrorMessage().startsWith("Unknown option:"));
    }

    @Test
    void conflictingMonitorsPreventLaunch() {
        CommandLineController cli = parseWithVideo("-12");

        assertEquals(1, cli.getExitCode());
        assertFalse(cli.shouldLaunchApplication());
        assertEquals("Only one display option can be used", cli.getErrorMessage());
    }

    @Test
    void missingFilePreventsLaunch() {
        Path missing = temporaryDirectory.resolve("missing.mp4");
        CommandLineController cli = parse(missing.toString()).controller();

        assertEquals(1, cli.getExitCode());
        assertFalse(cli.shouldLaunchApplication());
        assertNull(cli.getVideoFile());
        assertEquals("File not found: " + missing, cli.getErrorMessage());
    }

    @Test
    void multipleFilesPreventLaunch() throws IOException {
        Path second = Files.createFile(temporaryDirectory.resolve("second.mp4"));
        CommandLineController cli = parse(video.toString(), second.toString()).controller();

        assertEquals(1, cli.getExitCode());
        assertFalse(cli.shouldLaunchApplication());
        assertEquals("Usage: VideoPlayer [options] [video-file]", cli.getErrorMessage());
    }

    @Test
    void missingArgumentsPreventLaunch() {
        CommandLineController cli = parse().controller();

        assertEquals(1, cli.getExitCode());
        assertFalse(cli.shouldLaunchApplication());
        assertEquals("No video file specified.", cli.getErrorMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"--help", "-h"})
    void helpMatchesTheSpecificationExactly(String option) throws IOException {
        ParseResult result = parse(option);
        String expected;
        // Independent fixture transcribed from the specification, not generated from production help.
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream("/cli-help.txt"))) {
            expected = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertEquals(0, result.controller().getExitCode());
        assertFalse(result.controller().shouldLaunchApplication());
        assertNull(result.controller().getErrorMessage());
        // Normalize platform line endings only; spaces and blank lines must still match.
        assertEquals(expected.replace("\r\n", "\n"), result.output().replace("\r\n", "\n"));
    }

    @Test
    void callerCannotChangeParsedSelections() {
        CommandLineController cli = parseWithVideo("-sns");

        assertThrows(UnsupportedOperationException.class, () -> cli.getEffectOptions().add(DUST));
        assertEquals(List.of(SCRATCH, NUMBER, SCRATCH), cli.getEffectOptions());
    }

    @ParameterizedTest
    @EnumSource(EffectOption.class)
    void eachOccurrenceCreatesAnIndependentProcessor(EffectOption effect) {
        FrameProcessor first = effect.createProcessor();
        FrameProcessor second = effect.createProcessor();

        assertNotNull(first);
        assertNotNull(second);
        assertEquals(first.getClass(), second.getClass());
        assertNotSame(first, second, "Repeated effects must not share mutable processor state");
    }

    private CommandLineController parseWithVideo(String... options) {
        String[] arguments = Arrays.copyOf(options, options.length + 1);
        arguments[options.length] = video.toString();
        return parse(arguments).controller();
    }

    private void assertValidLaunch(CommandLineController cli) {
        assertNull(cli.getErrorMessage());
        assertEquals(0, cli.getExitCode());
        assertTrue(cli.shouldLaunchApplication());
        assertEquals(video.toFile(), cli.getVideoFile());
    }

    private ParseResult parse(String... arguments) {
        PrintStream originalOutput = System.out;
        ByteArrayOutputStream capturedOutput = new ByteArrayOutputStream();
        try (PrintStream capture = new PrintStream(capturedOutput, true, StandardCharsets.UTF_8)) {
            System.setOut(capture);
            CommandLineController controller = new CommandLineController(arguments);
            return new ParseResult(controller, capturedOutput.toString(StandardCharsets.UTF_8));
        } finally {
            // Restore even if parsing throws, so later tests keep their normal output.
            System.setOut(originalOutput);
        }
    }

    private record ParseResult(CommandLineController controller, String output) {
    }
}
