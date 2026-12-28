package dev.pixelcanvas.canvas;

import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The ids of the pixels painted in the last while, oldest first. A client that got no answer sends its
 * pixel again, and this tells whether the first attempt made it into the log after all.
 * <p>
 * "The last while" ends at the newest pixel, not now. So nodes that read the same log at different times
 * agree about which pixels are in it twice.
 */
class RecentIds {

	private final long keepMs;

	private final Map<Long, Long> paintedAt = new LinkedHashMap<>();

	RecentIds(Duration keep) {
		this.keepMs = keep.toMillis();
	}

	/** Returns false if it was there already. */
	synchronized boolean add(long id, long time) {
		if (paintedAt.putIfAbsent(id, time) != null) {
			return false;
		}
		Iterator<Long> times = paintedAt.values().iterator();
		while (times.next() < time - keepMs) { // ends at the latest at the one just added
			times.remove();
		}
		return true;
	}

	synchronized boolean contains(long id) {
		return paintedAt.containsKey(id);
	}

}
