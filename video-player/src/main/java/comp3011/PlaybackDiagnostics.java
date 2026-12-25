// Handles optional playback logging and sets the FFmpeg log level.

package comp3011;

import static org.bytedeco.ffmpeg.global.avutil.AV_LOG_INFO;
import static org.bytedeco.ffmpeg.global.avutil.AV_LOG_WARNING;

import org.bytedeco.javacv.FFmpegLogCallback;

final class PlaybackDiagnostics {
	static final boolean ENABLED = Boolean.getBoolean("comp3011.diagnostics");

	private PlaybackDiagnostics() {
	}

	static void configureFFmpeg() {
		FFmpegLogCallback.setLevel(ENABLED ? AV_LOG_INFO : AV_LOG_WARNING);
	}

	static void log(String format, Object... args) {
		if (ENABLED) {
			System.out.printf(format, args);
		}
	}
}
