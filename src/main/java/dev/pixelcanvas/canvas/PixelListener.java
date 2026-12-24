package dev.pixelcanvas.canvas;

/** Receives the pixels painted on any node, in the order of the log. */
public interface PixelListener {

	void onPixel(PixelEvent event);

}
