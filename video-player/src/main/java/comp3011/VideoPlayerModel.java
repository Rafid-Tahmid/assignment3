// Handles playback controls, manages sessions and presents frames on JavaFX.

/*
 * Starter code supplied for Adelaide University COMP3011 Assignment 2.
 * Students are free to modify this file for assessment purposes.
 * 
 * Authors:
 *   1. Simon Ratcliffe, in collaboration with GPT-5.6 Terra
 *   2. Rafid — a1933540
 *
 * Copyright 2026 Simon Ratcliffe
 *
 * Modified by Rafid: coordinate worker playback and clock-paced JavaFX presentation.
 */
package comp3011;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.Frame;

import javafx.animation.AnimationTimer;
import javafx.scene.image.Image;
import javafx.scene.image.PixelBuffer;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import java.util.concurrent.Future;

/**
 * JavaFX control and presentation for the worker pipeline.
 *
 * <p>
 * Public controls and callbacks belong to JavaFX. Decoding, effect processing
 * and device output belong to PlaybackSession's workers. A single lifecycle
 * executor waits for old owners before starting another generation with the
 * same processor instances; it never joins on JavaFX. Only the current session
 * is polled, so retired generations cannot publish images into the view.
 * </p>
 */

public class VideoPlayerModel {
	private static final long NO_SEEK_REQUEST = -1;
	private static final long FIVE_SECONDS_US = 5_000_000L;
	private static final long SUBTITLE_CHUNK_US = 10_000_000L;
	private static final long SUBTITLE_PREFETCH_US = 4_000_000L;
	private static final long SUBTITLE_RETRY_DELAY_NANOS = TimeUnit.SECONDS.toNanos(2);
	private final FrameSubtitler subtitleRenderer = new FrameSubtitler();

	private List<EffectOption> effectOptions = List.of();
	private List<FrameProcessor> frameProcessors = List.of();
	private final SubtitleTimeline subtitleTimeline = new SubtitleTimeline();
	private final BiConsumer<Integer, Integer> videoSizeChangedHandler;
	private final Consumer<Image> frameReadyHandler;
	private final Consumer<String> statusChangedHandler;
	private final BiConsumer<Boolean, Boolean> playbackStateChangedHandler;
	private final Consumer<Boolean> audioOutputStateChangedHandler;
	private final ExecutorService lifecycle = Executors.newSingleThreadExecutor();
	private final AnimationTimer playbackTimer = new AnimationTimer() {
		@Override
		public void handle(long now) {
			pumpPlayback();
		}
	};

	private File videoFile;
	private PlaybackSession session;
	private long generation;
	private boolean playbackOpen;
	private boolean pauseRequested;
	private boolean audioOutputEnabled;
	private boolean sizeNotified;
	private boolean closed;
	private long currentTimestampUs;
	private long videoDurationUs = NO_SEEK_REQUEST;
	private int videoFrameDurationUs;
	private long logicalPlaybackBaseUs;
	private Long firstVideoTimestampUs;
	private long relativeSeekBaseUs = NO_SEEK_REQUEST;
	private PixelBuffer<IntBuffer> presentationBuffer;
	private WritableImage presentationImage;
	private Frame subtitleFrame;
	// JavaFX owns the last displayed frame so it can redraw it while paused.
	private FramePacket presentedFrame;
	private long presentedTimestampUs;
	private final SubtitleWorker subtitleWorker = new SubtitleWorker();
	private boolean subtitlesEnabled;
	private Future<List<SubtitleCue>> subtitleTask;
	private long requestedSubtitleChunkUs = NO_SEEK_REQUEST;
	private long subtitleRetryAfterNanos = System.nanoTime();

	public VideoPlayerModel(boolean audioEnabled, List<EffectOption> effectOptions,
			BiConsumer<Integer, Integer> videoSizeChangedHandler, Consumer<Image> frameReadyHandler,
			Consumer<String> statusChangedHandler, BiConsumer<Boolean, Boolean> playbackStateChangedHandler,
			Consumer<Boolean> audioOutputStateChangedHandler) {
		audioOutputEnabled = audioEnabled;
		this.videoSizeChangedHandler = videoSizeChangedHandler;
		this.frameReadyHandler = frameReadyHandler;
		this.statusChangedHandler = statusChangedHandler;
		this.playbackStateChangedHandler = playbackStateChangedHandler;
		this.audioOutputStateChangedHandler = audioOutputStateChangedHandler;
		setEffectOptions(effectOptions);
	}

