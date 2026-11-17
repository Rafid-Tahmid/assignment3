//Uploads the WAV to My server http://localhost:8080 and receives JSON
package comp3011;

import java.io.IOException; //report file reading or network failure
import java.net.URI; //for server endpoints address.
import java.net.http.HttpClient; //send HTTP req
import java.net.http.HttpRequest; //describe the req we want to send
import java.net.http.HttpResponse; //holds the servers status code and response body
import java.nio.charset.StandardCharsets; //UTF0 when converting text and bytes
import java.time.Duration; //express timeout lengths 
import java.util.UUID; //generate unique multi-part boundary

public final class SubtitleClient implements AutoCloseable {

	private final URI endpoint;
	private final HttpClient client;

	public SubtitleClient() {
		this(URI.create("http://localhost:8080/api/v1/subtitles"));
	}

	public SubtitleClient(URI endpoint) {
		this.endpoint = endpoint;
		this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(); // Limits how long
																								// establishing the
																								// connection can take.

	}

	public String transcribe(AudioChunk chunk) throws IOException, InterruptedException {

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
				.header("Content-Type", "multipart/form-data; boundary=" + boundary)
				.header("Accept", "application/json").POST(body).build();

		HttpResponse<String> response = client.send(request,
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

		if (response.statusCode() != 200) {
			throw new IOException("Subtitle server returned HTTP " + response.statusCode());
		}

		return response.body();
	}

	@Override
	public void close() {
		client.close();
	}
}