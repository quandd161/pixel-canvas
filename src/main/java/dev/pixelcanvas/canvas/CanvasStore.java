package dev.pixelcanvas.canvas;

import java.util.Arrays;
import java.util.List;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import static java.nio.charset.StandardCharsets.UTF_8;

/** The canvas in Redis: a single string with 4 bits per pixel, plus a write counter. */
@Component
public class CanvasStore {

	@SuppressWarnings("rawtypes")
	private static final RedisScript<List> PLACE = RedisScript.of(new ClassPathResource("redis/place-pixel.lua"),
			List.class);

	private final StringRedisTemplate redis;

	private final CanvasProperties properties;

	private final String canvasKey;

	private final String seqKey;

	private final String cooldownKeyPrefix;

	CanvasStore(StringRedisTemplate redis, CanvasProperties properties) {
		this.redis = redis;
		this.properties = properties;
		this.canvasKey = properties.keyPrefix() + ":pixels";
		this.seqKey = properties.keyPrefix() + ":seq";
		this.cooldownKeyPrefix = properties.keyPrefix() + ":cooldown:";
	}

	/** The caller has already checked that the position and colour are in range. */
	public PlaceResult place(String userId, int index, int color) {
		List<?> reply = redis.execute(PLACE, List.of(canvasKey, seqKey, cooldownKeyPrefix + userId),
				Integer.toString(index), Integer.toString(color), Long.toString(properties.cooldown().toMillis()));
		long value = ((Number) reply.get(1)).longValue();
		return ((Number) reply.get(0)).intValue() == 1 ? new PlaceResult.Placed(value)
				: new PlaceResult.CoolingDown(value);
	}

	/** The packed canvas: 4 bits per pixel, the even position in the high half of each byte. */
	public byte[] snapshot() {
		byte[] pixels = redis
			.execute((RedisCallback<byte[]>) connection -> connection.stringCommands().get(canvasKey.getBytes(UTF_8)));
		// Redis only grows the string up to the last pixel written, so pad the rest with colour 0.
		return pixels == null ? new byte[properties.snapshotBytes()]
				: Arrays.copyOf(pixels, properties.snapshotBytes());
	}

}
