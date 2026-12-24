package dev.pixelcanvas.canvas;

/**
 * The canvas at one point of the log.
 *
 * @param pixels packed, 4 bits per pixel
 * @param nextOffset offset of the first pixel in the log that is not included
 */
record Checkpoint(byte[] pixels, long nextOffset) {
}
