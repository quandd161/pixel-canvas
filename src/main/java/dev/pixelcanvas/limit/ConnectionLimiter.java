package dev.pixelcanvas.limit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

/** Counts the open connections of each address to this node. */
@Component
public class ConnectionLimiter {

	private final Map<String, Integer> open = new ConcurrentHashMap<>();

	private final int limit;

	ConnectionLimiter(LimitProperties limits) {
		this.limit = limits.perIp() ? limits.connectionsPerIp() : Integer.MAX_VALUE;
	}

	/** Returns false if the address has too many. Otherwise call {@link #release} at the end. */
	public boolean tryAcquire(String address) {
		if (open.merge(address, 1, Integer::sum) <= limit) {
			return true;
		}
		release(address);
		return false;
	}

	public void release(String address) {
		open.computeIfPresent(address, (key, count) -> count == 1 ? null : count - 1);
	}

}
