// Checks effect order, queue limits and cleanup when a stage fails.

// OpenAI Codex assisted with testing this project.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_BGR24;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntUnaryOperator;

import org.bytedeco.javacv.Frame;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class FramePipelineTest {

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 41})
    void boundedWorkersKeepEveryEffectInOrderWithOneOwnerPerInstance(int effectCount)
            throws Exception {
        class OrderedEffect extends FrameProcessor {
            final int index;
            Thread owner;
            int frames;

            OrderedEffect(int index) { this.index = index; }

            @Override
            public void initialise(InfoVideo info) {
                assertNull(owner);
                owner = Thread.currentThread();
            }

            @Override
            public void process(Frame frame, InfoFrame info) {
                assertSame(owner, Thread.currentThread());
                assertEquals(++frames, info.frameNumber());
                ByteBuffer pixels = (ByteBuffer) frame.image[0];
                for (int channel = 0; channel < 3; channel++) {
                    pixels.put(channel, (byte) (Byte.toUnsignedInt(pixels.get(channel)) * 3 + index));
                }
            }
        }
        List<OrderedEffect> effects = new ArrayList<>();
        for (int index = 0; index < effectCount; index++) effects.add(new OrderedEffect(index));
        FramePipeline pipeline = new FramePipeline(new ArrayList<FrameProcessor>(effects), videoInfo(), 1);
        try {
            pipeline.start();
            for (int number = 1; number <= 10; number++) {
                send(pipeline, packet(number, number));
                try (FramePacket result = receive(pipeline)) {
                    int expected = number;
                    for (int index = 0; index < effectCount; index++) expected = (expected * 3 + index) & 255;
                    ByteBuffer pixels = (ByteBuffer) result.frame().image[0];
                    for (int channel = 0; channel < 3; channel++) {
                        assertEquals(expected, Byte.toUnsignedInt(pixels.get(channel)));
                    }
                    assertEquals(new InfoFrame(number, number * 41_667L), result.info());
                    assertEquals(7, result.generation());
                }
            }
        } finally {
            stop(pipeline);
        }
        assertNull(pipeline.failure());
        assertTrue(effects.stream().map(effect -> effect.owner).distinct().count()
                <= Math.max(1, Runtime.getRuntime().availableProcessors() - 2));
        for (OrderedEffect effect : effects) assertEquals(10, effect.frames);
    }

    @Test
    void inputConsumptionWakesProducerBeforeTheOutputIsPolled() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch producerDone = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        FrameProcessor gated = new FrameProcessor() {
            @Override
            public void process(Frame frame, InfoFrame info) throws Exception {
                if (info.frameNumber() == 1) {
                    entered.countDown();
                    assertTrue(release.await(5, SECONDS), "First frame was not released");
                }
            }
        };
        FramePipeline pipeline = new FramePipeline(List.of(gated), videoInfo(), 1);
        FramePacket first = packet(10, 1);
        FramePacket second = packet(20, 2);
        FramePacket third = packet(30, 3);
        Thread producer = new Thread(() -> {
            try {
                pipeline.put(third);
            } catch (Throwable e) {
                failure.set(e);
            } finally {
                producerDone.countDown();
            }
        }, "waiting-pipeline-producer");
        try {
            pipeline.start();
            send(pipeline, first);
            assertTrue(entered.await(5, SECONDS));
            send(pipeline, second);
            producer.start();
            long deadline = System.nanoTime() + SECONDS.toNanos(5);
            while (producer.getState() != Thread.State.WAITING
                    && producer.getState() != Thread.State.TIMED_WAITING) {
                assertTrue(System.nanoTime() < deadline, "Producer did not wait on full input");
                Thread.sleep(1);
            }
            release.countDown();
            // No output poll occurs: only the first stage can signal the free input slot.
            assertTrue(producerDone.await(5, SECONDS), "Input consumption did not wake its producer");
            assertNull(failure.get());
            assertNull(pipeline.failure());
        } finally {
            release.countDown();
            pipeline.requestStop();
            producer.interrupt();
            producer.join(5_000);
            assertFalse(producer.isAlive());
            assertTrue(pipeline.awaitStopped(5, SECONDS));
            first.close();
            second.close();
            third.close();
        }
    }

    @Test
    void interruptedProducerKeepsItsPacketEvenWhenSpaceIsAvailable() throws Exception {
        FramePipeline pipeline = new FramePipeline(List.of(), videoInfo(), 1);
        FramePacket packet = packet(10, 1);

        try {
            pipeline.start();
            Thread.currentThread().interrupt();
            assertThrows(InterruptedException.class, () -> pipeline.put(packet));
            assertFalse(Thread.currentThread().isInterrupted());
            assertNull(pipeline.poll());
            assertNotNull(packet.frame());
        } finally {
            Thread.interrupted();
            stop(pipeline);
            packet.close();
        }
    }

    private enum WaitingAction { MAKE_SPACE, INTERRUPT, STOP }

    @ParameterizedTest
    @EnumSource(WaitingAction.class)
    void fullQueueKeepsThePacketWithTheProducerUntilAccepted(WaitingAction action)
            throws Exception {
        FramePipeline pipeline = new FramePipeline(List.of(), videoInfo(), 1);
        FramePacket first = packet(10, 1);
        FramePacket second = packet(20, 2);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread producer = new Thread(() -> {
            try {
                pipeline.put(second);
            } catch (Throwable e) {
                failure.set(e);
            } finally {
                finished.countDown();
            }
        }, "test-frame-producer");

        try {
            pipeline.start();
            pipeline.put(first);
            producer.start();
            awaitWaiting(producer);
            assertEquals(1, finished.getCount());

            switch (action) {
            case MAKE_SPACE -> {
                try (FramePacket result = pipeline.poll()) {
                    assertSame(first, result);
                }
            }
            case INTERRUPT -> producer.interrupt();
            case STOP -> pipeline.requestStop();
            }

            assertTrue(finished.await(5, SECONDS), "Producer did not finish");
            if (action == WaitingAction.MAKE_SPACE) {
                assertNull(failure.get());
                try (FramePacket result = pipeline.poll()) {
                    assertSame(second, result);
                }
                assertThrows(IllegalStateException.class, second::frame);
            } else {
                if (action == WaitingAction.INTERRUPT) {
                    assertInstanceOf(InterruptedException.class, failure.get());
                } else {
                    assertInstanceOf(IllegalStateException.class, failure.get());
                }
                assertEquals(20, Byte.toUnsignedInt(
                        ((ByteBuffer) second.frame().image[0]).get(0)));
                if (action == WaitingAction.INTERRUPT) {
                    try (FramePacket result = pipeline.poll()) {
                        assertSame(first, result);
                    }
                }
            }
        } finally {
            producer.interrupt();
            producer.join(5_000);
            assertFalse(producer.isAlive(), "Producer is still using its packet");
            stop(pipeline);
            first.close();
            second.close();
        }
    }

    private static void awaitWaiting(Thread producer) throws InterruptedException {
        long deadline = System.nanoTime() + SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            Thread.State state = producer.getState();
            if (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING) {
                return;
            }
            assertTrue(producer.isAlive(), "Producer ended instead of waiting for space");
            Thread.sleep(1);
        }
        fail("Producer did not wait for the full queue");
    }

    @Test
    void appliesStagesInOrderAndPreservesFrameOrderAndMetadata() throws Exception {
        FramePipeline pipeline = new FramePipeline(
                List.of(pixelEffect(value -> value + 1),
                        pixelEffect(value -> value * 2)),
                videoInfo(), 1);

        try {
            pipeline.start();

            for (int number = 1; number <= 3; number++) {
                send(pipeline, packet(number * 10, number));
            }

            for (int number = 1; number <= 3; number++) {
                try (FramePacket result = receive(pipeline)) {
                    ByteBuffer pixels = (ByteBuffer) result.frame().image[0];

                    // Adding then doubling differs from doubling then adding.
                    for (int channel = 0; channel < 3; channel++) {
                        assertEquals((number * 10 + 1) * 2,
                                Byte.toUnsignedInt(pixels.get(channel)));
                    }

                    assertEquals(new InfoFrame(number, number * 41_667L),
                            result.info());
                    assertEquals(7L, result.generation());
                }
            }

            assertNull(pipeline.poll());
        } finally {
            stop(pipeline);
        }

        assertNull(pipeline.failure());
    }

    @Test
    void passesThroughWithoutEffectsAndRetainsOwnershipOnRejection() throws Exception {
        FramePipeline pipeline = new FramePipeline(List.of(), videoInfo(), 1);
        FramePacket first = packet(10, 1);
        FramePacket second = packet(20, 2);
        boolean firstTransferred = false;
        boolean secondTransferred = false;

        try {
            pipeline.start();
            firstTransferred = pipeline.offer(first);
            assertTrue(firstTransferred);

            assertFalse(pipeline.offer(second));
            assertEquals(20, Byte.toUnsignedInt(
                    ((ByteBuffer) second.frame().image[0]).get(0)));

            try (FramePacket result = pipeline.poll()) {
                assertSame(first, result);
                assertEquals(10, Byte.toUnsignedInt(
                        ((ByteBuffer) result.frame().image[0]).get(0)));
                assertEquals(new InfoFrame(1, 41_667L), result.info());
                assertEquals(7L, result.generation());
            }

            assertNull(pipeline.poll());
            secondTransferred = pipeline.offer(second);
            assertTrue(secondTransferred);
        } finally {
            try {
                stop(pipeline);
            } finally {
                if (!firstTransferred) {
                    first.close();
                }
                if (!secondTransferred) {
                    second.close();
                }
            }
        }

        // The second packet was left queued for shutdown to release.
        assertThrows(IllegalStateException.class, second::frame);
        assertNull(pipeline.failure());
    }

    @Test
    void processorFailureStopsTheChainAndReleasesOutstandingFrames() throws Exception {
        CountDownLatch failureEntered = new CountDownLatch(1);
        CountDownLatch allowFailure = new CountDownLatch(1);
        RuntimeException expectedFailure = new RuntimeException("Effect failed");

        FrameProcessor upstream = pixelEffect(value -> value);
        FrameProcessor failing = new FrameProcessor() {
            @Override
            public void process(Frame frame, InfoFrame info) throws Exception {
                failureEntered.countDown();
                if (!allowFailure.await(5, SECONDS)) {
                    throw new IllegalStateException("Failure gate was not released");
                }
                throw expectedFailure;
            }
        };

        FramePipeline pipeline = new FramePipeline(
                List.of(upstream, failing, pixelEffect(value -> value)),
                videoInfo(), 1);
        List<FramePacket> packets = new ArrayList<>();

        try {
            pipeline.start();
            FramePacket first = packet(10, 1);
            packets.add(first);
            send(pipeline, first);
            assertTrue(failureEntered.await(5, SECONDS),
                    "Middle stage did not receive the first frame");

            FramePacket second = packet(20, 2);
            packets.add(second);
            send(pipeline, second);

            // At least one frame is queued while the first is held by the failing effect.
            allowFailure.countDown();

            long deadline = System.nanoTime() + SECONDS.toNanos(5);
            while (pipeline.failure() == null && System.nanoTime() < deadline) {
                Thread.sleep(1);
            }

            assertSame(expectedFailure, pipeline.failure());
            // No explicit stop request here: the failure must stop all workers.
            assertTrue(pipeline.awaitStopped(5, SECONDS),
                    "Workers did not stop after the processor failed");

            IllegalStateException rejected = assertThrows(
                    IllegalStateException.class, pipeline::poll);
            assertSame(expectedFailure, rejected.getCause());

            for (FramePacket packet : packets) {
                assertThrows(IllegalStateException.class, packet::frame);
            }
        } finally {
            allowFailure.countDown();
            stop(pipeline);
        }
    }

    private static FrameProcessor pixelEffect(IntUnaryOperator effect) {
        return new FrameProcessor() {
            @Override
            public void process(Frame frame, InfoFrame info) {
                ByteBuffer pixels = (ByteBuffer) frame.image[0];
                for (int channel = 0; channel < 3; channel++) {
                    int value = Byte.toUnsignedInt(pixels.get(channel));
                    pixels.put(channel, (byte) effect.applyAsInt(value));
                }
            }
        };
    }

    private static FramePacket packet(int value, int number) {
        try (Frame source = new Frame(1, 1, Frame.DEPTH_UBYTE, 3)) {
            ByteBuffer pixels = (ByteBuffer) source.image[0];
            for (int channel = 0; channel < 3; channel++) {
                pixels.put(channel, (byte) value);
            }
            return FramePacket.copyOf(source,
                    new InfoFrame(number, number * 41_667L), 7);
        }
    }

    private static InfoVideo videoInfo() {
        try (Frame source = new Frame(1, 1, Frame.DEPTH_UBYTE, 3)) {
            return new InfoVideo("test", 4, 1, 1, Frame.DEPTH_UBYTE, 3,
                    source.imageStride, 24.0, 24, 41_667, AV_PIX_FMT_BGR24);
        }
    }

    private static void send(FramePipeline pipeline, FramePacket packet)
            throws InterruptedException {
        boolean transferred = false;
        long deadline = System.nanoTime() + SECONDS.toNanos(5);

        try {
            do {
                transferred = pipeline.offer(packet);
                if (transferred) {
                    return;
                }
                Thread.sleep(1);
            } while (System.nanoTime() < deadline);

            fail("Pipeline did not accept the frame");
        } finally {
            if (!transferred) {
                packet.close();
            }
        }
    }

    private static FramePacket receive(FramePipeline pipeline)
            throws InterruptedException {
        long deadline = System.nanoTime() + SECONDS.toNanos(5);

        do {
            FramePacket result = pipeline.poll();
            if (result != null) {
                return result;
            }
            Thread.sleep(1);
        } while (System.nanoTime() < deadline);

        return fail("Pipeline did not produce a frame");
    }

    private static void stop(FramePipeline pipeline) throws InterruptedException {
        pipeline.requestStop();
        assertTrue(pipeline.awaitStopped(5, SECONDS), "Pipeline workers did not stop");
    }
}
