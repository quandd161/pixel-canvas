package dev.pixelcanvas.canvas;

import java.nio.ByteBuffer;
import java.util.concurrent.ExecutionException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/** Appends pixels to the log. A pixel counts as painted once it is there. */
@Component
public class PixelPublisher {

	private static final Logger log = LoggerFactory.getLogger(PixelPublisher.class);

	private final KafkaTemplate<byte[], byte[]> kafka;

	private final String topic;

	private volatile boolean failing;

	PixelPublisher(KafkaTemplate<byte[], byte[]> kafka, CanvasProperties canvas) {
		this.kafka = kafka;
		this.topic = canvas.topic();
	}

	/**
	 * Blocks until Kafka has the pixel or gives up, so call it on a virtual thread. After false the
	 * pixel may still show up in rare cases: when Kafka stored it but its answer got lost. Then
	 * {@link CanvasReplica#hasRecent} finds it.
	 * @param id chosen by the client, or null
	 */
	public boolean publish(PixelEvent event, Long id) {
		try {
			byte[] key = id == null ? null : ByteBuffer.allocate(Long.BYTES).putLong(id).array();
			kafka.send(topic, key, event.toBytes()).get();
			failing = false;
			return true;
		}
		catch (ExecutionException | KafkaException ex) {
			// Log the first failure only: during an outage every pixel fails.
			if (!failing) {
				failing = true;
				log.warn("Cannot write pixels to Kafka: {}", ex.toString());
			}
			return false;
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

}
