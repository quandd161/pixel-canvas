package dev.pixelcanvas.events;

import dev.pixelcanvas.canvas.CanvasProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/** Tells all nodes, this one included, about a pixel. */
@Component
public class PixelPublisher {

	private static final Logger log = LoggerFactory.getLogger(PixelPublisher.class);

	private final KafkaTemplate<byte[], byte[]> kafka;

	private final String topic;

	private final Counter failed;

	PixelPublisher(KafkaTemplate<byte[], byte[]> kafka, CanvasProperties canvas, MeterRegistry meters) {
		this.kafka = kafka;
		this.topic = canvas.topic();
		this.failed = meters.counter("canvas.publish.failed");
	}

	/**
	 * Does not wait for Kafka. If publishing fails, the pixel is on the canvas in Redis but clients
	 * see it only when they load the next snapshot.
	 */
	public void publish(PixelEvent event) {
		try {
			kafka.send(topic, event.toBytes()).whenComplete((result, ex) -> {
				if (ex != null) {
					failed(event, ex);
				}
			});
		}
		catch (KafkaException ex) {
			failed(event, ex);
		}
	}

	private void failed(PixelEvent event, Throwable ex) {
		failed.increment();
		log.warn("Publishing {} failed: {}", event, ex.toString());
	}

}
