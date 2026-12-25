// Cuts the requested stretch of video audio into a WAV for subtitles.

//Extracts a selected section of media audio and saves it as WAV
package comp3011;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.FrameGrabber;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

public final class AudioChunkExtractor {
	private static final int SAMPLE_RATE = 16_000;
	private static final long MAX_DURATION_US = 10_000_000L;

	public AudioChunk extract(Path mediaFile, long startUs, long durationUs) throws Exception {

		if (!Files.isRegularFile(mediaFile)) {
			throw new IOException("Media file does not exist: " + mediaFile);
		}

		if (startUs < 0 || durationUs <= 0 || durationUs > MAX_DURATION_US) {
			throw new IllegalArgumentException(
					"Start must be non-negative; duration must be positive and at most ten seconds");
		}

		long endUs = Math.addExact(startUs, durationUs);
		int targetFrames = (int) (durationUs * SAMPLE_RATE / 1_000_000L);

		if (targetFrames == 0) {
			throw new IllegalArgumentException("Chunk is shorter than one audio sample");
		}

		byte[] pcm = new byte[targetFrames * Short.BYTES];
		int writtenFrames = 0;

		try (FFmpegFrameGrabber grabber = new FFmpegFrameGrabber(mediaFile.toFile())) {

			grabber.setSampleMode(FrameGrabber.SampleMode.SHORT);
			grabber.setSampleRate(SAMPLE_RATE);
			grabber.setAudioChannels(1);
			long openStartedAt = System.nanoTime();
			PlaybackDiagnostics.log("Subtitle chunk %d us: opening audio input%n", startUs);
			grabber.start();
			PlaybackDiagnostics.log("Subtitle chunk %d us: opened audio input in %d ms%n", startUs,
					TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - openStartedAt));

			if (!grabber.hasAudio()) {
				throw new IOException("Media file has no audio stream");
			}

			if (startUs > 0) {
				long seekStartedAt = System.nanoTime();
				PlaybackDiagnostics.log("Subtitle chunk %d us: starting FFmpeg audio seek%n", startUs);
				grabber.setAudioTimestamp(startUs);
				PlaybackDiagnostics.log("Subtitle chunk %d us: FFmpeg audio seek finished in %d ms%n", startUs,
						TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - seekStartedAt));
			}

			while (true) {
				if (Thread.currentThread().isInterrupted()) {
					throw new InterruptedException("Audio extraction cancelled");
				}

				Frame frame = grabber.grabSamples();

				if (frame == null) {
					break;
				}

				long timestampUs = grabber.getTimestamp();

				if (timestampUs >= endUs) {
					break;
				}

				AudioPacket packet = AudioPacket.copyOf(frame, timestampUs, 0);

				if (packet.sampleRate() != SAMPLE_RATE || packet.channels() != 1) {
					throw new IOException("Unexpected decoded audio format");
				}

				long packetStart = Math.round((timestampUs - startUs) * SAMPLE_RATE / 1_000_000.0);

				int packetFrames = packet.samples().length / Short.BYTES;
				long copyStart = Math.max(0, packetStart);
				long copyEnd = Math.min(targetFrames, packetStart + packetFrames);

				if (copyEnd <= copyStart) {
					continue;
				}

				int sourceOffset = Math.toIntExact(copyStart - packetStart) * Short.BYTES;
				int destinationOffset = Math.toIntExact(copyStart) * Short.BYTES;
				int byteCount = Math.toIntExact(copyEnd - copyStart) * Short.BYTES;

				System.arraycopy(packet.samples(), sourceOffset, pcm, destinationOffset, byteCount);

				writtenFrames = Math.max(writtenFrames, Math.toIntExact(copyEnd));
			}
		}

		if (Thread.currentThread().isInterrupted()) {
			throw new InterruptedException("Audio extraction cancelled");
		}

		if (writtenFrames == 0) {
			throw new IOException("No audio found in the requested interval");
		}

		byte[] extractedPcm = Arrays.copyOf(pcm, writtenFrames * Short.BYTES);

		Path wavFile = writeWav(extractedPcm, SAMPLE_RATE, 1);

		long actualDurationUs = Math.round(writtenFrames * 1_000_000.0 / SAMPLE_RATE);

		return new AudioChunk(wavFile, startUs, actualDurationUs);
	}

	private Path writeWav(byte[] pcm, int sampleRate, int channels) throws IOException {

		if (sampleRate <= 0 || channels <= 0 || pcm.length == 0) {
			throw new IllegalArgumentException("Invalid PCM audio");
		}

		int bytesPerFrame = Math.multiplyExact(channels, Short.BYTES);

		if (pcm.length % bytesPerFrame != 0) {
			throw new IllegalArgumentException("PCM contains an incomplete sample frame");
		}

		AudioFormat format = new AudioFormat(sampleRate, 16, channels, true, false);

		long frameCount = pcm.length / bytesPerFrame; // This calculates how many complete audio sample frames we have.
		Path wavFile = Files.createTempFile("subtitle-audio-", ".wav");

		try (AudioInputStream audio = new AudioInputStream(new ByteArrayInputStream(pcm), format, frameCount)) {
			// Read from audio, write it in WAV format, and save it at wavFile.
			AudioSystem.write(audio, AudioFileFormat.Type.WAVE, wavFile.toFile());

			return wavFile;
		} catch (IOException exception) {
			Files.deleteIfExists(wavFile);
			throw exception;
		}
	}
}
