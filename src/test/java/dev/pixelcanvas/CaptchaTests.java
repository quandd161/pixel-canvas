package dev.pixelcanvas;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class CaptchaTests {

	private static final String USER = "user-0001";

	private static final JsonMapper json = new JsonMapper();

	@LocalServerPort
	int portWithoutCaptcha;

	@Autowired
	@Qualifier("redisContainer")
	GenericContainer<?> redis;

	@Autowired
	KafkaContainer kafka;

	/** Stands in for Turnstile: a token is genuine if it starts with "good". */
	private HttpServer turnstile;

	private volatile String brokenAnswer;

	@BeforeEach
	void startTurnstile() throws Exception {
		turnstile = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
		turnstile.createContext("/", exchange -> {
			JsonNode request = json.readTree(exchange.getRequestBody().readAllBytes());
			String answer = brokenAnswer != null ? brokenAnswer
					: !request.path("secret").asString().equals("secret") ? refusal("invalid-input-secret")
							: request.path("response").asString().startsWith("good") ? "{\"success\":true,\"error-codes\":[]}"
									: refusal("invalid-input-response");
			exchange.sendResponseHeaders(200, answer.length());
			exchange.getResponseBody().write(answer.getBytes());
			exchange.close();
		});
		turnstile.start();
	}

	@AfterEach
	void stopTurnstile() {
		turnstile.stop(0);
	}

	@Test
	void onlyWhoSolvedACaptchaCanPaint() throws Exception {
		try (ExtraNode node = node(); TestClient client = new TestClient(node.port(), USER);
				TestClient other = new TestClient(node.port(), "user-0002")) {
			assertThat(client.next().path("captchaSiteKey").asString()).isEqualTo("site");
			other.next();
			client.place(1, 1, 5);
			assertRefused(client);

			String pass = json.readTree(solve(node.port(), USER, "good-1").body()).path("pass").asString();

			// The refused attempt did not cost the user the turn.
			client.place(1, 1, 5, pass);
			client.awaitPixel(1, 1, 5);

			other.place(2, 1, 5, pass); // of another user
			assertRefused(other);
			long later = Long.parseLong(pass.substring(0, pass.indexOf('.'))) + 1;
			for (String forged : new String[] { "", ".", "x", later + pass.substring(pass.indexOf('.')), later + "." }) {
				client.place(3, 1, 5, forged);
				assertRefused(client);
			}
		}
	}

	@Test
	void aPassExpires() throws Exception {
		try (ExtraNode node = node("secret", "300ms");
				TestClient client = new TestClient(node.port(), USER)) {
			client.next();
			String pass = json.readTree(solve(node.port(), USER, "good-2").body()).path("pass").asString();
			Thread.sleep(400);
			client.place(1, 2, 5, pass);
			assertRefused(client);
		}
	}

	@Test
	void aTokenGivesOnlyOnePassAndOnlyIfItIsGenuine() throws Exception {
		try (ExtraNode node = node()) {
			assertThat(solve(node.port(), USER, "good-3").statusCode()).isEqualTo(200);
			assertThat(solve(node.port(), "user-0002", "good-3").statusCode()).as("used before").isEqualTo(403);
			assertThat(solve(node.port(), USER, "invented").statusCode()).isEqualTo(403);
			assertThat(solve(node.port(), USER, "").statusCode()).isEqualTo(400);
			assertThat(solve(node.port(), USER, "x".repeat(2049)).statusCode()).isEqualTo(400);
		}
	}

	/** Otherwise people would be told that they failed, and nobody would look for the real reason. */
	@Test
	void problemsWithTurnstileAreNotBlamedOnTheUser() throws Exception {
		try (ExtraNode node = node("wrong", "1h")) {
			assertThat(solve(node.port(), USER, "good-4").statusCode()).as("wrong secret").isEqualTo(503);
			brokenAnswer = "<html>";
			assertThat(solve(node.port(), USER, "good-4").statusCode()).as("not JSON").isEqualTo(503);
			turnstile.stop(0);
			assertThat(solve(node.port(), USER, "good-4").statusCode()).as("not reachable").isEqualTo(503);
		}
	}

	@Test
	void withoutKeysNobodyIsAsked() throws Exception {
		try (TestClient client = new TestClient(portWithoutCaptcha)) {
			assertThat(client.next().path("captchaSiteKey").isNull()).isTrue();
			client.place(700, 700, 5);
			client.awaitPixel(700, 700, 5);
			assertThat(solve(portWithoutCaptcha, USER, "good-5").statusCode()).isEqualTo(404);
		}
	}

	private static void assertRefused(TestClient client) throws Exception {
		assertThat(client.next().path("reason").asString()).isEqualTo("captcha");
	}

	private static String refusal(String error) {
		return "{\"success\":false,\"error-codes\":[\"" + error + "\"]}";
	}

	private static HttpResponse<String> solve(int port, String uid, String token) throws Exception {
		try (HttpClient http = HttpClient.newHttpClient()) {
			return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/captcha"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString("{\"uid\":\"" + uid + "\",\"token\":\"" + token + "\"}"))
				.build(), HttpResponse.BodyHandlers.ofString());
		}
	}

	private ExtraNode node() {
		return node("secret", "1h");
	}

	private ExtraNode node(String secret, String passValid) {
		return new ExtraNode(redis, kafka, "--canvas.key-prefix=captcha", "--canvas.captcha.site-key=site",
				"--canvas.captcha.secret-key=" + secret, "--canvas.captcha.pass-valid=" + passValid,
				"--canvas.captcha.verify-url=http://localhost:" + turnstile.getAddress().getPort() + "/");
	}

}
