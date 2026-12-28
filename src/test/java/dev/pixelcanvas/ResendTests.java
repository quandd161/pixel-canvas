package dev.pixelcanvas;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.IntegerSerializer;
import org.apache.kafka.common.serialization.LongSerializer;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;

/** A client that got no answer sends the same pixel again, possibly to another node. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class ResendTests {

	private static final long LARGEST_ID = (1L << 53) - 1; // that JavaScript can count to

	@LocalServerPort
	int port;

	@Autowired
	@Qualifier("redisContainer")
	GenericContainer<?> redis;

	@Autowired
	KafkaContainer kafka;

	@Test
	void aPixelIsConfirmedOnceItIsInTheLog() throws Exception {
		try (TestClient client = new TestClient(port)) {
			assertThat(client.next().path("resendMs").asLong()).isEqualTo(30_000);
			client.send(""); // only a sign of life, so it gets no answer
			client.place(600, 600, 3, LARGEST_ID);
			assertConfirmed(client, LARGEST_ID);

			client.place(601, 600, 3, 7);
			JsonNode refused = client.next();
			assertThat(refused.path("reason").asString()).isEqualTo("cooldown");
			assertThat(refused.path("id").asLong()).isEqualTo(7);
		}
	}

	/** Painting it again would cover what somebody else painted there in the meantime. */
	@Test
	void sendingAPixelAgainDoesNotPaintItAgain() throws Exception {
		String uid = "sends-it-twice";
		try (ExtraNode node = node(); TestClient client = new TestClient(node.port(), uid);
				TestClient other = new TestClient(node.port())) {
			client.next();
			other.next();
			client.place(5, 5, 1, 42);
			assertConfirmed(client, 42);
			other.place(5, 5, 2, 43);
			assertConfirmed(other, 43);
			other.awaitPixel(5, 5, 2);

			client.place(5, 5, 1, 42);
			assertConfirmed(client, 42);
			assertPaintedTwiceInAll(node);
		}

		// Another node, which starts from a checkpoint that already contains both pixels.
		try (ExtraNode node = node(); TestClient client = new TestClient(node.port(), uid)) {
			client.next();
			client.place(5, 5, 1, 42);
			assertConfirmed(client, 42);
			assertPaintedTwiceInAll(node);
		}
	}

	/** It gets there twice when a node cannot see yet that another one has already written it. */
	@Test
	void aPixelThatIsInTheLogTwiceIsPaintedOnce() throws Exception {
		try (ExtraNode node = new ExtraNode(redis, kafka, "--canvas.key-prefix=twice", "--canvas.cooldown=0s")) {
			try (KafkaProducer<Long, Integer> log = new KafkaProducer<>(
					Map.of("bootstrap.servers", kafka.getBootstrapServers()), new LongSerializer(),
					new IntegerSerializer())) {
				int at = 5 * TestClient.WIDTH + 5;
				log.send(new ProducerRecord<>("twice-pixels", 42L, at << 4 | 1));
				log.send(new ProducerRecord<>("twice-pixels", 43L, at << 4 | 2));
				log.send(new ProducerRecord<>("twice-pixels", 42L, at << 4 | 1));
				log.send(new ProducerRecord<>("twice-pixels", 44L, 7)).get();
			}
			assertSecondOneIsSkipped(node);
		}
		// Rebuilds the canvas from the log alone.
		redis.execInContainer("redis-cli", "del", "twice:checkpoint:2");
		try (ExtraNode node = new ExtraNode(redis, kafka, "--canvas.key-prefix=twice", "--canvas.cooldown=0s")) {
			assertSecondOneIsSkipped(node);
		}
	}

	private static void assertSecondOneIsSkipped(ExtraNode node) throws Exception {
		for (int i = 0; ExtraNode.colorAt(node.port(), 0, 0) != 7; i++) {
			assertThat(i).as("tries").isLessThan(50);
			Thread.sleep(100);
		}
		assertThat(ExtraNode.colorAt(node.port(), 5, 5)).isEqualTo(2);
		JsonMapper json = new JsonMapper();
		assertThat(json.readTree(get(node, "/api/heatmap")).path("counts").get(0).asInt()).isEqualTo(3);
		String id = json.readTree(get(node, "/api/history")).path("id").asString();
		assertThat(get(node, "/api/history/" + id + "/0")).hasSize(8 + 3 * 7);
	}

	private static byte[] get(ExtraNode node, String path) throws Exception {
		try (HttpClient http = HttpClient.newHttpClient()) {
			return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + node.port() + path)).build(),
					HttpResponse.BodyHandlers.ofByteArray())
				.body();
		}
	}

	private static void assertConfirmed(TestClient client, long id) throws Exception {
		JsonNode answer = client.next();
		assertThat(answer.path("type").asString()).as("%s", answer).isEqualTo("placed");
		assertThat(answer.path("id").asLong()).isEqualTo(id);
	}

	private static void assertPaintedTwiceInAll(ExtraNode node) throws Exception {
		Thread.sleep(200); // a third one would need a moment to arrive
		assertThat(ExtraNode.colorAt(node.port(), 5, 5)).isEqualTo(2);
		try (HttpClient http = HttpClient.newHttpClient()) {
			String overview = http
				.send(HttpRequest.newBuilder(URI.create("http://localhost:" + node.port() + "/api/history")).build(),
						HttpResponse.BodyHandlers.ofString())
				.body();
			assertThat(new JsonMapper().readTree(overview).path("pixels").asLong()).isEqualTo(2);
		}
	}

	private ExtraNode node() {
		return new ExtraNode(redis, kafka, "--canvas.key-prefix=resend", "--canvas.cooldown=0s");
	}

}
