package dev.pixelcanvas.ws;

/**
 * The JSON messages on the WebSocket. Pixels go to the clients in binary frames instead, see
 * {@link PixelBroadcaster}.
 */
final class Messages {

	private Messages() {
	}

	/** Client to server. */
	record Place(int x, int y, int color) {
	}

	/** First message on a connection: from here on the client receives every update. */
	record Hello(String type, int width, int height, long cooldownMs, long heartbeatMs) {

		Hello(int width, int height, long cooldownMs, long heartbeatMs) {
			this("hello", width, height, cooldownMs, heartbeatMs);
		}

	}

	record Rejected(String type, String reason, long retryMs) {

		Rejected(String reason, long retryMs) {
			this("rejected", reason, retryMs);
		}

	}

}
