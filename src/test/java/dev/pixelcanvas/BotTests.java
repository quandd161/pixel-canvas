package dev.pixelcanvas;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.web.socket.CloseStatus;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class BotTests {

	@LocalServerPort
	int port;

	@Autowired
	@Qualifier("redisContainer")
	GenericContainer<?> redis;

	@Autowired
	KafkaContainer kafka;

	@Test
	void inventingUsersDoesNotHelpFromOneAddress() throws Exception {
		try (ExtraNode node = nodeWithLimits("bot-users", "--canvas.limits.ip-burst=2",
				"--canvas.limits.ip-interval=1m")) {
			for (int i = 0; i < 2; i++) {
				try (TestClient bot = new TestClient(node.port())) {
					bot.next();
					bot.place(i, 0, 1);
					bot.awaitPixel(i, 0, 1);
				}
			}
			// The third pretends to come through a proxy from somewhere else.
			try (TestClient bot = TestClient.forwardedFor(node.port(), "203.0.113.7")) {
				bot.next();
				bot.place(2, 0, 1);
				var refused = bot.next();
				assertThat(refused.path("reason").asString()).isEqualTo("address-limit");
				assertThat(refused.path("retryMs").asLong()).isPositive();
			}
		}
	}

	@Test
	void behindAProxyTheAddressComesFromItsHeader() throws Exception {
		try (ExtraNode node = nodeWithLimits("bot-proxy", "--canvas.limits.ip-burst=1", "--canvas.limits.ip-interval=1m",
				"--server.forward-headers-strategy=native")) {
			for (int i = 0; i < 2; i++) {
				try (TestClient client = TestClient.forwardedFor(node.port(), "203.0.113." + i)) {
					client.next();
					client.place(i, 0, 1);
					client.awaitPixel(i, 0, 1);
				}
			}
		}
	}

	@Test
	void oneAddressCannotOpenEndlessConnections() throws Exception {
		try (ExtraNode node = nodeWithLimits("bot-connections", "--canvas.limits.connections-per-ip=2");
				TestClient first = new TestClient(node.port())) {
			first.next();
			try (TestClient second = new TestClient(node.port()); TestClient third = new TestClient(node.port())) {
				second.next();
				assertRefused(third);
			}
			Thread.sleep(200);
			try (TestClient later = new TestClient(node.port())) {
				assertThat(later.next().path("type").asString()).as("after others left").isEqualTo("hello");
			}
		}
	}

	@RepeatedTest(20) // closing competes with the answers that are still being sent
	void aConnectionThatFloodsIsClosed() throws Exception {
		try (TestClient bot = new TestClient(port)) {
			bot.next();
			for (int i = 0; i < 21; i++) {
				bot.send("flood");
			}
			assertRefused(bot);
		}
	}

	private static void assertRefused(TestClient client) throws InterruptedException {
		CloseStatus status = client.closed.poll(5, TimeUnit.SECONDS);
		assertThat(status).as("closed within 5s").isNotNull();
		assertThat(status.getCode()).isEqualTo(CloseStatus.POLICY_VIOLATION.getCode());
	}

	private ExtraNode nodeWithLimits(String canvas, String... args) {
		String[] all = new String[args.length + 2];
		all[0] = "--canvas.key-prefix=" + canvas;
		all[1] = "--canvas.limits.per-ip=true";
		System.arraycopy(args, 0, all, 2, args.length);
		return new ExtraNode(redis, kafka, all);
	}

}
