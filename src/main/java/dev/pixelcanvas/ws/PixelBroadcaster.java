package dev.pixelcanvas.ws;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import dev.pixelcanvas.canvas.CanvasProperties;
import dev.pixelcanvas.events.PixelEvent;
import dev.pixelcanvas.events.PixelListener;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * Collects the pixels painted on all nodes and sends them to every client of this node as one frame
 * per flush interval. The number of
 * socket writes depends on the number of clients only, not on how fast people paint.
 * <p>
 * A frame is binary, 3 bytes per pixel in big-endian order: 20 bits position, 4 bits colour. It
 * carries no sequence numbers. Instead, a write that is older than what was already sent for its
 * position is left out here, so a client only has to apply the frames in the order they arrive.
 */
@Component
class PixelBroadcaster implements PixelListener {

	static final int BYTES_PER_PIXEL = 3;

	private record SentFrame(long nanoTime, byte[] bytes) {
	}

	private final Map<String, CanvasClient> clients = new ConcurrentHashMap<>();

	/** Makes registering a client and sending a frame exclude each other. */
	private final Object sendLock = new Object();

	/** The frames of the last {@code replay} period, oldest first. Guarded by sendLock. */
	private final Deque<SentFrame> recent = new ArrayDeque<>();

	private final long replayNanos;

	private final Object waitingLock = new Object();

	private List<PixelEvent> waiting = new ArrayList<>();

	/** Per position the seq of the newest write that went into a frame. Used by flush() only. */
	private final long[] sentSeq;

	private final int queueFrames;

	private final DistributionSummary pixelsPerFrame;

	private final Counter sent;

	private final Counter dropped;

	PixelBroadcaster(CanvasProperties properties, MeterRegistry meters) {
		this.replayNanos = properties.replay().toNanos();
		this.queueFrames = properties.sendQueueFrames();
		this.sentSeq = new long[properties.pixels()];
		this.pixelsPerFrame = meters.summary("canvas.frame.pixels");
		this.sent = meters.counter("canvas.frames.sent");
		this.dropped = meters.counter("canvas.clients.dropped");
		meters.gaugeMapSize("canvas.clients", List.of(), clients);
	}

	/**
	 * Registers a client. It receives {@code first}, then the pixels of the last few seconds, then
	 * every new one. The client loads its snapshot after {@code first}, and because of the replay
	 * that snapshot may come from a cache.
	 */
	CanvasClient add(WebSocketSession session, TextMessage first) {
		CanvasClient client = new CanvasClient(session, queueFrames, sent::increment, this::drop);
		client.offer(first);
		synchronized (sendLock) {
			byte[] replay = recentPixels();
			if (replay.length > 0) {
				client.offer(new BinaryMessage(replay));
			}
			clients.put(client.id(), client);
		}
		// Start sending only once registered, so that nothing is missing after the first message.
		client.start();
		return client;
	}

	void remove(WebSocketSession session) {
		CanvasClient client = clients.remove(session.getId());
		if (client != null) {
			client.stop();
		}
	}

	/** Queues a message for one client and drops the client if its queue is full. */
	void send(CanvasClient client, WebSocketMessage<?> message) {
		if (!client.offer(message)) {
			drop(client);
		}
	}

	/** Adds a pixel, already stored in Redis, to the next frame. */
	@Override
	public void onPixel(PixelEvent pixel) {
		synchronized (waitingLock) {
			waiting.add(pixel);
		}
	}

	@Scheduled(fixedDelayString = "${canvas.flush-interval}")
	void flush() {
		List<PixelEvent> batch;
		synchronized (waitingLock) {
			if (waiting.isEmpty()) {
				return;
			}
			batch = waiting;
			waiting = new ArrayList<>();
		}
		byte[] frame = encodeNewest(batch);
		if (frame.length == 0) {
			return;
		}
		pixelsPerFrame.record(frame.length / BYTES_PER_PIXEL);
		// All clients share the bytes, but each needs a message of its own: sending moves the
		// position of the message's buffer.
		synchronized (sendLock) {
			forgetOldFrames();
			recent.addLast(new SentFrame(System.nanoTime(), frame));
			clients.values().forEach(client -> send(client, new BinaryMessage(frame)));
		}
	}

	private byte[] recentPixels() {
		forgetOldFrames();
		ByteBuffer pixels = ByteBuffer.allocate(recent.stream().mapToInt(frame -> frame.bytes().length).sum());
		recent.forEach(frame -> pixels.put(frame.bytes()));
		return pixels.array();
	}

	private void forgetOldFrames() {
		long now = System.nanoTime();
		while (!recent.isEmpty() && now - recent.getFirst().nanoTime() > replayNanos) {
			recent.removeFirst();
		}
	}

	/** Keeps the newest write per position, and only if it is newer than what earlier frames had. */
	private byte[] encodeNewest(List<PixelEvent> batch) {
		for (PixelEvent pixel : batch) {
			sentSeq[pixel.index()] = Math.max(sentSeq[pixel.index()], pixel.seq());
		}
		byte[] frame = new byte[batch.size() * BYTES_PER_PIXEL];
		int length = 0;
		for (PixelEvent pixel : batch) {
			if (pixel.seq() == sentSeq[pixel.index()]) {
				int packed = pixel.index() << 4 | pixel.color();
				frame[length++] = (byte) (packed >> 16);
				frame[length++] = (byte) (packed >> 8);
				frame[length++] = (byte) packed;
			}
		}
		return Arrays.copyOf(frame, length);
	}

	/** Too slow or already gone. Either way it reconnects and loads a fresh snapshot. */
	private void drop(CanvasClient client) {
		if (clients.remove(client.id(), client)) {
			dropped.increment();
			client.stop();
			client.close(CloseStatus.SESSION_NOT_RELIABLE);
		}
	}

}
