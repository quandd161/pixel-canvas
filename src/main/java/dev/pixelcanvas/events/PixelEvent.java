package dev.pixelcanvas.events;

import java.nio.ByteBuffer;

/**
 * A pixel that was written to the canvas.
 *
 * @param index position, row by row from the top left
 * @param seq position in the global order of writes, assigned by Redis
 */
public record PixelEvent(int index, int color, long seq) {

	/** 12 bytes: position and colour packed into an int as in the client frames, then seq. */
	byte[] toBytes() {
		return ByteBuffer.allocate(Integer.BYTES + Long.BYTES).putInt(index << 4 | color).putLong(seq).array();
	}

	static PixelEvent fromBytes(byte[] bytes) {
		ByteBuffer buffer = ByteBuffer.wrap(bytes);
		int packed = buffer.getInt();
		return new PixelEvent(packed >> 4, packed & 0xF, buffer.getLong());
	}

}
