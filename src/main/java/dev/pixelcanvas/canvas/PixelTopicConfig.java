package dev.pixelcanvas.canvas;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
class PixelTopicConfig {

	/**
	 * The log is the canvas: it is kept forever, so that everything else can be rebuilt from it. It
	 * has one partition, which gives all writes a single order. More partitions would not spread any
	 * load anyway, because every node reads everything.
	 * <p>
	 * A write counts only once more than half of the replicas have it. So of three brokers, one can fail
	 * without losing a pixel, and painting goes on after a short pause.
	 */
	@Bean
	NewTopic pixelTopic(CanvasProperties canvas, @Value("${canvas.log-replicas}") int replicas) {
		return TopicBuilder.name(canvas.topic())
			.partitions(1)
			.replicas(replicas)
			.config(TopicConfig.RETENTION_MS_CONFIG, "-1")
			.config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, Integer.toString(replicas / 2 + 1))
			.build();
	}

}
