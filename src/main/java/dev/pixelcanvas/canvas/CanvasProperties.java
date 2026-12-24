package dev.pixelcanvas.canvas;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param keyPrefix prefix of every Redis key, so a load test can use its own canvas
 * @param cooldown minimum time between two pixels of one user; zero disables it
 * @param sendQueueFrames how many frames may queue up for one client before it is dropped
 */
@ConfigurationProperties("canvas")
public record CanvasProperties(String keyPrefix, int width, int height, Duration cooldown, int sendQueueFrames) {

	/** An update has 20 bits for the position of a pixel. */
	private static final int MAX_PIXELS = 1 << 20;

	public CanvasProperties {
		if (width <= 0 || height <= 0) {
			throw new IllegalArgumentException("canvas width and height must be positive");
		}
		if ((long) width * height > MAX_PIXELS) {
			throw new IllegalArgumentException("canvas must not have more than " + MAX_PIXELS + " pixels");
		}
	}

	public int pixels() {
		return width * height;
	}

	/** Position of a pixel in the packed canvas and in updates: row by row from the top left. */
	public int indexOf(int x, int y) {
		return y * width + x;
	}

	/** Two pixels share a byte: 4 bits each, 16 colours. */
	public int snapshotBytes() {
		return Math.ceilDiv(pixels(), 2);
	}

}
