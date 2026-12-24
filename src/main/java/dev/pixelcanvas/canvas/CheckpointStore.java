package dev.pixelcanvas.canvas;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.ReturnType;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Keeps the newest checkpoint in Redis. It only saves a starting node from reading the whole log: if
 * it is lost, the canvas is rebuilt from the log.
 */
@Component
class CheckpointStore {

	private final StringRedisTemplate redis;

	private final int size;

	private final byte[] pixelsKey;

	private final byte[] offsetKey;

	private final byte[] saveScript;

	CheckpointStore(StringRedisTemplate redis, CanvasProperties properties) throws IOException {
		this.redis = redis;
		this.size = properties.snapshotBytes();
		this.pixelsKey = (properties.keyPrefix() + ":pixels").getBytes(UTF_8);
		this.offsetKey = (properties.keyPrefix() + ":offset").getBytes(UTF_8);
		this.saveScript = new ClassPathResource("redis/save-checkpoint.lua").getContentAsByteArray();
	}

	/** The newest checkpoint, or an empty canvas at the start of the log. */
	Checkpoint load() {
		List<byte[]> values = redis
			.execute((RedisCallback<List<byte[]>>) connection -> connection.stringCommands().mGet(pixelsKey, offsetKey));
		byte[] pixels = values.get(0);
		byte[] offset = values.get(1);
		if (pixels == null || offset == null) {
			return new Checkpoint(new byte[size], 0);
		}
		return new Checkpoint(Arrays.copyOf(pixels, size), Long.parseLong(new String(offset, UTF_8)));
	}

	/** Returns false if Redis already has one that is as new or newer. */
	boolean save(Checkpoint checkpoint) {
		byte[] offset = Long.toString(checkpoint.nextOffset()).getBytes(UTF_8);
		Long saved = redis.execute((RedisCallback<Long>) connection -> connection.scriptingCommands()
			.eval(saveScript, ReturnType.INTEGER, 2, pixelsKey, offsetKey, checkpoint.pixels(), offset));
		return saved != null && saved == 1;
	}

	void delete() {
		redis.execute((RedisCallback<Long>) connection -> connection.keyCommands().del(pixelsKey, offsetKey));
	}

}
