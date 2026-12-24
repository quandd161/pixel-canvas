package dev.pixelcanvas.canvas;

public sealed interface PlaceResult {

	/** @param seq position of this pixel in the global order of writes */
	record Placed(long seq) implements PlaceResult {
	}

	record CoolingDown(long retryMs) implements PlaceResult {
	}

}
