package dev.pixelcanvas.canvas;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
class PixelTopicConfig {

	/**
	 * The log is the canvas: it is kept forever, so that everything else can be rebuilt from it. It
	 * has one partition, which gives all writes a single order. More partitions would not spread any
	 * load anyway, because every node reads everything.
	 */
	@Bean
	NewTopic pixelTopic(CanvasProperties canvas) {
		return TopicBuilder.name(canvas.topic()).partitions(1).config(TopicConfig.RETENTION_MS_CONFIG, "-1").build();
	}

}
