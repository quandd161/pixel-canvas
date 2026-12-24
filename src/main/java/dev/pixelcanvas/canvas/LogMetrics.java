package dev.pixelcanvas.canvas;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.common.TopicPartitionInfo;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * How well the log is protected, as Kafka reports it. The usual exporter for Kafka stops answering
 * while a broker is dead, which is exactly when this matters.
 */
@Component
class LogMetrics implements DisposableBean {

	private record State(int leader, int replicas, int inSync) {
	}

	/** Zero copies, not "no value": an alert must not stay silent because Kafka does. */
	private static final State UNKNOWN = new State(-1, 0, 0);

	private final Admin admin;

	private final String topic;

	private volatile State state = UNKNOWN;

	LogMetrics(KafkaAdmin kafka, CanvasProperties canvas, MeterRegistry meters) {
		Map<String, Object> settings = new HashMap<>(kafka.getConfigurationProperties());
		settings.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 1000);
		settings.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 3000);
		this.admin = Admin.create(settings);
		this.topic = canvas.topic();
		Gauge.builder("canvas.log.leader", () -> state.leader()).register(meters);
		Gauge.builder("canvas.log.replicas", () -> state.replicas()).register(meters);
		Gauge.builder("canvas.log.replicas.in.sync", () -> state.inSync()).register(meters);
	}

	/** At a fixed rate, for the same reason as {@link CanvasReplica#saveCheckpoint()}. */
	@Scheduled(fixedRate = 5000)
	void refresh() throws InterruptedException {
		try {
			TopicPartitionInfo partition = admin.describeTopics(List.of(topic))
				.allTopicNames()
				.get()
				.get(topic)
				.partitions()
				.getFirst();
			state = new State(partition.leader() == null ? -1 : partition.leader().id(), partition.replicas().size(),
					partition.isr().size());
		}
		catch (ExecutionException ex) {
			state = UNKNOWN;
		}
	}

	@Override
	public void destroy() {
		admin.close();
	}

}
