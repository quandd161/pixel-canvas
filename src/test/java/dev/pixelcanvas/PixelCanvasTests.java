package dev.pixelcanvas;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.web.socket.CloseStatus;

import static org.assertj.core.api.Assertions.assertThat;

/** End to end over real HTTP, WebSocket and Redis. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class PixelCanvasTests {

	private static final int WIDTH = TestClient.WIDTH;

	@LocalServerPort
	int port;

	@Test
	void everyClientSeesAPlacedPixelAndTheSnapshotContainsIt() throws Exception {
		try (TestClient painter = connect(); TestClient viewer = connect()) {
			assertThat(painter.next().path("type").asString()).isEqualTo("hello");
			assertThat(viewer.next().path("width").asInt()).isEqualTo(WIDTH);

			painter.place(7, 3, 11);

			for (TestClient client : List.of(painter, viewer)) {
				client.awaitPixel(7, 3, 11);
			}
			assertThat(colorAt(7, 3)).isEqualTo(11);
			assertThat(colorAt(6, 3)).as("the pixel sharing its byte").isZero();
		}
	}

	@Test
	void snapshotCoversTheWholeCanvasUpToTheLastPixel() throws Exception {
		try (TestClient client = connect()) {
			client.next();
			client.place(999, 999, 15);
			client.awaitPixel(999, 999, 15);
			assertThat(snapshot().body()).hasSize(500_000);
			assertThat(colorAt(999, 999)).isEqualTo(15);
		}
	}

	@Test
	void secondPixelWithinTheCooldownIsRejectedAndNotWritten() throws Exception {
		try (TestClient client = connect()) {
			client.next();
			client.place(20, 20, 4);
			client.awaitPixel(20, 20, 4);

			client.place(21, 20, 4);

			JsonNode rejected = client.next();
			assertThat(rejected.path("reason").asString()).isEqualTo("cooldown");
			assertThat(rejected.path("retryMs").asLong()).isBetween(1L, 5000L);
			assertThat(colorAt(21, 20)).isZero();
		}
	}

	@Test
	void invalidMessagesAreRejectedAndDoNotStartTheCooldown() throws Exception {
		try (TestClient client = connect()) {
			client.next();
			for (String bad : new String[] { "not json", "null", "[]" }) {
				client.send(bad);
				assertThat(client.next().path("reason").asString()).as(bad).isEqualTo("invalid");
			}
			for (int[] p : new int[][] { { 1000, 0, 1 }, { 0, 1000, 1 }, { -1, 0, 1 }, { 0, 0, 16 }, { 0, 0, -1 } }) {
				client.place(p[0], p[1], p[2]);
				assertThat(client.next().path("reason").asString()).isEqualTo("invalid");
			}
			client.place(30, 30, 1);
			client.awaitPixel(30, 30, 1);
		}
	}

	@Test
	void connectionWithoutAValidUserIdIsClosed() throws Exception {
		try (TestClient client = new TestClient(port, "bad")) {
			assertThat(client.closed.poll(5, TimeUnit.SECONDS)).isNotNull()
				.extracting(CloseStatus::getCode)
				.isEqualTo(CloseStatus.POLICY_VIOLATION.getCode());
		}
	}

	private HttpResponse<byte[]> snapshot() throws Exception {
		try (HttpClient http = HttpClient.newHttpClient()) {
			return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/canvas")).build(),
					HttpResponse.BodyHandlers.ofByteArray());
		}
	}

	private int colorAt(int x, int y) throws Exception {
		int index = y * WIDTH + x;
		byte pair = snapshot().body()[index / 2];
		return index % 2 == 0 ? (pair >> 4) & 0xF : pair & 0xF;
	}

	private TestClient connect() throws Exception {
		return new TestClient(port);
	}

}