	public void setEffectOptions(List<EffectOption> options) {
		if (closed || effectOptions.equals(options)) {
			return;
		}
		List<EffectOption> selected = List.copyOf(options);
		// Each session receives its own selection. Normal seeks reuse these instances.
		frameProcessors = selected.stream().map(EffectOption::createProcessor).toList();
		effectOptions = selected;
		if (playbackOpen) {
			long positionUs = firstVideoTimestampUs == null ? currentTimestampUs : presentedTimestampUs;
			seekTo(positionUs);
		}
	}

	public void play(File file) {
		if (closed) {
			return;
		}
		cancelSubtitleRequest();
		releasePresentedFrame();
		videoFile = file;
		subtitleTimeline.clear();
		videoDurationUs = NO_SEEK_REQUEST;
		videoFrameDurationUs = 0;
		// Seeking the same file must preserve the user's window size and position.
		sizeNotified = false;
		startPlayback(0, false, 0);
	}

	public void startOver() {
		if (videoFile != null && !closed) {
			seekTo(0);
		}
	}

	public void backFiveSeconds() {
		seekRelative(-FIVE_SECONDS_US);
	}

	public void forwardFiveSeconds() {
		seekRelative(FIVE_SECONDS_US);
	}

	public void togglePause() {
		if (closed) {
			return;
		}
		if (!playbackOpen) {
			if (videoFile != null) {
				startPlayback(displayableSeekTimestamp(currentTimestampUs), false, currentTimestampUs);
			}
			return;
		}
		pauseRequested = !pauseRequested;
		relativeSeekBaseUs = NO_SEEK_REQUEST;
		session.setPaused(pauseRequested);
		notifyPlaybackStateChanged();
	}

	public void toggleAudioOutput() {
		audioOutputEnabled = !audioOutputEnabled;
		if (session != null) {
			session.setEnabled(audioOutputEnabled);
		}
		audioOutputStateChangedHandler.accept(audioOutputEnabled);
	}

	public boolean isAudioOutputEnabled() {
		return audioOutputEnabled;
	}

	public boolean isSubtitlesEnabled() {
		return subtitlesEnabled;
	}

	public void setSubtitlesEnabled(boolean enabled) {
		if (subtitlesEnabled == enabled) {
			return;
		}
		subtitlesEnabled = enabled;
		renderPresentedFrame();
	}

	public void stopPlayback() {
		retireSession();
		currentTimestampUs = 0;
		relativeSeekBaseUs = NO_SEEK_REQUEST;
		pauseRequested = false;
		statusChangedHandler.accept("Stopped");
		frameReadyHandler.accept(null);
		notifyPlaybackStateChanged();
	}

	public void shutdown() { // closes the subtitle worker when exiting the player.
		if (!closed) {
			closed = true;
			retireSession();
			subtitleWorker.close();
			// Let queued cleanup finish; native owners must close their own resources.
			lifecycle.shutdown();
		}
	}

	private void seekRelative(long offsetUs) {
		if (videoFile == null || closed) {
			return;
		}
		long base = relativeSeekBaseUs != NO_SEEK_REQUEST ? relativeSeekBaseUs : currentTimestampUs;
		seekTo(base + offsetUs);
	}

	private void seekTo(long timestampUs) {
		long logicalTimestampUs = clampSeekTimestamp(timestampUs);
		long targetChunkUs = (logicalTimestampUs / SUBTITLE_CHUNK_US) * SUBTITLE_CHUNK_US;
		if (targetChunkUs != requestedSubtitleChunkUs && !subtitleTimeline.hasChunk(targetChunkUs)
				&& (subtitleTask == null || subtitleTask.state() != Future.State.SUCCESS)) {
			// Give an uncached seek target priority over an obsolete request or retry
			// delay.
			cancelSubtitleRequest();
		}
		startPlayback(displayableSeekTimestamp(logicalTimestampUs), pauseRequested, logicalTimestampUs);
	}

