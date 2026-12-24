package dev.pixelcanvas;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;

/** Two complete applications that share their backing services, as behind a load balancer. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class TwoNodesTests {

	private static ConfigurableApplicationContext secondNode;

	@LocalServerPort
	int firstPort;

	@BeforeAll
	static void startSecondNode(@Autowired @Qualifier("redisContainer") GenericContainer<?> redis,
			@Autowired KafkaContainer kafka) {
		secondNode = new SpringApplicationBuilder(PixelCanvasApplication.class).run("--server.port=0",
				"--spring.data.redis.host=" + redis.getHost(),
				"--spring.data.redis.port=" + redis.getFirstMappedPort(),
				"--spring.kafka.bootstrap-servers=" + kafka.getBootstrapServers());
	}

	@AfterAll
	static void stopSecondNode() {
		if (secondNode != null) {
			secondNode.close();
		}
	}

	@Test
	void aPixelPaintedOnOneNodeReachesTheClientsOfBoth() throws Exception {
		try (TestClient first = new TestClient(firstPort); TestClient second = new TestClient(secondPort())) {
			first.next();
			second.next();

			first.place(100, 200, 3);
			first.awaitPixel(100, 200, 3);
			second.awaitPixel(100, 200, 3);

			second.place(101, 200, 4);
			first.awaitPixel(101, 200, 4);
		}
	}

	/** Without this, a client that loads a cached snapshot would miss the newest pixels. */
	@Test
	void aClientThatConnectsLaterIsSentTheRecentPixelsOfBothNodes() throws Exception {
		try (TestClient first = new TestClient(firstPort); TestClient second = new TestClient(secondPort())) {
			first.next();
			second.next();
			first.place(400, 400, 5);
			second.place(401, 400, 6);
			first.awaitPixels(new TestClient.Pixel(400, 400, 5), new TestClient.Pixel(401, 400, 6));
		}
		try (TestClient late = new TestClient(firstPort)) {
			late.awaitPixels(new TestClient.Pixel(400, 400, 5), new TestClient.Pixel(401, 400, 6));
		}
	}

	@Test
	void switchingToAnotherNodeDoesNotAvoidTheCooldown() throws Exception {
		String uid = "moves-between-nodes";
		try (TestClient first = new TestClient(firstPort, uid); TestClient second = new TestClient(secondPort(), uid)) {
			first.next();
			second.next();

			first.place(300, 300, 1);
			first.awaitPixel(300, 300, 1);
			second.place(301, 300, 1);

			assertThat(second.next().path("reason").asString()).isEqualTo("cooldown");
		}
	}

	private static int secondPort() {
		return secondNode.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
	}

}
