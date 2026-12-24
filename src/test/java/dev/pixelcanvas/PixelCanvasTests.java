package dev.pixelcanvas;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;

import static org.assertj.core.api.Assertions.assertThat;

/** End to end over real HTTP, WebSocket and Redis. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class PixelCanvasTests {

	private static final int WIDTH = 1000;

	@LocalServerPort
	int port;

	@Autowired
	JsonMapper json;

	@Test
	void everyClientSeesAPlacedPixelAndTheSnapshotContainsIt() throws Exception {
		try (Client painter = new Client(); Client viewer = new Client()) {
			assertThat(painter.next().path("type").asString()).isEqualTo("hello");
			assertThat(viewer.next().path("width").asInt()).isEqualTo(WIDTH);

			painter.place(7, 3, 11);

			for (Client client : new Client[] { painter, viewer }) {
				assertThat(client.nextPixel()).isEqualTo(new Pixel(7, 3, 11));
			}
			assertThat(colorAt(7, 3)).isEqualTo(11);
			assertThat(colorAt(6, 3)).as("the pixel sharing its byte").isZero();
		}
	}

	@Test
	void snapshotCoversTheWholeCanvasUpToTheLastPixel() throws Exception {
		try (Client client = new Client()) {
			client.next();
			client.place(999, 999, 15);
			client.nextPixel();
			assertThat(snapshot().body()).hasSize(500_000);
			assertThat(colorAt(999, 999)).isEqualTo(15);
		}
	}

	@Test
	void secondPixelWithinTheCooldownIsRejectedAndNotWritten() throws Exception {
		try (Client client = new Client()) {
			client.next();
			client.place(20, 20, 4);
			client.nextPixel();

			client.place(21, 20, 4);

			JsonNode rejected = client.next();
			assertThat(rejected.path("reason").asString()).isEqualTo("cooldown");
			assertThat(rejected.path("retryMs").asLong()).isBetween(1L, 5000L);
			assertThat(colorAt(21, 20)).isZero();
		}
	}

	@Test
	void invalidMessagesAreRejectedAndDoNotStartTheCooldown() throws Exception {
		try (Client client = new Client()) {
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
			client.nextPixel();
		}
	}

	@Test
	void connectionWithoutAValidUserIdIsClosed() throws Exception {
		try (Client client = new Client("bad")) {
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

	private record Pixel(int x, int y, int color) {
	}

	private class Client extends AbstractWebSocketHandler implements AutoCloseable {

		final BlockingQueue<String> received = new LinkedBlockingQueue<>();

		final BlockingQueue<byte[]> frames = new LinkedBlockingQueue<>();

		final BlockingQueue<CloseStatus> closed = new LinkedBlockingQueue<>();

		final WebSocketSession session;

		Client() throws Exception {
			this(UUID.randomUUID().toString());
		}

		Client(String uid) throws Exception {
			this.session = new StandardWebSocketClient().execute(this, "ws://localhost:" + port + "/ws?uid=" + uid)
				.get(5, TimeUnit.SECONDS);
		}

		void send(String text) throws Exception {
			session.sendMessage(new TextMessage(text));
		}

		void place(int x, int y, int color) throws Exception {
			send("{\"x\":%d,\"y\":%d,\"color\":%d}".formatted(x, y, color));
		}

		JsonNode next() throws Exception {
			String text = received.poll(5, TimeUnit.SECONDS);
			assertThat(text).as("a message within 5s").isNotNull();
			return json.readTree(text);
		}

		Pixel nextPixel() throws Exception {
			byte[] frame = frames.poll(5, TimeUnit.SECONDS);
			assertThat(frame).as("a frame with one pixel within 5s").hasSize(3);
			int packed = (frame[0] & 0xFF) << 16 | (frame[1] & 0xFF) << 8 | frame[2] & 0xFF;
			int index = packed >> 4;
			return new Pixel(index % WIDTH, index / WIDTH, packed & 0xF);
		}

		@Override
		protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
			byte[] frame = new byte[message.getPayloadLength()];
			message.getPayload().get(frame);
			frames.add(frame);
		}

		@Override
		protected void handleTextMessage(WebSocketSession session, TextMessage message) {
			received.add(message.getPayload());
		}

		@Override
		public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
			closed.add(status);
		}

		@Override
		public void close() throws Exception {
			session.close();
		}

	}

}
