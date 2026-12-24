package dev.pixelcanvas.canvas;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.ReturnType;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Keeps the newest checkpoint in Redis. It only saves a starting node from reading the whole log: if
 * it is lost, everything is rebuilt from the log.
 */
@Component
class CheckpointStore {

	/**
	 * Part of the key. Change it with the content of a checkpoint: during an upgrade, nodes of both
	 * versions run at once, and they must not mix their data.
	 */
	private static final String VERSION = "2";

	private final StringRedisTemplate redis;

	private final CanvasProperties canvas;

	private final byte[] key;

	private final byte[] saveScript;

	CheckpointStore(StringRedisTemplate redis, CanvasProperties canvas) throws IOException {
		this.redis = redis;
		this.canvas = canvas;
		this.key = (canvas.keyPrefix() + ":checkpoint:" + VERSION).getBytes(UTF_8);
		this.saveScript = new ClassPathResource("redis/save-checkpoint.lua").getContentAsByteArray();
	}

	/** The newest checkpoint, or an empty canvas at the start of the log. */
	Checkpoint load() {
		List<byte[]> values = redis.execute((RedisCallback<List<byte[]>>) connection -> connection.hashCommands()
			.hMGet(key, "offset".getBytes(UTF_8), "pixels".getBytes(UTF_8), "heat".getBytes(UTF_8)));
		byte[] offset = values.get(0);
		byte[] pixels = values.get(1);
		byte[] heat = values.get(2);
		// The sizes differ after the canvas was resized. The log still has everything.
		if (offset == null || pixels.length != canvas.snapshotBytes()
				|| heat.length != canvas.heatBlocks() * Integer.BYTES) {
			return Checkpoint.empty(canvas);
		}
		int[] counts = new int[canvas.heatBlocks()];
		ByteBuffer.wrap(heat).asIntBuffer().get(counts);
		return new Checkpoint(pixels, counts, Long.parseLong(new String(offset, UTF_8)));
	}

	/** Returns false if Redis already has one that is as new or newer. */
	boolean save(Checkpoint checkpoint) {
		byte[] offset = Long.toString(checkpoint.nextOffset()).getBytes(UTF_8);
		ByteBuffer heat = ByteBuffer.allocate(checkpoint.heat().length * Integer.BYTES);
		heat.asIntBuffer().put(checkpoint.heat());
		Long saved = redis.execute((RedisCallback<Long>) connection -> connection.scriptingCommands()
			.eval(saveScript, ReturnType.INTEGER, 1, key, offset, checkpoint.pixels(), heat.array()));
		return saved != null && saved == 1;
	}

	void delete() {
		redis.execute((RedisCallback<Long>) connection -> connection.keyCommands().del(key));
	}

}
