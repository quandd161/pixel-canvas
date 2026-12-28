package dev.pixelcanvas.limit;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.UUID;

import dev.pixelcanvas.TestcontainersConfiguration;
import dev.pixelcanvas.canvas.CanvasProperties;
import dev.pixelcanvas.limit.PaintLimiter.Decision;
import dev.pixelcanvas.limit.PaintLimiter.Outcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class PaintLimiterTests {

	private static final Duration INTERVAL = Duration.ofMinutes(1);

	@Autowired
	StringRedisTemplate redis;

	private PaintLimiter limiter;

	@BeforeEach
	void createLimiter() throws IOException {
		limiter = limiter(INTERVAL);
	}

	@Test
	void anAddressMayPaintItsBurstAndThenHasToWait() {
		assertThat(paint("a", "1.1.1.1")).isEqualTo(Outcome.ALLOWED);
		assertThat(paint("b", "1.1.1.1")).isEqualTo(Outcome.ALLOWED);

		Decision third = limiter.tryPaint("c", "1.1.1.1");

		assertThat(third.outcome()).isEqualTo(Outcome.ADDRESS_LIMIT);
		assertThat(third.retryMs()).isBetween(INTERVAL.toMillis() - 5000, INTERVAL.toMillis());
		assertThat(paint("c", "2.2.2.2")).as("another address").isEqualTo(Outcome.ALLOWED);
	}

	@Test
	void anAddressRecoversOnePixelPerInterval() throws Exception {
		limiter = limiter(Duration.ofMillis(200));
		paint("a", "1.1.1.1");
		paint("b", "1.1.1.1");
		Decision refused = limiter.tryPaint("c", "1.1.1.1");
		assertThat(refused.outcome()).isEqualTo(Outcome.ADDRESS_LIMIT);

		Thread.sleep(refused.retryMs() + 5);

		assertThat(paint("c", "1.1.1.1")).isEqualTo(Outcome.ALLOWED);
		assertThat(paint("d", "1.1.1.1")).isEqualTo(Outcome.ADDRESS_LIMIT);
	}

	@Test
	void aRefusedPixelCountsAgainstNeitherLimit() {
		paint("a", "1.1.1.1");
		for (int i = 0; i < 5; i++) {
			assertThat(paint("a", "1.1.1.1")).isEqualTo(Outcome.USER_COOLDOWN);
		}
		assertThat(paint("b", "1.1.1.1")).as("the address has one pixel left").isEqualTo(Outcome.ALLOWED);
		assertThat(paint("c", "1.1.1.1")).isEqualTo(Outcome.ADDRESS_LIMIT);
		assertThat(paint("c", "3.3.3.3")).as("no cooldown was started").isEqualTo(Outcome.ALLOWED);
	}

	@Test
	void aRefundGivesBackBothTheCooldownAndTheShareOfTheAddress() {
		paint("a", "1.1.1.1");
		paint("b", "1.1.1.1");

		limiter.refund("b", "1.1.1.1");

		assertThat(paint("b", "1.1.1.1")).isEqualTo(Outcome.ALLOWED);
		assertThat(paint("c", "1.1.1.1")).isEqualTo(Outcome.ADDRESS_LIMIT);
	}

	@Test
	void allIpv6AddressesOfOneCustomerCountAsOne() {
		assertThat(key("2001:db8:1:2::1")).isEqualTo(key("2001:db8:1:2:ffff::9")).isNotEqualTo(key("2001:db8:1:3::1"));
		assertThat(key("203.0.113.7")).isEqualTo("203.0.113.7").isEqualTo(key("::ffff:203.0.113.7"));
	}

	private static String key(String ip) {
		return ClientAddress.key(new InetSocketAddress(ip, 1234));
	}

	private Outcome paint(String user, String address) {
		return limiter.tryPaint(user, address).outcome();
	}

	private PaintLimiter limiter(Duration interval) throws IOException {
		CanvasProperties canvas = new CanvasProperties("limits-" + UUID.randomUUID(), 4, 1, INTERVAL, Duration.ZERO,
				Duration.ZERO, Duration.ZERO, Duration.ZERO, 1, Duration.ZERO, 1);
		return new PaintLimiter(redis, canvas, new LimitProperties(true, interval, 2, 1));
	}

}
