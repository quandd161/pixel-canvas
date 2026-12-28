package dev.pixelcanvas.canvas;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param keyPrefix prefix of every Redis key and of the Kafka topic, so a load test can use its own
 * canvas
 * @param cooldown minimum time between two pixels of one user; zero disables it
 * @param snapshotMaxAge how long proxies and browsers may serve the same snapshot
 * @param replay how far back a new client is sent the pixels again, to fill what a cached snapshot
 * misses
 * @param resend how long a client goes on sending a pixel for which it got no answer
 * @param startupTimeout how long a starting node may take to read the log
 * @param historyChunkSize pixels per chunk of the history
 * @param heartbeat after this long without a pixel, clients are sent an empty frame
 * @param sendQueueFrames how many frames may queue up for one client before it is dropped
 */
@ConfigurationProperties("canvas")
public record CanvasProperties(String keyPrefix, int width, int height, Duration cooldown, Duration snapshotMaxAge,
		Duration replay, Duration resend, Duration startupTimeout, int historyChunkSize, Duration heartbeat,
		int sendQueueFrames) {

	/** The heatmap counts blocks of this many pixels squared. */
	static final int HEAT_BLOCK = 10;

	/** An update has 20 bits for the position of a pixel. */
	private static final int MAX_PIXELS = 1 << 20;

	public CanvasProperties {
		if (width <= 0 || height <= 0) {
			throw new IllegalArgumentException("canvas width and height must be positive");
		}
		if ((long) width * height > MAX_PIXELS) {
			throw new IllegalArgumentException("canvas must not have more than " + MAX_PIXELS + " pixels");
		}
		// A snapshot can be cached in more than one place, and nodes lag behind each other a little.
		if (replay.compareTo(snapshotMaxAge.multipliedBy(3)) < 0) {
			throw new IllegalArgumentException("canvas.replay must be at least 3 times canvas.snapshot-max-age");
		}
	}

	/** How long nodes remember the ids of pixels: longer than a client can send one again. */
	Duration rememberIds() {
		return resend.multipliedBy(2);
	}

	public int pixels() {
		return width * height;
	}

	/** Kafka topic with every pixel ever painted on this canvas. */
	public String topic() {
		return keyPrefix + "-pixels";
	}

	/** Position of a pixel in the packed canvas and in updates: row by row from the top left. */
	public int indexOf(int x, int y) {
		return y * width + x;
	}

	int heatColumns() {
		return Math.ceilDiv(width, HEAT_BLOCK);
	}

	int heatBlocks() {
		return heatColumns() * Math.ceilDiv(height, HEAT_BLOCK);
	}

	int heatBlockOf(int index) {
		return index / width / HEAT_BLOCK * heatColumns() + index % width / HEAT_BLOCK;
	}

	/** Two pixels share a byte: 4 bits each, 16 colours. */
	public int snapshotBytes() {
		return Math.ceilDiv(pixels(), 2);
	}

}
