package dev.pixelcanvas.canvas;

import java.nio.ByteBuffer;

/**
 * A painted pixel, as stored in the log. Its place in the log decides which of two writes to the
 * same position is the newer one.
 *
 * @param index position, row by row from the top left
 */
public record PixelEvent(int index, int color) {

	/** Position and colour packed into an int, the same way as in the client frames. */
	byte[] toBytes() {
		return ByteBuffer.allocate(Integer.BYTES).putInt(index << 4 | color).array();
	}

	static PixelEvent fromBytes(byte[] bytes) {
		int packed = ByteBuffer.wrap(bytes).getInt();
		return new PixelEvent(packed >> 4, packed & 0xF);
	}

}
