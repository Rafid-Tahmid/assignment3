<!-- How to build the player, use its controls and run the playback tests. -->

# COMP3011 Assignment 2 — Video Player

Rafid — a1933540

This project adds command-line effect selection and multithreaded playback to the
supplied JavaFX player. Decoding, effects and audio run on workers so the GUI can
handle input and resizing during playback.

## Build and run

Requires JDK 25, Maven and a graphical desktop. Maven downloads the JavaFX and
JavaCV dependencies. Use your own video file; it can be outside the project.

```sh
mvn validate
mvn compile
mvn package
mvn verify
mvn javafx:run '-Djavafx.args=--help'
mvn javafx:run '-Djavafx.args=--audio -sfwyvdjmbpn "../movie.mp4"'
```

Replace the video path as needed. `mvn package` runs the unit tests and creates the
application JAR. `mvn verify` also runs the GUI load comparison and opens temporary
player windows.

## Effects and controls

Effects run in command-line order and can be repeated. For example, `-sns` applies
scratch, number, then a second scratch. Long, short and stacked options can be mixed.
Use `--help` for the full option list.

| Key | Action |
| --- | --- |
| Space | Pause/resume |
| Left / Right | Back/forward five seconds |
| Home | Restart |
| A | Mute/unmute |
| Esc | Stop and close |

The buttons provide the same actions and show hotkeys in their tooltips. Seeking
while paused shows one preview and stays paused. Seeking or restarting the same
file keeps the window's size and position.

To add an effect, implement `FrameProcessor`, register its option names and factory
in [EffectOption](src/main/java/comp3011/EffectOption.java), and update the CLI help
and regression tests. The parser collects selections; the model creates a separate
processor for every occurrence, including repeated effects.

## Threading design

| Component | Work |
| --- | --- |
| `VideoPlayerModel` | Handles controls and presents due images on JavaFX. |
| `PlaybackSession` / `PlaybackClock` | Manage one playback generation, media time, pause and completion. |
| `FrameDecoder` | Owns the FFmpeg grabber and copies decoded video and audio. |
| `DecodedFramePipeline` | Coordinates decoding and feeds video into the effect pipeline. |
| `FramePipeline` / `FrameProcessingStage` | Apply ordered groups of effects on worker threads. |
| `AudioOutputWorker` / `AudioPlayer` | Schedule sound and own the audio device. |

Different groups process different frames at the same time. Within a group, effects
run serially in CLI order. The number of effect workers is limited to
`min(effectCount, max(1, availableProcessors - 2))`. On eight CPUs, 41 effects use six
workers, leaving room for decoding, audio and rendering. This also reduces queue
handoffs and the number of full-size frames held in memory. Effect workers request
a priority one below normal; the OS decides how to apply that hint. A slow group
can still limit throughput because effects have different costs.

Video queues have one slot each. The separate audio queue has at least 32 slots,
so bursts of audio packets do not stop the shared decoder from reaching the next
video frame while sound is being paced.

The original single-thread model and audio helper are isolated under
[src/test/java/comp3011/baseline](src/test/java/comp3011/baseline). They are used for
comparison tests and are excluded from the application JAR. Current PCM conversion
belongs to `AudioPacket`.

## Why the concurrent design is safe

The decoder copies borrowed JavaCV buffers before another grab can reuse them.
Each `FramePacket` owns its copied pixels, and each `AudioPacket` owns its PCM array.
A successful queue handoff transfers ownership: the sender stops using the packet
and the receiver becomes responsible for it. FIFO queues preserve frame order and
publish completed pixel writes to the next worker. Each processor has one worker
owner, so its mutable buffers cannot be used concurrently.

Synchronized methods protect shared pipeline/session state, clock updates and audio
controls. Blocking queue waits, effect processing, device I/O and worker joins stay
outside those control locks. A producer waiting for input space releases the pipeline
monitor; input removal, stop and failure signal it to recheck the condition. Queue
removal releases the queue lock before taking the pipeline monitor, avoiding a
reversed lock order.

JavaFX polls ready output and copies it into an independent `WritableImage` before
closing the packet. It does not decode, apply effects, access the sound device or
wait for workers to terminate. The reusable pixel conversion array is copied into
the image, so later reuse cannot change a displayed frame.

A seek cancels the old generation immediately. Only the current session is polled,
and the lifecycle executor waits for all old owners to stop before reusing processor
instances. A timeout does not allow reuse. Interrupted or failed stages close packets
they still own; queued packets are released after workers terminate. The decoder
and audio worker close their own native resources.

Audio and video share a media clock. Pause freezes that clock and sound output.
Muted audio is still drained so it cannot block video; muted startup waits for the
first processed image before starting video deadlines. End-of-file completion waits
for the remaining video, the final frame's duration and audio-device drain.

## Tests and performance

The test suite covers CLI parsing and exact help, effect order and repetition,
packet independence, FIFO handoffs, worker failure/cancellation, seeking, pause,
mute, EOF and cleanup. Audio tests use a controlled clock and fake devices. The
suite contains 98 unit/processing cases and one GUI integration case; all 99 passed
in the local display-equipped run.

`mvn verify` runs [VideoPlaybackComparisonIT](src/test/java/comp3011/VideoPlaybackComparisonIT.java)
against the current player and the saved Part 1 single-thread model from commit
`263f23b`. Both use the same effects and view. Each run starts in a fresh JVM so
effect instance counters start identically. The baseline's scheduling is retained;
its isolation changes are listed in [BASELINE.md](src/test/java/comp3011/baseline/BASELINE.md).

The default GUI comparison uses generated silent 1920x1080 video at 24 fps, with
1, 11, 21 and 41 effects. Each path warms up for 24 frames, then measures 48 frame
intervals. It posts resize and GUI heartbeat requests every 100 ms, checks every
expected video timestamp, and compares three full-image CRC samples outside the
timed interval. Reports include frame gaps, GUI queue delays, resize counts, fps
and raw timings in `target/gui-playback-comparison.json`.

A local run on Java 25.0.4, macOS aarch64, with ten reported CPUs gave:

| Effects | Single-thread fps | Worker fps |
| --- | ---: | ---: |
| 1 | 24.000 | 24.008 |
| 11 | 23.916 | 24.000 |
| 21 | 18.350 | 24.000 |
| 41 | 9.931 | 24.001 |

At 41 effects, the 95th-percentile GUI queue delay was 101.1 ms for the baseline
and 2.1 ms for the worker player during resizing. These are single-pair measurements;
repeat on the same machine for a longer comparison:

```sh
mvn -DguiComparison.frames=96 -DguiComparison.rounds=3 verify
```

The GUI test measures callbacks and event handling while the real view renders;
it does not independently capture the physical display or assess audible sync.
GUI tests explicitly skip without a display. A passing test checks correctness and
cleanup rather than requiring a fixed speedup on every machine.

[VideoPipelineComparisonTest](src/test/java/comp3011/VideoPipelineComparisonTest.java)
provides a separate headless decode/effect comparison, checking all visible pixel
bytes and metadata against sequential processing. Its report is
`target/performance-comparison.json`. To run it alone:

```sh
mvn -Dtest=VideoPipelineComparisonTest -DskipITs verify
```

The reported TITAN Part 2 run measured 17.635 fps for the player versus 6.808 fps
for the reference at 41 effects, about 2.59 times the reference speed. That load had
no screen-sampler misses and all three sampled frame comparisons matched. Both
players were below real time at this load. Runtime depends on the machine and media.

Original starter credits are retained in the source headers. Project modifications
are by Rafid — a1933540.
