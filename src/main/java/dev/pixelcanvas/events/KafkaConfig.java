package dev.pixelcanvas.events;

import org.apache.kafka.clients.admin.NewTopic;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.ContainerProperties.AckMode;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.MessageListener;
import org.springframework.kafka.support.TopicPartitionOffset;
import org.springframework.kafka.support.TopicPartitionOffset.SeekPosition;

@Configuration
class KafkaConfig {

	static final String TOPIC = "canvas-pixels";

	private static final int PARTITION = 0;

	/** One partition: every node reads everything, so more partitions would not spread any load. */
	@Bean
	NewTopic pixelTopic() {
		return TopicBuilder.name(TOPIC).partitions(1).build();
	}

	/**
	 * Reads the partition directly instead of joining a consumer group. A group would split the
	 * pixels between the nodes, while each node needs all of them. No offsets are stored either: a
	 * node that starts has no clients yet, and clients get everything older from the snapshot.
	 */
	@Bean
	KafkaMessageListenerContainer<byte[], byte[]> pixelListenerContainer(ConsumerFactory<byte[], byte[]> consumers,
			PixelListener listener) {
		ContainerProperties properties = new ContainerProperties(
				new TopicPartitionOffset(TOPIC, PARTITION, System.currentTimeMillis(), SeekPosition.TIMESTAMP));
		properties.setAckMode(AckMode.MANUAL); // and never acknowledge: nothing to commit
		properties.setMessageListener(
				(MessageListener<byte[], byte[]>) record -> listener.onPixel(PixelEvent.fromBytes(record.value())));
		return new KafkaMessageListenerContainer<>(consumers, properties);
	}

}
