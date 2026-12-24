package dev.pixelcanvas.limit;

/**
 * Limits how fast one connection may send messages, in memory only. A flood ends here and does not
 * cost a call to Redis per message. Used by one thread at a time.
 */
public class MessageBudget {

	private static final int BURST = 20;

	private static final long NANOS_PER_MESSAGE = 200_000_000;

	private long fullAt = System.nanoTime();

	/** Returns false when the connection sends far more than a person can. */
	public boolean spend() {
		long now = System.nanoTime();
		long next = (fullAt - now > 0 ? fullAt : now) + NANOS_PER_MESSAGE;
		if (next - now > BURST * NANOS_PER_MESSAGE) {
			return false;
		}
		fullAt = next;
		return true;
	}

}
