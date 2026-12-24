package dev.pixelcanvas;

import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

/** A real WebSocket client that keeps everything it receives. */
class TestClient extends AbstractWebSocketHandler implements AutoCloseable {

	static final int WIDTH = 1000;

	private static final JsonMapper json = new JsonMapper();

	private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();

	private final BlockingQueue<Integer> pixels = new LinkedBlockingQueue<>();

	final BlockingQueue<CloseStatus> closed = new LinkedBlockingQueue<>();

	private final WebSocketSession session;

	TestClient(int port) throws Exception {
		this(port, UUID.randomUUID().toString());
	}

	TestClient(int port, String uid) throws Exception {
		this.session = new StandardWebSocketClient().execute(this, "ws://localhost:" + port + "/ws?uid=" + uid)
			.get(5, TimeUnit.SECONDS);
	}

	void send(String text) throws Exception {
		session.sendMessage(new TextMessage(text));
	}

	void place(int x, int y, int color) throws Exception {
		send("{\"x\":%d,\"y\":%d,\"color\":%d}".formatted(x, y, color));
	}

	/** The next JSON message. */
	JsonNode next() throws Exception {
		String text = messages.poll(5, TimeUnit.SECONDS);
		assertThat(text).as("a message within 5s").isNotNull();
		return json.readTree(text);
	}

	/** Waits for a pixel and skips the ones painted by other tests. */
	void awaitPixel(int x, int y, int color) throws Exception {
		int expected = (y * WIDTH + x) << 4 | color;
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (System.nanoTime() < deadline) {
			Integer packed = pixels.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
			if (packed != null && packed == expected) {
				return;
			}
		}
		fail("no pixel (%d, %d) with colour %d within 5s", x, y, color);
	}

	@Override
	protected void handleTextMessage(WebSocketSession session, TextMessage message) {
		messages.add(message.getPayload());
	}

	@Override
	protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
		var frame = message.getPayload();
		while (frame.hasRemaining()) {
			pixels.add((frame.get() & 0xFF) << 16 | (frame.get() & 0xFF) << 8 | frame.get() & 0xFF);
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