	private void startPlayback(long startTimestampUs, boolean initiallyPaused, long logicalTimestampUs) {
		PlaybackSession previous = detachSession();
		pauseRequested = initiallyPaused;
		currentTimestampUs = logicalTimestampUs;
		logicalPlaybackBaseUs = logicalTimestampUs;
		relativeSeekBaseUs = logicalTimestampUs;
		firstVideoTimestampUs = null;
		PlaybackSession next = new PlaybackSession(videoFile, frameProcessors, ++generation, startTimestampUs,
				audioOutputEnabled, initiallyPaused);
		session = next;
		playbackOpen = true;
		statusChangedHandler.accept(videoFile.getName());
		lifecycle.execute(() -> replaceSession(previous, next));
		playbackTimer.start();
		notifyPlaybackStateChanged();
	}

	private void pumpPlayback() {
		PlaybackSession active = session;
		if (!playbackOpen || active == null) {
			return;
		}
		try {
			Throwable failure = active.failure();
			if (failure != null) {
				handlePlaybackError(failure);
				return;
			}
			FrameDecoder.MediaInfo media = active.mediaInfo();
			if (media != null) {
				videoDurationUs = media.durationUs();
				if (subtitlesEnabled && media.hasAudio()) {
					updateSubtitleChunks();
				}

			}
			InfoVideo video = active.videoInfo();
			if (video != null && !sizeNotified) {
				videoFrameDurationUs = video.frameDurationUs();
				sizeNotified = true;
				videoSizeChangedHandler.accept(video.imageWidth(), video.imageHeight());
			}
			FramePacket frame = active.pollFrame();
			if (frame != null) {
				FramePacket previous = presentedFrame;
				presentedFrame = frame;
				if (previous != null) {
					previous.close();
				}
				displayFrame(active, frame, video);
			}
			if (active.isFinished()) {
				finishPlayback();
			}
		} catch (Exception e) {
			Throwable failure = active.failure();
			handlePlaybackError(failure == null ? e : failure);
		}
	}

	private void updateSubtitleChunks() {
		if (subtitleTask != null) {
			if (!subtitleTask.isDone()) {
				return;
			}

			if (subtitleTask.state() == Future.State.SUCCESS) {
				List<SubtitleCue> cues = subtitleTask.resultNow();
				subtitleTimeline.storeChunk(requestedSubtitleChunkUs, cues);
				if (pauseRequested) {
					renderPresentedFrame();
				}
				PlaybackDiagnostics.log("Loaded %d subtitle cues for %ds%n", cues.size(),
						requestedSubtitleChunkUs / 1_000_000L);
			} else if (subtitleTask.state() == Future.State.FAILED) {
				System.err.printf("Subtitle chunk %ds failed: %s%n", requestedSubtitleChunkUs / 1_000_000L,
						subtitleTask.exceptionNow().getClass().getSimpleName());
				subtitleRetryAfterNanos = System.nanoTime() + SUBTITLE_RETRY_DELAY_NANOS;
			}

			subtitleTask = null;
		}
		// This makes the subtitle worker request chunks using that same timestamp.
		// Before a new frame arrives, it can still use the requested seek position to
		// start fetching.
		long subtitleTimeUs = firstVideoTimestampUs == null ? currentTimestampUs : presentedTimestampUs;
		long chunkStartUs = (subtitleTimeUs / SUBTITLE_CHUNK_US) * SUBTITLE_CHUNK_US;
		long nextChunkStartUs = chunkStartUs + SUBTITLE_CHUNK_US;
		if (!pauseRequested && subtitleTimeline.hasChunk(chunkStartUs)
				&& nextChunkStartUs - subtitleTimeUs <= SUBTITLE_PREFETCH_US) {
			chunkStartUs = nextChunkStartUs;
		}

		if (subtitleTimeline.hasChunk(chunkStartUs) || System.nanoTime() - subtitleRetryAfterNanos < 0
				|| (videoDurationUs != NO_SEEK_REQUEST && chunkStartUs >= videoDurationUs)) {
			return;
		}

		PlaybackDiagnostics.log("Requesting subtitle chunk %ds at playback %.2fs%n", chunkStartUs / 1_000_000L,
				currentTimestampUs / 1_000_000.0);
		subtitleTask = subtitleWorker.request(videoFile.toPath(), chunkStartUs, SUBTITLE_CHUNK_US);

		requestedSubtitleChunkUs = chunkStartUs;
	}

