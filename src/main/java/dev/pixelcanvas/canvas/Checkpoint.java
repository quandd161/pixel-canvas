package dev.pixelcanvas.canvas;

/**
 * Everything a node derives from the log, at one point of it.
 *
 * @param pixels packed, 4 bits per pixel
 * @param heat how often each block was painted
 * @param nextOffset offset of the first pixel in the log that is not included
 */
record Checkpoint(byte[] pixels, int[] heat, long nextOffset) {

	static Checkpoint empty(CanvasProperties canvas) {
		return new Checkpoint(new byte[canvas.snapshotBytes()], new int[canvas.heatBlocks()], 0);
	}

}
