package dev.pixelcanvas.canvas;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndTimestamp;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.ContainerProperties.AckMode;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.MessageListener;
import org.springframework.kafka.support.TopicPartitionOffset;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * This node's copy of the canvas, built by reading the log. Every node reads the whole log directly,
 * not in a consumer group: a group would split the pixels between the nodes.
 * <p>
 * It starts before the web server, and starting blocks until the copy has caught up with the log. So
 * a node never serves an old canvas.
 */
@Component
public class CanvasReplica implements SmartLifecycle {

	private static final Logger log = LoggerFactory.getLogger(CanvasReplica.class);

	private static final Duration KAFKA_TIMEOUT = Duration.ofSeconds(10);

	private final ConsumerFactory<byte[], byte[]> consumers;

	private final CheckpointStore checkpoints;

	private final PixelListener listener;

	private final CanvasProperties properties;

	private final TopicPartition partition;

	private volatile KafkaMessageListenerContainer<byte[], byte[]> container;

	/** Guarded by this, like nextOffset. */
	private byte[] pixels;

	/** How often each block was painted. */
	private int[] heat;

	/**
	 * Pixels before this offset are already in heat. Reading a pixel again does no harm to the canvas,
	 * but it would be counted twice.
	 */
	private long countFrom;

	private long nextOffset;

	private volatile long savedOffset;

	private final RecentIds recentIds;

	/** From painting a pixel, on any node, until this node has it. The clocks of the nodes must agree. */
	private final Timer delay;

	CanvasReplica(ConsumerFactory<byte[], byte[]> consumers, CheckpointStore checkpoints, PixelListener listener,
			CanvasProperties properties, MeterRegistry meters) {
		this.consumers = consumers;
		this.checkpoints = checkpoints;
		this.listener = listener;
		this.properties = properties;
		this.partition = new TopicPartition(properties.topic(), 0);
		this.recentIds = new RecentIds(properties.rememberIds());
		this.delay = Timer.builder("canvas.log.delay")
			.publishPercentileHistogram()
			.maximumExpectedValue(Duration.ofSeconds(10))
			.register(meters);
	}

	/** The packed canvas: 4 bits per pixel, the even position in the high half of each byte. */
	public synchronized byte[] snapshot() {
		return pixels.clone();
	}

	/** Whether the log has a pixel with this id, as far as this node has read it. */
	public boolean hasRecent(long id) {
		return recentIds.contains(id);
	}

	synchronized int[] heat() {
		return heat.clone();
	}

	/** How many pixels this node has read from the log. */
	synchronized long logLength() {
		return nextOffset;
	}

	@Override
	public void start() {
		long started = System.nanoTime();
		// Read the last while again, even if the checkpoint is newer: the first clients of this node need
		// the pixels of the replay period, and may ask about older ones that they got no answer for.
		long now = System.currentTimeMillis();
		long replayFrom = now - properties.replay().toMillis();
		long rereadFrom = Math.min(replayFrom, now - properties.rememberIds().toMillis());
		Checkpoint checkpoint = loadCheckpoint();
		long end;
		long from;
		try (Consumer<byte[], byte[]> consumer = consumers.createConsumer()) {
			end = consumer.endOffsets(Set.of(partition), KAFKA_TIMEOUT).get(partition);
			long begin = consumer.beginningOffsets(Set.of(partition), KAFKA_TIMEOUT).get(partition);
			OffsetAndTimestamp recent = consumer.offsetsForTimes(Map.of(partition, rereadFrom), KAFKA_TIMEOUT)
				.get(partition);
			if (checkpoint.nextOffset() > end) {
				log.warn("The checkpoint is ahead of the log, so the log is a new one. Starting from its beginning.");
				checkpoints.delete();
				checkpoint = new Checkpoint(checkpoint.pixels(), checkpoint.heat(), 0);
			}
			from = Math.max(begin, Math.min(checkpoint.nextOffset(), recent == null ? end : recent.offset()));
		}
		synchronized (this) {
			pixels = checkpoint.pixels();
			heat = checkpoint.heat();
			countFrom = checkpoint.nextOffset();
			nextOffset = from;
			savedOffset = checkpoint.nextOffset();
		}

		ContainerProperties settings = new ContainerProperties(
				new TopicPartitionOffset(partition.topic(), partition.partition(), from));
		settings.setAckMode(AckMode.MANUAL); // and never acknowledge: the checkpoint has the offset
		settings.setMessageListener((MessageListener<byte[], byte[]>) record -> apply(record, replayFrom, end));
		container = new KafkaMessageListenerContainer<>(consumers, settings);
		container.start();
		awaitOffset(end);
		log.info("Canvas ready after reading {} pixels in {} ms", end - from,
				Duration.ofNanos(System.nanoTime() - started).toMillis());
	}