	private void cancelSubtitleRequest() {
		if (subtitleTask != null) {
			subtitleTask.cancel(true);
			subtitleTask = null;
		}
		requestedSubtitleChunkUs = NO_SEEK_REQUEST;
		subtitleRetryAfterNanos = System.nanoTime();
	}

	private void displayFrame(PlaybackSession active, FramePacket frame, InfoVideo video) {
		if (firstVideoTimestampUs == null) {
			firstVideoTimestampUs = frame.info().timestampUs();
		}

		currentTimestampUs = clampSeekTimestamp(
				logicalPlaybackBaseUs + Math.max(0, frame.info().timestampUs() - firstVideoTimestampUs));

		// Preserve the exact requested base after a paused seek, including at EOF.
		if (!pauseRequested) {
			relativeSeekBaseUs = NO_SEEK_REQUEST;
		}
		if (PlaybackDiagnostics.ENABLED && video != null && video.intFrameRate() > 0
				&& frame.info().frameNumber() % video.intFrameRate() == 0) {
			long headroomUs = active.displayedHeadroomUs();
			PlaybackDiagnostics.log("Frame headroom is %s%5dus\u001B[0m out of %dus spare.%n",
					headroomUs < 0 ? "\u001B[31m" : "\u001B[32m", headroomUs, video.frameDurationUs());
		}
		// This makes the caption follow the actual frame on screen.
		presentedTimestampUs = clampSeekTimestamp(frame.info().timestampUs());
		renderPresentedFrame();
	}

	private void renderPresentedFrame() {
		if (presentedFrame == null) {
			return;
		}

		Frame frame = presentedFrame.frame();
		String text = subtitlesEnabled ? subtitleTimeline.textAt(presentedTimestampUs) : "";
		if (!text.isBlank()) {
			// Keep the original pixels available for a subtitle toggle while paused.
			frame = copyForSubtitles(frame);
			subtitleRenderer.setText(text);
			subtitleRenderer.process(frame, presentedFrame.info());
		}
		publishFrame(frame);
	}

	private Frame copyForSubtitles(Frame source) {
		if (subtitleFrame == null || subtitleFrame.imageWidth != source.imageWidth
				|| subtitleFrame.imageHeight != source.imageHeight || subtitleFrame.imageStride != source.imageStride
				|| subtitleFrame.imageChannels != source.imageChannels || subtitleFrame.imageDepth != source.imageDepth) {
			releaseSubtitleFrame();
			subtitleFrame = new Frame(source.imageWidth, source.imageHeight, source.imageDepth,
					source.imageChannels, source.imageStride);
		}
		ByteBuffer sourcePixels = ((ByteBuffer) source.image[0]).duplicate().clear();
		ByteBuffer targetPixels = (ByteBuffer) subtitleFrame.image[0];
		targetPixels.put(0, sourcePixels, 0, Math.min(sourcePixels.capacity(), targetPixels.capacity()));
		return subtitleFrame;
	}

	private void publishFrame(Frame frame) {
		if (presentationBuffer == null || presentationBuffer.getWidth() != frame.imageWidth
				|| presentationBuffer.getHeight() != frame.imageHeight) {
			IntBuffer pixels = IntBuffer.allocate(Math.multiplyExact(frame.imageWidth, frame.imageHeight));
			presentationBuffer = new PixelBuffer<>(frame.imageWidth, frame.imageHeight, pixels,
					PixelFormat.getIntArgbPreInstance());
			presentationImage = new WritableImage(presentationBuffer);
		}
		presentationBuffer.updateBuffer(buffer -> {
			writeArgb(frame, buffer.getBuffer().array());
			return null;
		});
		frameReadyHandler.accept(presentationImage);
	}

	private void releaseSubtitleFrame() {
		if (subtitleFrame != null) {
			subtitleFrame.close();
			subtitleFrame = null;
		}
	}

