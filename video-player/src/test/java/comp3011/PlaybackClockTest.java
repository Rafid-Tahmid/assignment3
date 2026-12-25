// Checks how the playback clock starts, pauses and follows audio time.

// OpenAI Codex assisted with testing this project.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PlaybackClockTest {
    private final AtomicLong now = new AtomicLong();
    private final PlaybackClock clock = new PlaybackClock(now::get);

    @ParameterizedTest
    @ValueSource(longs = {-2_000_000_000L, 0L})
    void audioAndVideoUseTheSameMediaTimeline(long initialNanoTime) {
        now.set(initialNanoTime);
        clock.reset(5_000_000, false);
        assertEquals(5_000_000, clock.positionUs());

        now.addAndGet(30_000_000);
        assertEquals(5_030_000, clock.positionUs());
        assertTrue(clock.isDue(5_060_000, 30_000), "Audio uses the common time plus device lead");
        assertFalse(clock.isDue(5_040_000, 0), "Video must wait for its own timestamp");

        now.addAndGet(9_999_000);
        assertFalse(clock.isDue(5_040_000, 0));
        now.addAndGet(1_000);
        assertTrue(clock.isDue(5_040_000, 0));
        assertFalse(clock.isDue(5_060_000, 0));
    }

    @Test
    void pauseFreezesTimeAndResumeExcludesTheWholePause() {
        clock.reset(10_000, false);
        now.addAndGet(25_000_000);
        clock.pause();
        assertEquals(35_000, clock.positionUs());

        now.addAndGet(3_000_000_000L);
        assertEquals(35_000, clock.positionUs());
        assertFalse(clock.isDue(0, Long.MAX_VALUE), "Paused output stays stopped even if overdue");
        clock.pause();
        now.addAndGet(1_000_000_000);
        clock.resume();
        assertEquals(35_000, clock.positionUs());

        now.addAndGet(10_000_000);
        assertEquals(45_000, clock.positionUs());
        clock.resume();
        now.addAndGet(5_000_000);
        assertEquals(50_000, clock.positionUs());
    }

    @Test
    void resetReplacesOldTimingAndCanStartPausedAfterASeek() {
        clock.reset(0, false);
        now.addAndGet(1_000_000_000);
        clock.pause();
        now.addAndGet(10_000_000_000L);

        clock.reset(20_000_000, true);
        now.addAndGet(5_000_000_000L);
        assertEquals(20_000_000, clock.positionUs());
        assertFalse(clock.isDue(20_000_000, 0));
        clock.resume();
        now.addAndGet(500_000_000);
        assertEquals(20_500_000, clock.positionUs());

        clock.reset(2_000_000, false);
        now.addAndGet(40_000_000);
        assertEquals(2_040_000, clock.positionUs());
        assertTrue(clock.isDue(2_040_000, 0));
    }

    @Test
    void pauseDoesNotDiscardFractionsOfAMicrosecond() {
        clock.reset(0, false);
        now.addAndGet(750);
        clock.pause();
        now.addAndGet(10_000);
        clock.resume();
        now.addAndGet(250);
        assertEquals(1, clock.positionUs());
    }

    @Test
    void elapsedTimeSurvivesSignedNanoTimeWraparound() {
        now.set(Long.MAX_VALUE - 500);
        clock.reset(7_000_000, false);
        now.addAndGet(2_000);
        assertTrue(now.get() < 0);
        assertEquals(7_000_002, clock.positionUs());
        clock.pause();
        now.addAndGet(5_000);
        clock.resume();
        now.addAndGet(3_000);
        assertEquals(7_000_005, clock.positionUs());
    }

    @Test
    void unstartedClockDoesNotReleaseOutput() {
        assertFalse(clock.isDue(0, 0));
        assertThrows(IllegalStateException.class, clock::positionUs);
        assertThrows(IllegalStateException.class, clock::pause);
        assertThrows(IllegalStateException.class, clock::resume);
        clock.reset(0, false);
        assertTrue(clock.isDue(0, 0));
    }
}
