// Uploads a WAV chunk and offsets the returned cue times to match the video.

//Uploads the WAV to My server http://localhost:8080 and receives JSON
package comp3011;

import tools.jackson.databind.json.JsonMapper; // Jackson’s JSON reader. Converts the JSON string into Java objects.
import java.io.IOException; //report file reading or network failure
import java.net.URI; //for server endpoints address.
import java.net.http.HttpClient; //send HTTP req
import java.net.http.HttpRequest; //describe the req we want to send
import java.net.http.HttpResponse; //holds the servers status code and response body
import java.nio.charset.StandardCharsets; //UTF0 when converting text and bytes
import java.time.Duration; //express timeout lengths 
import java.util.UUID; //generate unique multi-part boundary
import java.util.List; //represents multiple subtitle entries.
import java.util.ArrayList; // collects the converted subtitles.
import tools.jackson.core.JacksonException; //lets us handle invalid JSON.

public final class SubtitleClient implements AutoCloseable {

	private final URI endpoint;
	private final HttpClient client;
	private final JsonMapper jsonMapper = JsonMapper.builder().build();

	public SubtitleClient() {
		this(URI.create("http://localhost:8080/api/v1/subtitles")); // creates one configured JSON reader that the
																	// client can reuse across requests.

	}

	public SubtitleClient(URI endpoint) {
		this.endpoint = endpoint;
		this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(); // Limits how long
																								// establishing the
																								// connection can take.

	}

	public List<SubtitleCue> transcribe(AudioChunk chunk) throws IOException, InterruptedException {

		String boundary = "SubtitleBoundary-" + UUID.randomUUID(); // Multipart requests need a separator, called a
																	// boundary, to mark where each uploaded part begins
																	// and ends.

		String header = "--" + boundary + "\r\n" + "Content-Disposition: form-data; "
				+ "name=\"audio\"; filename=\"audio.wav\"\r\n" + "Content-Type: audio/wav\r\n" + "\r\n";

		String footer = "\r\n--" + boundary + "--\r\n";

		HttpRequest.BodyPublisher body = HttpRequest.BodyPublishers.concat(
				HttpRequest.BodyPublishers.ofString(header, StandardCharsets.UTF_8),
				HttpRequest.BodyPublishers.ofFile(chunk.wavFile()),
				HttpRequest.BodyPublishers.ofString(footer, StandardCharsets.UTF_8));

		HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(30))
				.header("X-Subtitle-Start-Us", Long.toString(chunk.startUs()))
				.header("Content-Type", "multipart/form-data; boundary=" + boundary)
				.header("Accept", "application/json").POST(body).build();

		HttpResponse<String> response = client.send(request,
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

		if (response.statusCode() != 200) {
			throw new IOException("Subtitle server returned HTTP " + response.statusCode());
		}

		return parseResponse(response.body(), chunk);
	}

	private List<SubtitleCue> parseResponse(String json, AudioChunk chunk) throws IOException {

		ServerResponse data;

		try {
			data = jsonMapper.readValue(json, ServerResponse.class); // Reads the JSON string and construct a
																		// ServerResponse containing its values.

		} catch (JacksonException exception) {
			throw new IOException("Subtitle server returned invalid JSON");
		}

		if (data == null || data.duration() == null || !Double.isFinite(data.duration()) || data.duration() < 0
				|| data.subtitles() == null) {
			throw new IOException("Subtitle response has missing or invalid fields");
		}

		if (chunk.startUs() < 0 || chunk.durationUs() <= 0) {
			throw new IOException("Invalid audio chunk timing");
		}

		List<SubtitleCue> subtitles = new ArrayList<>();
		double chunkSeconds = chunk.durationUs() / 1_000_000.0;

		for (ServerCue cue : data.subtitles()) {
			if (cue == null || cue.start() == null || cue.end() == null || cue.text() == null
					|| !Double.isFinite(cue.start()) || !Double.isFinite(cue.end()) || cue.start() < 0
					|| cue.end() <= cue.start()) {
				throw new IOException("Subtitle response contains an invalid cue");
			}

			if (cue.text().isBlank()) {
				continue;
			}
			// Converts returned seconds into microseconds.
			long relativeStartUs = Math.round(cue.start() * 1_000_000.0);
			// Prevents a returned subtitle from extending beyond the uploaded audio.
			// A cue entirely outside the chunk is skipped by the following check.
			long relativeEndUs = Math.round(Math.min(cue.end(), chunkSeconds) * 1_000_000.0);

			if (relativeEndUs <= relativeStartUs) {
				continue;
			}

			try {
				//addExact() reports an error if the result cannot fit into a long.
				long startUs = Math.addExact(chunk.startUs(), relativeStartUs);
				long endUs = Math.addExact(chunk.startUs(), relativeEndUs);

				subtitles.add(new SubtitleCue(startUs, endUs, cue.text().strip()));
			} catch (ArithmeticException exception) {
				throw new IOException("Subtitle timestamp exceeds the supported range");
			}
		}
		//Returns an unmodifiable list of the converted cues.
		return List.copyOf(subtitles);
	}
	/*
	 * These records describe the server’s JSON:
	 * 
	 * { 
	 * "duration": 10.0, 
	 * "subtitles": [ 
	 * 		{ 
	 * 		"start": 2.86, 
	 * 		"end": 6.0, 
	 * 		"text": "Example subtitle" 
	 * 		} 
	 * 	] 
	 * } We use Double wrapper class  rather than double here so a missing
	 * number can remain null. That lets us detect a malformed response instead of
	 * silently treating a missing time as zero.
	 */

	private record ServerResponse(Double duration, List<ServerCue> subtitles) {
	}

	private record ServerCue(Double start, Double end, String text) {
	}

	@Override

	public void close() {
		client.close();
	}
}
