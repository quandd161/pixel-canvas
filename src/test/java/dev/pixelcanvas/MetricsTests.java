package dev.pixelcanvas;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;

/** The dashboard and the alerts in monitoring/ depend on these names. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class MetricsTests {

	@Autowired
	@Qualifier("redisContainer")
	GenericContainer<?> redis;

	@Autowired
	KafkaContainer kafka;

	@Test
	void timesPaintingAndTheLogButNotThePixelsReadAtStartup() throws Exception {
		try (ExtraNode node = node(); TestClient client = new TestClient(node.port())) {
			client.next();
			client.place(1, 1, 5);
			client.awaitPixel(1, 1, 5);
			client.place(2, 1, 5);
			assertThat(client.next().path("reason").asString()).isEqualTo("cooldown");

			assertThat(metrics(node)).contains("canvas_place_seconds_count{result=\"placed\"} 1")
				.contains("canvas_place_seconds_count{result=\"cooldown\"} 1")
				.contains("canvas_place_seconds_bucket{result=\"placed\",le=")
				.contains("canvas_log_delay_seconds_count 1")
				.contains("canvas_log_delay_seconds_bucket{le=")
				.contains("canvas_clients 1.0")
				.contains("canvas_frames_sent_total")
				.contains("canvas_frame_pixels_sum")
				.contains("canvas_clients_dropped_total")
				.contains("canvas_log_leader 1.0")
				.contains("canvas_log_replicas 1.0")
				.contains("canvas_log_replicas_in_sync 1.0");
		}

		try (ExtraNode node = node()) {
			assertThat(metrics(node)).as("after a restart").contains("canvas_log_delay_seconds_count 0");
		}
	}

	private static String metrics(ExtraNode node) throws Exception {
		try (HttpClient http = HttpClient.newHttpClient()) {
			return http
				.send(HttpRequest.newBuilder(URI.create("http://localhost:" + node.port() + "/actuator/prometheus"))
					.build(), HttpResponse.BodyHandlers.ofString())
				.body();
		}
	}

	private ExtraNode node() {
		return new ExtraNode(redis, kafka, "--canvas.key-prefix=metrics", "--canvas.cooldown=1m");
	}

}
