package dev.pixelcanvas;

import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;

import static org.assertj.core.api.Assertions.assertThat;

/** A real WebSocket client that keeps everything it receives. */
class TestClient extends AbstractWebSocketHandler implements AutoCloseable {

	static final int WIDTH = 1000;

	record Pixel(int x, int y, int color) {
	}

	private static final JsonMapper json = new JsonMapper();

	private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();

	private final BlockingQueue<Pixel> pixels = new LinkedBlockingQueue<>();

	final BlockingQueue<CloseStatus> closed = new LinkedBlockingQueue<>();

	private final WebSocketSession session;

	TestClient(int port) throws Exception {
		this(port, UUID.randomUUID().toString());
	}

	TestClient(int port, String uid) throws Exception {
		this(port, uid, new WebSocketHttpHeaders());
	}

	private TestClient(int port, String uid, WebSocketHttpHeaders headers) throws Exception {
		this.session = new StandardWebSocketClient()
			.execute(this, headers, URI.create("ws://localhost:" + port + "/ws?uid=" + uid))
			.get(5, TimeUnit.SECONDS);
	}

	/** Sends the header that a proxy would add. */
	static TestClient forwardedFor(int port, String ip) throws Exception {
		WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
		headers.add("X-Forwarded-For", ip);
		return new TestClient(port, UUID.randomUUID().toString(), headers);
	}

	void send(String text) throws Exception {
		session.sendMessage(new TextMessage(text));
	}

	void place(int x, int y, int color) throws Exception {
		send("{\"x\":%d,\"y\":%d,\"color\":%d}".formatted(x, y, color));
	}

	/** With an id, the server also confirms the pixel. */
	void place(int x, int y, int color, long id) throws Exception {
		send("{\"id\":%d,\"x\":%d,\"y\":%d,\"color\":%d}".formatted(id, x, y, color));
	}

	void place(int x, int y, int color, String pass) throws Exception {
		send("{\"x\":%d,\"y\":%d,\"color\":%d,\"pass\":\"%s\"}".formatted(x, y, color, pass));
	}

	/** The next JSON message. */
	JsonNode next() throws Exception {
		String text = messages.poll(10, TimeUnit.SECONDS);
		assertThat(text).as("a message within 10s").isNotNull();
		return json.readTree(text);
	}

	void awaitPixel(int x, int y, int color) throws Exception {
		awaitPixels(new Pixel(x, y, color));
	}

	/** Waits for all of these pixels, in any order, and skips the ones painted by other tests. */
	void awaitPixels(Pixel... expected) throws Exception {
		Set<Pixel> missing = new HashSet<>(List.of(expected));
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (!missing.isEmpty()) {
			Pixel pixel = pixels.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
			assertThat(pixel).as("within 5s: %s", missing).isNotNull();
			missing.remove(pixel);
		}
	}

	@Override
	protected void handleTextMessage(WebSocketSession session, TextMessage message) {
		messages.add(message.getPayload());
	}

	@Override
	protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
		var frame = message.getPayload();
		while (frame.hasRemaining()) {
			int packed = (frame.get() & 0xFF) << 16 | (frame.get() & 0xFF) << 8 | frame.get() & 0xFF;
			int index = packed >> 4;
			pixels.add(new Pixel(index % WIDTH, index / WIDTH, packed & 0xF));
		}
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
