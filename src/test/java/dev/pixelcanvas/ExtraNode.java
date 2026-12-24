package dev.pixelcanvas;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.stream.Stream;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;

import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** Another complete application on the same Redis and Kafka as the one under test. */
class ExtraNode implements AutoCloseable {

	private final ConfigurableApplicationContext context;

	ExtraNode(GenericContainer<?> redis, KafkaContainer kafka, String... args) {
		String[] all = Stream.concat(Stream.of("--server.port=0", "--spring.data.redis.host=" + redis.getHost(),
				"--spring.data.redis.port=" + redis.getFirstMappedPort(),
				"--spring.kafka.bootstrap-servers=" + kafka.getBootstrapServers()), Stream.of(args))
			.toArray(String[]::new);
		this.context = new SpringApplicationBuilder(PixelCanvasApplication.class).run(all);
	}

	int port() {
		return context.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
	}

	static int colorAt(int port, int x, int y) throws Exception {
		try (HttpClient http = HttpClient.newHttpClient()) {
			byte[] canvas = http
				.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/canvas")).build(),
						HttpResponse.BodyHandlers.ofByteArray())
				.body();
			int index = y * TestClient.WIDTH + x;
			return index % 2 == 0 ? (canvas[index / 2] >> 4) & 0xF : canvas[index / 2] & 0xF;
		}
	}

	@Override
	public void close() {
		context.close();
	}

}
