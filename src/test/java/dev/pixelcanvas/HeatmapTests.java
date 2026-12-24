package dev.pixelcanvas;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class HeatmapTests {

	@Autowired
	@Qualifier("redisContainer")
	GenericContainer<?> redis;

	@Autowired
	KafkaContainer kafka;

	@Autowired
	StringRedisTemplate redisTemplate;

	@Test
	void countsEachPixelExactlyOnceAlsoAfterARestart() throws Exception {
		try (ExtraNode node = node(); TestClient client = new TestClient(node.port())) {
			client.next();
			client.place(0, 0, 1);
			client.place(0, 0, 2);
			client.place(9, 9, 3);
			client.place(995, 10, 4);
			client.awaitPixel(995, 10, 4);
			assertCounts(node);
		}

		// The next node starts from the checkpoint, but reads the last seconds of the log again.
		assertThat(redisTemplate.hasKey("heat:checkpoint:2")).isTrue();
		try (ExtraNode node = node()) {
			assertCounts(node);
		}

		redisTemplate.delete("heat:checkpoint:2");
		try (ExtraNode node = node()) {
			assertCounts(node);
		}
	}

	private static void assertCounts(ExtraNode node) throws Exception {
		JsonNode heatmap = get(node.port());
		assertThat(heatmap.path("blockSize").asInt()).isEqualTo(10);
		assertThat(heatmap.path("columns").asInt()).isEqualTo(100);
		JsonNode counts = heatmap.path("counts");
		assertThat(counts.size()).isEqualTo(10_000);
		assertThat(counts.get(0).asInt()).as("top left block").isEqualTo(3);
		assertThat(counts.get(199).asInt()).as("last block of the second row").isEqualTo(1);
		assertThat(counts.valueStream().mapToInt(JsonNode::asInt).sum()).isEqualTo(4);
	}

	private static JsonNode get(int port) throws Exception {
		try (HttpClient http = HttpClient.newHttpClient()) {
			return new JsonMapper().readTree(http
				.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/heatmap")).build(),
						HttpResponse.BodyHandlers.ofString())
				.body());
		}
	}

	private ExtraNode node() {
		return new ExtraNode(redis, kafka, "--canvas.key-prefix=heat", "--canvas.cooldown=0s");
	}

}