	private Checkpoint loadCheckpoint() {
		try {
			return checkpoints.load();
		}
		catch (DataAccessException ex) {
			log.warn("No checkpoint, rebuilding the canvas from the log: {}", ex.toString());
			return Checkpoint.empty(properties);
		}
	}

	private void apply(ConsumerRecord<byte[], byte[]> record, long replayFrom, long liveFrom) {
		PixelEvent pixel = PixelEvent.fromBytes(record.value());
		synchronized (this) {
			if (record.offset() < nextOffset) {
				return;
			}
			nextOffset = record.offset() + 1;
			notifyAll();
			// A pixel can be in the log twice: while Kafka replaces a broker, nobody can read what it wrote
			// last, so another node that is asked again does not know yet. Every node skips the second one.
			if (record.key() != null
					&& !recentIds.add(ByteBuffer.wrap(record.key()).getLong(), record.timestamp())) {
				return;
			}
			if (pixel.index() < properties.pixels()) { // the canvas may have been larger once
				int at = pixel.index() / 2;
				pixels[at] = (byte) (pixel.index() % 2 == 0 ? pixel.color() << 4 | pixels[at] & 0x0F
						: pixels[at] & 0xF0 | pixel.color());
				if (record.offset() >= countFrom) {
					heat[properties.heatBlockOf(pixel.index())]++;
				}
			}
		}
		if (record.offset() >= liveFrom) { // the ones before were painted while this node was not running
			delay.record(Math.max(0, System.currentTimeMillis() - record.timestamp()), TimeUnit.MILLISECONDS);
		}
		// While rebuilding from the log, clients are only interested in the most recent part.
		if (record.timestamp() >= replayFrom && pixel.index() < properties.pixels()) {
			listener.onPixel(pixel);
		}
	}

	private synchronized void awaitOffset(long end) {
		long deadline = System.nanoTime() + properties.startupTimeout().toNanos();
		try {
			while (nextOffset < end) {
				long remaining = Duration.ofNanos(deadline - System.nanoTime()).toMillis();
				if (remaining <= 0) {
					throw new IllegalStateException(
							"Read the log only up to %d of %d within the startup timeout".formatted(nextOffset, end));
				}
				wait(remaining);
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while reading the log", ex);
		}
	}

	/**
	 * A fixed rate gives this a thread of its own. With a fixed delay it would share one with sending
	 * frames, and an unreachable Redis would hold those up.
	 */
	@Scheduled(fixedRateString = "${canvas.checkpoint-interval}")
	void saveCheckpoint() {
		Checkpoint checkpoint;
		synchronized (this) {
			if (!isRunning() || nextOffset <= savedOffset) {
				return;
			}
			checkpoint = new Checkpoint(pixels.clone(), heat.clone(), nextOffset);
		}
		try {
			checkpoints.save(checkpoint);
			savedOffset = checkpoint.nextOffset();
		}
		catch (DataAccessException ex) {
			log.warn("Saving a checkpoint failed: {}", ex.toString());
		}
	}

	@Override
	public void stop() {
		saveCheckpoint();
		container.stop();
	}

	@Override
	public boolean isRunning() {
		return container != null && container.isRunning();
	}

	@Override
	public int getPhase() {
		return WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE - 1;
	}

}
