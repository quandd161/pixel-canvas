package dev.pixelcanvas;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import dev.pixelcanvas.TestClient.Pixel;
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

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class HistoryTests {

	@Test
	void servesTheLogInOrderAndLetsFullChunksBeCachedForever(@Autowired @Qualifier("redisContainer") GenericContainer<?> redis,
			@Autowired KafkaContainer kafka) throws Exception {
		long before = System.currentTimeMillis();
		try (ExtraNode node = new ExtraNode(redis, kafka, "--canvas.key-prefix=history", "--canvas.cooldown=0s",
				"--canvas.history-chunk-size=2"); TestClient client = new TestClient(node.port())) {
			client.next();
			JsonNode empty = overview(node);
			assertThat(empty.path("pixels").asLong()).isZero();
			assertThat(empty.path("chunkSize").asInt()).isEqualTo(2);
			String chunks = "/" + empty.path("id").asString() + "/";
			client.place(1, 0, 5);
			client.place(1, 0, 6);
			client.place(999, 999, 15);
			client.awaitPixel(999, 999, 15);

			assertThat(overview(node).path("pixels").asLong()).isEqualTo(3);
			HttpResponse<byte[]> full = get(node, chunks + "0");
			assertThat(pixels(full, before)).containsExactly(new Pixel(1, 0, 5), new Pixel(1, 0, 6));
			assertThat(full.headers().firstValue("Cache-Control").orElseThrow()).contains("immutable");
			HttpResponse<byte[]> growing = get(node, chunks + "1");
			assertThat(pixels(growing, before)).containsExactly(new Pixel(999, 999, 15));
			assertThat(growing.headers().firstValue("Cache-Control").orElseThrow()).isEqualTo("max-age=1, public");
			assertThat(get(node, chunks + "2").statusCode()).isEqualTo(404);
			assertThat(get(node, chunks + "-1").statusCode()).isEqualTo(404);
			assertThat(get(node, "/another-canvas-2/0").statusCode()).isEqualTo(404);
		}
	}

	private static JsonNode overview(ExtraNode node) throws Exception {
		return new JsonMapper().readTree(get(node, "").body());
	}

	private static List<Pixel> pixels(HttpResponse<byte[]> response, long notBefore) {
		ByteBuffer chunk = ByteBuffer.wrap(response.body());
		long time = chunk.getLong();
		assertThat(time).isBetween(notBefore, System.currentTimeMillis());
		int count = chunk.remaining() / 7;
		List<Pixel> pixels = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			int packed = (chunk.get() & 0xFF) << 16 | (chunk.getShort() & 0xFFFF);
			pixels.add(new Pixel((packed >> 4) % TestClient.WIDTH, (packed >> 4) / TestClient.WIDTH, packed & 0xF));
		}
		for (int i = 0; i < count; i++) {
			assertThat(chunk.getInt()).as("tenths of a second since the first pixel").isBetween(0, 100);
		}
		return pixels;
	}

	private static HttpResponse<byte[]> get(ExtraNode node, String path) throws Exception {
		try (HttpClient http = HttpClient.newHttpClient()) {
			return http.send(
					HttpRequest.newBuilder(URI.create("http://localhost:" + node.port() + "/api/history" + path)).build(),
					HttpResponse.BodyHandlers.ofByteArray());
		}
	}

}
