package dev.pixelcanvas.canvas;

import java.util.concurrent.TimeUnit;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** The waiting time between two pixels of one user, shared by all nodes through Redis. */
@Component
public class Cooldown {

	private final StringRedisTemplate redis;

	private final CanvasProperties properties;

	Cooldown(StringRedisTemplate redis, CanvasProperties properties) {
		this.redis = redis;
		this.properties = properties;
	}

	/** Starts the cooldown and returns 0, or returns the remaining milliseconds of the current one. */
	public long tryStart(String userId) {
		if (properties.cooldown().isZero()
				|| Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key(userId), "1", properties.cooldown()))) {
			return 0;
		}
		Long remaining = redis.getExpire(key(userId), TimeUnit.MILLISECONDS);
		return remaining == null ? 1 : Math.max(1, remaining); // it may have ended in between
	}

	/** Gives the turn back after a pixel could not be painted. */
	public void cancel(String userId) {
		redis.delete(key(userId));
	}

	private String key(String userId) {
		return properties.keyPrefix() + ":cooldown:" + userId;
	}

}
