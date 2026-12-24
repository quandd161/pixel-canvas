package dev.pixelcanvas;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** What still works, and what recovers, when Redis or Kafka fails. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class FailureTests {

	@LocalServerPort
	int port;

	@Autowired
	@Qualifier("redisContainer")
	GenericContainer<?> redis;

	@Autowired
	KafkaContainer kafka;

	@Autowired
	StringRedisTemplate redisTemplate;

	@Test
	void aNewNodeRebuildsTheCanvasFromTheLogAfterRedisLostEverything() throws Exception {
		try (TestClient client = new TestClient(port)) {
			client.next();
			client.place(500, 500, 9);
			client.awaitPixel(500, 500, 9);
		}
		redisTemplate.execute((RedisCallback<Void>) connection -> {
			connection.serverCommands().flushAll();
			return null;
		});

		try (ExtraNode node = new ExtraNode(redis, kafka)) {
			assertThat(ExtraNode.colorAt(node.port(), 500, 500)).isEqualTo(9);
		}
	}

	@Test
	void aNewNodeKeepsTheCheckpointWhenTheLogWasReplacedByAnEmptyOne() throws Exception {
		redisTemplate.opsForHash()
			.putAll("replaced:checkpoint:2", Map.of("pixels", "\u0012" + "\0".repeat(499_999), "heat",
					"\0".repeat(40_000), "offset", "1000"));

		try (ExtraNode node = new ExtraNode(redis, kafka, "--canvas.key-prefix=replaced");
				TestClient client = new TestClient(node.port())) {
			client.next();
			client.place(2, 0, 3);
			client.awaitPixel(2, 0, 3);

			assertThat(ExtraNode.colorAt(node.port(), 0, 0)).isEqualTo(1);
			assertThat(ExtraNode.colorAt(node.port(), 1, 0)).isEqualTo(2);
			assertThat(ExtraNode.colorAt(node.port(), 2, 0)).isEqualTo(3);
		}
		assertThat(redisTemplate.opsForHash().get("replaced:checkpoint:2", "offset")).as("saved on shutdown").isEqualTo("1");
	}

	@Test
	void withoutRedisTheCanvasStaysVisibleButPaintingIsRefused() throws Exception {
		try (TestClient client = new TestClient(port)) {
			client.next();
			client.place(510, 500, 7);
			client.awaitPixel(510, 500, 7);
			pause(redis);
			try {
				assertThat(ExtraNode.colorAt(port, 510, 500)).isEqualTo(7);
				client.place(511, 500, 7);
				assertThat(client.next().path("reason").asString()).isEqualTo("unavailable");
			}
			finally {
				unpause(redis);
			}
		}
	}

	@Test
	void withoutKafkaPaintingIsRefusedAndDoesNotCostTheUserTheTurn() throws Exception {
		try (TestClient client = new TestClient(port)) {
			client.next();
			pause(kafka);
			try {
				client.place(520, 500, 8);
				assertThat(client.next().path("reason").asString()).isEqualTo("unavailable");
			}
			finally {
				unpause(kafka);
			}
			client.place(521, 500, 8);
			client.awaitPixel(521, 500, 8);
		}
	}

	private static void pause(GenericContainer<?> container) {
		container.getDockerClient().pauseContainerCmd(container.getContainerId()).exec();
	}

	private static void unpause(GenericContainer<?> container) {
		container.getDockerClient().unpauseContainerCmd(container.getContainerId()).exec();
	}

}
