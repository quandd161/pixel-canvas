package dev.pixelcanvas.canvas;

import java.io.IOException;
import java.time.Duration;

import dev.pixelcanvas.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class CheckpointStoreTests {

	@Autowired
	StringRedisTemplate redis;

	@Test
	void aSlowNodeCannotReplaceANewerCheckpoint() throws IOException {
		CheckpointStore store = new CheckpointStore(redis, new CanvasProperties("checkpoint-test", 4, 1, Duration.ZERO,
				Duration.ZERO, Duration.ZERO, Duration.ZERO, Duration.ZERO, 1, Duration.ZERO, 1));
		assertThat(store.load().nextOffset()).isZero();
		byte[] newer = { (byte) 0xF0, 0x0F };

		assertThat(store.save(new Checkpoint(newer, new int[] { 7 }, 100))).isTrue();
		assertThat(store.save(new Checkpoint(new byte[2], new int[1], 99))).isFalse();

		assertThat(store.load().nextOffset()).isEqualTo(100);
		assertThat(store.load().pixels()).isEqualTo(newer);
		assertThat(store.load().heat()).containsExactly(7);
	}

}
