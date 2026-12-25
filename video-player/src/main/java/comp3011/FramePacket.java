// Owns a copied video frame and its timing while it moves through the workers.

/*
 * COMP3011 Assignment 2.
 * Author: Rafid — a1933540
 */
package comp3011;

import java.util.Objects;

import org.bytedeco.javacv.Frame;

/**
 * Owns a copied frame and its playback metadata. Only the current owner may
 * access or close this packet. Ownership transfers when the packet is handed to
 * another stage.
 */
public final class FramePacket implements AutoCloseable {
	private final Frame frame;
	private final InfoFrame info;
	private final long generation;
	private boolean closed;

	private FramePacket(Frame frame, InfoFrame info, long generation) {
		this.frame = frame;
		this.info = info;
		this.generation = generation;
	}

	public static FramePacket copyOf(Frame source, InfoFrame info, long generation) {
		Objects.requireNonNull(source, "source");
		Objects.requireNonNull(info, "info");

		// Copy before the decoder grabs again and reuses its buffers.
		return new FramePacket(source.clone(), info, generation);
	}

	public Frame frame() {
		if (closed) {
			throw new IllegalStateException("Frame packet is closed");
		}
		return frame;
	}

	public InfoFrame info() {
		return info;
	}

	public long generation() {
		return generation;
	}

	@Override
	public void close() {
		if (!closed) {
			frame.close();
			closed = true;
		}
	}
}
