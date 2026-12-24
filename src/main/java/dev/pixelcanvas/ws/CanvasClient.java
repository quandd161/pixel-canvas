package dev.pixelcanvas.ws;

import java.io.IOException;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * One connected client with its own bounded queue and its own virtual thread that writes to the
 * socket. A slow network blocks only that thread, and only one thread ever writes to the session.
 */
class CanvasClient {

	private static final Logger log = LoggerFactory.getLogger(CanvasClient.class);

	private final WebSocketSession session;

	private final BlockingQueue<WebSocketMessage<?>> queue;

	private final Thread sender;

	/** Set once the sender is to close the connection instead of sending more. */
	private volatile CloseStatus closeStatus;

	/**
	 * @param onSent called after each frame written to the socket
	 * @param onFailure called when a write fails
	 */
	CanvasClient(WebSocketSession session, int queueFrames, Runnable onSent, Consumer<CanvasClient> onFailure) {
		this.session = session;
		this.queue = new LinkedBlockingQueue<>(queueFrames);
		this.sender = Thread.ofVirtual().name("canvas-client-" + session.getId()).unstarted(() -> {
			try {
				while (true) {
					WebSocketMessage<?> message = queue.take();
					if (closeStatus != null) {
						session.close(closeStatus);
						return;
					}
					session.sendMessage(message);
					onSent.run();
				}
			}
			catch (InterruptedException ex) {
				// stop() was called
			}
			catch (IOException | RuntimeException ex) {
				log.debug("Sending to client {} failed: {}", session.getId(), ex.toString());
				onFailure.accept(this);
			}
		});
	}

	String id() {
		return session.getId();
	}

	void start() {
		sender.start();
	}

	/** Never blocks. Returns false when the client has fallen too far behind. */
	boolean offer(WebSocketMessage<?> message) {
		return queue.offer(message);
	}

	/**
	 * Lets the sender close the connection, so that the client learns the reason. Closing it from
	 * another thread could cut off a write in progress, and with it the connection.
	 */
	void closeInOrder(CloseStatus status) {
		closeStatus = status;
		queue.offer(new TextMessage("")); // wakes the sender; if the queue is full, it is awake
	}

	/** Stops sending at once, also when the sender is stuck in the middle of a write. */
	void stop() {
		// After closeInOrder this is called by the sender itself, which is about to end anyway.
		if (Thread.currentThread() != sender) {
			sender.interrupt();
		}
	}

	/** For a client that may be stuck. Closing waits for a write in progress, so it gets a thread of its own. */
	void close(CloseStatus status) {
		Thread.startVirtualThread(() -> {
			try {
				session.close(status);
			}
			catch (IOException | RuntimeException ex) {
				log.debug("Closing client {} failed: {}", session.getId(), ex.toString());
			}
		});
	}

}
