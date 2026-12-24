package dev.pixelcanvas.limit;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Limits for everyone behind one address. They have to leave room for people who share one, such as a
 * school or a mobile network.
 *
 * @param perIp false switches these limits off, for load tests from a single machine
 * @param ipInterval on average one address may paint one pixel per interval
 * @param ipBurst how many pixels an address may paint at once after a quiet time
 * @param connectionsPerIp open connections of one address to one node
 */
@ConfigurationProperties("canvas.limits")
public record LimitProperties(boolean perIp, Duration ipInterval, int ipBurst, int connectionsPerIp) {
}
