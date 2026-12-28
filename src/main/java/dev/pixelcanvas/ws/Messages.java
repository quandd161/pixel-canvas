package dev.pixelcanvas.ws;

/**
 * The JSON messages on the WebSocket. Pixels go to the clients in binary frames instead, see
 * {@link PixelBroadcaster}.
 */
final class Messages {

	private Messages() {
	}

	/**
	 * Client to server.
	 * @param id a random number that the answer repeats. A client that gets no answer sends the pixel again
	 * with the same id, and it is painted only once. Null for a client that does not want a confirmation.
	 * @param pass from {@link dev.pixelcanvas.captcha.HumanPass}, or null
	 */
	record Place(Long id, int x, int y, int color, String pass) {
	}

	/** First message on a connection: from here on the client receives every update. */
	record Hello(String type, int width, int height, long cooldownMs, long heartbeatMs, long resendMs,
			String captchaSiteKey) {

		Hello(int width, int height, long cooldownMs, long heartbeatMs, long resendMs, String captchaSiteKey) {
			this("hello", width, height, cooldownMs, heartbeatMs, resendMs, captchaSiteKey);
		}

	}

	/** The pixel is in the log. */
	record Placed(String type, long id) {

		Placed(long id) {
			this("placed", id);
		}

	}

	record Rejected(String type, Long id, String reason, long retryMs) {

		Rejected(Long id, String reason, long retryMs) {
			this("rejected", id, reason, retryMs);
		}

	}

}
