// Wraps the active subtitle and draws it over the video frame.

//making the subtitle visible on the video
package comp3011;

import java.nio.ByteBuffer;
import java.util.List;

import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.javacv.Frame;
import org.bytedeco.opencv.opencv_core.Mat;
import org.bytedeco.opencv.opencv_core.Point;
import org.bytedeco.opencv.opencv_core.Scalar;
import org.bytedeco.opencv.opencv_core.Size;

import static org.bytedeco.opencv.global.opencv_core.CV_8UC3;
import static org.bytedeco.opencv.global.opencv_imgproc.FONT_HERSHEY_SIMPLEX;
import static org.bytedeco.opencv.global.opencv_imgproc.LINE_AA;
import static org.bytedeco.opencv.global.opencv_imgproc.getTextSize;
import static org.bytedeco.opencv.global.opencv_imgproc.putText;

public final class FrameSubtitler extends FrameProcessor {
	private static final int MAX_LINE_LENGTH = 42;
	private String text = "";
	private List<String> lines = List.of();

	public void setText(String text) {
		if (!this.text.equals(text)) {
			this.text = text;
			lines = wrapLines(text);
		}
	}

	private static List<String> wrapLines(String text) {
		String cleaned = text.strip().replaceAll("\\s+", " ");
		if (cleaned.isEmpty()) {
			return List.of();
		}
		if (cleaned.length() <= MAX_LINE_LENGTH) {
			return List.of(cleaned);
		}

		int split = -1;
		for (int i = MAX_LINE_LENGTH; i > 0 && cleaned.length() - i - 1 <= MAX_LINE_LENGTH; i--) {
			if (cleaned.charAt(i) != ' ') {
				continue;
			}
			if (split == -1) {
				split = i;
			}
			if (".,!?;:".indexOf(cleaned.charAt(i - 1)) >= 0) {
				split = i;
				break;
			}
		}

		if (split == -1) {
			return List.of(cleaned);
		}
		return List.of(cleaned.substring(0, split), cleaned.substring(split + 1));
	}

	@Override
	public void process(Frame frame, InfoFrame info) {
		if (lines.isEmpty() || frame.image == null || frame.image.length == 0
				|| !(frame.image[0] instanceof ByteBuffer pixels) || !pixels.isDirect() || frame.imageChannels != 3
				|| frame.imageDepth != Frame.DEPTH_UBYTE) {
			return;
		}

		double scale = Math.max(0.25, frame.imageHeight / 650.0);
		int baselineY = frame.imageHeight - Math.max(8, frame.imageHeight / 15);
		int lineSpacing = Math.max(12, (int) Math.round(32 * scale));

		try (BytePointer data = new BytePointer(pixels.duplicate().clear());
				Mat image = new Mat(frame.imageHeight, frame.imageWidth, CV_8UC3, data, frame.imageStride);
				Scalar black = new Scalar(0, 0, 0, 0);
				Scalar white = new Scalar(255, 255, 255, 0)) {
			for (int i = 0; i < lines.size(); i++) {
				String line = lines.get(i);
				int y = baselineY - (lines.size() - 1 - i) * lineSpacing;

				try (Size size = getTextSize(line, FONT_HERSHEY_SIMPLEX, scale, 2, new int[1]);
						Point position = new Point(Math.max(0, (frame.imageWidth - size.width()) / 2), y)) {
					putText(image, line, position, FONT_HERSHEY_SIMPLEX, scale, black, 5, LINE_AA, false);
					putText(image, line, position, FONT_HERSHEY_SIMPLEX, scale, white, 2, LINE_AA, false);
				}
			}
		}
	}
}