	private void releasePresentedFrame() {
		if (presentedFrame != null) {
			presentedFrame.close();
			presentedFrame = null;
		}
	}

	static Image copyImage(FramePacket packet) {
		return copyImage(packet, new int[Math.multiplyExact(packet.frame().imageWidth, packet.frame().imageHeight)]);
	}

	// PixelWriter copies the converted pixels into an independent snapshot.
	static Image copyImage(FramePacket packet, int[] argb) {
		Frame frame = packet.frame();
		writeArgb(frame, argb);
		WritableImage image = new WritableImage(frame.imageWidth, frame.imageHeight);
		image.getPixelWriter().setPixels(0, 0, frame.imageWidth, frame.imageHeight, PixelFormat.getIntArgbPreInstance(),
				argb, 0, frame.imageWidth);
		return image;
	}

	private static void writeArgb(Frame frame, int[] argb) {
		ByteBuffer pixels = ((ByteBuffer) frame.image[0]).duplicate();
		pixels.clear();
		int destination = 0;
		for (int row = 0; row < frame.imageHeight; row++) {
			int index = row * frame.imageStride;
			for (int x = 0; x < frame.imageWidth; x++) {
				int blue = pixels.get(index++) & 255;
				int green = pixels.get(index++) & 255;
				int red = pixels.get(index++) & 255;
				argb[destination++] = 0xff000000 | (red << 16) | (green << 8) | blue;
			}
		}
	}

	private void finishPlayback() {
		long end = videoDurationUs != NO_SEEK_REQUEST ? videoDurationUs : currentTimestampUs;
		retireSession();
		pauseRequested = true;
		currentTimestampUs = end;
		relativeSeekBaseUs = end;
		statusChangedHandler.accept("Playback finished");
		notifyPlaybackStateChanged();
	}

	private void handlePlaybackError(Throwable failure) {
		failure.printStackTrace();
		retireSession();
		pauseRequested = false;
		statusChangedHandler.accept("Error: " + failure.getMessage());
		notifyPlaybackStateChanged();
	}

	private PlaybackSession detachSession() {
		playbackTimer.stop();
		playbackOpen = false;
		PlaybackSession previous = session;
		session = null;
		if (previous != null) {
			previous.requestStop();
		}
		return previous;
	}

	private void retireSession() { // cancels any pending subtitle request when playback stops, finishes, or fails.
		cancelSubtitleRequest();
		releasePresentedFrame();
		releaseSubtitleFrame();
		PlaybackSession previous = detachSession();
		if (previous != null) {
			lifecycle.execute(() -> awaitRetired(previous));
		}
	}

	static void replaceSession(PlaybackSession previous, PlaybackSession next) {
		try {
			awaitRetired(previous);
			// Native extraction must finish off JavaFX and outside cancellable decoder
			// tasks.
			FFmpegFrameGrabber.tryLoad();
			PlaybackDiagnostics.configureFFmpeg();
			// A rapid seek/stop may already have cancelled this queued generation.
			next.start();
		} catch (Exception | Error e) {
			next.failStartup(e);
		}
	}

	private static void awaitRetired(PlaybackSession previous) {
		if (previous == null) {
			return;
		}
		boolean interrupted = false;
		try {
			while (true) {
				try {
					if (previous.awaitStopped(250, TimeUnit.MILLISECONDS)) {
						return;
					}
				} catch (InterruptedException e) {
					interrupted = true;
				}
			}
		} finally {
			if (interrupted) {
				Thread.currentThread().interrupt();
			}
		}
	}

	private long clampSeekTimestamp(long timestampUs) {
		long clamped = Math.max(0, timestampUs);
		return videoDurationUs == NO_SEEK_REQUEST ? clamped : Math.min(clamped, videoDurationUs);
	}

	private long displayableSeekTimestamp(long logicalTimestampUs) {
		if (videoDurationUs == NO_SEEK_REQUEST || logicalTimestampUs < videoDurationUs) {
			return logicalTimestampUs;
		}
		return Math.max(0, videoDurationUs - Math.max(1, videoFrameDurationUs));
	}

	private void notifyPlaybackStateChanged() {
		playbackStateChangedHandler.accept(playbackOpen, pauseRequested);
	}
}
