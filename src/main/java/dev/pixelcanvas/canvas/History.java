package dev.pixelcanvas.canvas;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TimeoutException;

import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.stereotype.Component;

/**
 * Reads the log in chunks of a fixed number of pixels, for playing back how the canvas was painted. A
 * full chunk never changes again, so it can be cached forever.
 */
@Component
class History {

	private static final int HEADER_BYTES = Long.BYTES;

	private static final int PACKED_BYTES = 3;

	private static final int BYTES_PER_PIXEL = PACKED_BYTES + Integer.BYTES;

	private static final int TIME_UNIT_MS = 100;

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	private final ConsumerFactory<byte[], byte[]> consumers;

	private final TopicPartition partition;

	private final int chunkSize;

	private final Properties settings = new Properties();

	private final KafkaAdmin admin;

	private volatile String id;

	History(ConsumerFactory<byte[], byte[]> consumers, KafkaAdmin admin, CanvasProperties properties) {
		this.consumers = consumers;
		this.admin = admin;
		this.partition = new TopicPartition(properties.topic(), 0);
		this.chunkSize = properties.historyChunkSize();
		this.settings.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, Integer.toString(chunkSize));
		// The consumer already asks for more while it hands out records, and closing it waits for that
		// answer. At the end of the log there is nothing more, so Kafka should not wait for it long.
		this.settings.put(ConsumerConfig.FETCH_MAX_WAIT_MS_CONFIG, "10");
	}

	/**
	 * Identifies this log and the way it is cut into chunks. It is part of the address of a chunk:
	 * otherwise a cache would go on serving the chunks of an earlier canvas.
	 */
	String id() {
		if (id == null) {
			id = admin.describeTopics(partition.topic()).get(partition.topic()).topicId() + "-" + chunkSize;
		}
		return id;
	}

	/**
	 * The pixels from {@code from} up to {@code to}, column by column in big-endian order:
	 * <ol>
	 * <li>8 bytes: time of the first pixel in milliseconds since 1970
	 * <li>3 bytes per pixel: position and colour, as in the WebSocket frames
	 * <li>4 bytes per pixel: time since the first pixel, in units of 100 ms
	 * </ol>
	 * Pixels that are in the log twice are left out the second time, like in {@link CanvasReplica}.
	 */
	byte[] read(long from, long to) {
		int capacity = Math.toIntExact(to - from);
		ByteBuffer packed = ByteBuffer.allocate(capacity * PACKED_BYTES);
		ByteBuffer times = ByteBuffer.allocate(capacity * Integer.BYTES);
		Set<ByteBuffer> ids = new HashSet<>();
		long firstTime = -1;
		long deadline = System.nanoTime() + TIMEOUT.toNanos();
		try (Consumer<byte[], byte[]> consumer = consumers.createConsumer(null, null, null, settings)) {
			consumer.assign(Set.of(partition));
			consumer.seek(partition, from);
			while (consumer.position(partition) < to) {
				Duration remaining = Duration.ofNanos(deadline - System.nanoTime());
				if (!remaining.isPositive()) {
					throw new TimeoutException("Reading the history took too long");
				}
				for (ConsumerRecord<byte[], byte[]> record : consumer.poll(remaining)) {
					if (record.offset() >= to) {
						break;
					}
					if (firstTime < 0) {
						firstTime = record.timestamp();
					}
					if (record.key() != null && !ids.add(ByteBuffer.wrap(record.key()))) {
						continue;
					}
					PixelEvent pixel = PixelEvent.fromBytes(record.value());
					int value = pixel.index() << 4 | pixel.color();
					packed.put((byte) (value >> 16)).putShort((short) value);
					// Nodes have slightly different clocks, so a later pixel can have an earlier time.
					times.putInt((int) Math.max(0, (record.timestamp() - firstTime) / TIME_UNIT_MS));
				}
			}
		}
		byte[] chunk = ByteBuffer.allocate(HEADER_BYTES + capacity * BYTES_PER_PIXEL)
			.putLong(firstTime)
			.put(packed.flip())
			.put(times.flip())
			.array();
		int pixels = packed.limit() / PACKED_BYTES;
		return pixels == capacity ? chunk : Arrays.copyOf(chunk, HEADER_BYTES + pixels * BYTES_PER_PIXEL);
	}

}
