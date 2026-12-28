package dev.pixelcanvas.canvas;

import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The ids of the pixels painted in the last while, oldest first. A client that got no answer sends its
 * pixel again, and this tells whether the first attempt made it into the log after all.
 */
class RecentIds {

	private final long keepMs;

	private final Map<Long, Long> paintedAt = new LinkedHashMap<>();

	RecentIds(Duration keep) {
		this.keepMs = keep.toMillis();
	}

	synchronized void add(long id, long time, long now) {
		paintedAt.putIfAbsent(id, time);
		Iterator<Long> times = paintedAt.values().iterator();
		while (times.hasNext() && times.next() < now - keepMs) {
			times.remove();
		}
	}

	synchronized boolean contains(long id) {
		return paintedAt.containsKey(id);
	}

}
