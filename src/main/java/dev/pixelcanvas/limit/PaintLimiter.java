package dev.pixelcanvas.limit;

import java.io.IOException;
import java.util.List;

import dev.pixelcanvas.canvas.CanvasProperties;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import static java.nio.charset.StandardCharsets.UTF_8;

/** How often a user and an address may paint, counted in Redis for all nodes together. */
@Component
@SuppressWarnings("rawtypes")
public class PaintLimiter {

	public enum Outcome {

		ALLOWED, USER_COOLDOWN, ADDRESS_LIMIT

	}

	/** @param retryMs when to try again; 0 if allowed */
	public record Decision(Outcome outcome, long retryMs) {
	}

	private final StringRedisTemplate redis;

	private final RedisScript<List> limitScript;

	private final RedisScript<Long> refundScript;

	private final String keyPrefix;

	private final String cooldownMs;

	private final String intervalMs;

	private final String burst;

	PaintLimiter(StringRedisTemplate redis, CanvasProperties canvas, LimitProperties limits) throws IOException {
		this.redis = redis;
		this.limitScript = RedisScript.of(read("redis/paint-limit.lua"), List.class);
		this.refundScript = RedisScript.of(read("redis/paint-refund.lua"), Long.class);
		this.keyPrefix = canvas.keyPrefix();
		this.cooldownMs = Long.toString(canvas.cooldown().toMillis());
		this.intervalMs = Long.toString(limits.perIp() ? limits.ipInterval().toMillis() : 0);
		this.burst = Integer.toString(limits.ipBurst());
	}

	/** The text, not the resource: for a resource, Spring checks the file on disk on every call. */
	private static String read(String path) throws IOException {
		return new ClassPathResource(path).getContentAsString(UTF_8);
	}

	/** Counts one pixel for the user and the address, unless one of them has to wait. */
	public Decision tryPaint(String userId, String address) {
		List<?> reply = redis.execute(limitScript, keys(userId, address), cooldownMs, intervalMs, burst);
		return new Decision(Outcome.values()[((Number) reply.get(0)).intValue()], ((Number) reply.get(1)).longValue());
	}

	/** Gives the turn back after a pixel was allowed but could not be painted. */
	public void refund(String userId, String address) {
		redis.execute(refundScript, keys(userId, address), intervalMs);
	}

	private List<String> keys(String userId, String address) {
		return List.of(keyPrefix + ":cooldown:" + userId, keyPrefix + ":address:" + address);
	}

}
