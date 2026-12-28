package dev.pixelcanvas.canvas;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RecentIdsTests {

	@Test
	void remembersAnIdOnlyForAWhile() {
		RecentIds ids = new RecentIds(Duration.ofSeconds(60));
		ids.add(1, 1_000);
		ids.add(2, 30_000);
		assertThat(ids.contains(1)).isTrue();

		ids.add(3, 62_000);

		assertThat(ids.contains(1)).isFalse();
		assertThat(ids.contains(2)).isTrue();
		assertThat(ids.contains(3)).isTrue();
	}

	@Test
	void tellsWhetherAnIdIsNew() {
		RecentIds ids = new RecentIds(Duration.ofSeconds(60));
		assertThat(ids.add(1, 1_000)).isTrue(); // long ago, as when the canvas is rebuilt from the log
		assertThat(ids.add(1, 5_000)).isFalse();
	}

}
