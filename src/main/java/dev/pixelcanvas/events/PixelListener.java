package dev.pixelcanvas.events;

/** Receives every pixel painted on any node. */
public interface PixelListener {

	void onPixel(PixelEvent event);

}
