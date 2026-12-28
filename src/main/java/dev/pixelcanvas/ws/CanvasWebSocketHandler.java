package dev.pixelcanvas.ws;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import dev.pixelcanvas.canvas.CanvasProperties;
import dev.pixelcanvas.canvas.CanvasReplica;
import dev.pixelcanvas.canvas.PixelEvent;
import dev.pixelcanvas.canvas.PixelPublisher;
import dev.pixelcanvas.captcha.CaptchaProperties;
import dev.pixelcanvas.captcha.HumanPass;
import dev.pixelcanvas.limit.ClientAddress;
import dev.pixelcanvas.limit.ConnectionLimiter;
import dev.pixelcanvas.limit.MessageBudget;
import dev.pixelcanvas.limit.PaintLimiter;
import dev.pixelcanvas.ws.Messages.Hello;
import dev.pixelcanvas.ws.Messages.Place;
import dev.pixelcanvas.ws.Messages.Placed;
import dev.pixelcanvas.ws.Messages.Rejected;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;

@Component
class CanvasWebSocketHandler extends TextWebSocketHandler {

	private static final Logger log = LoggerFactory.getLogger(CanvasWebSocketHandler.class);

	private static final Pattern USER_ID = Pattern.compile("[A-Za-z0-9-]{8,64}");

	private static final String USER = "user";

	private static final String ADDRESS = "address";

	private static final String BUDGET = "budget";

	private static final String CLIENT = "client";

	private static final int COLORS = 16;

	private final CanvasProperties properties;

	private final CaptchaProperties captcha;

	private final HumanPass passes;

	private final ConnectionLimiter connections;

	private final PaintLimiter limiter;

	private final PixelPublisher publisher;

	private final CanvasReplica replica;

	private final PixelBroadcaster broadcaster;

	private final JsonMapper json;

	private final MeterRegistry meters;

	CanvasWebSocketHandler(CanvasProperties properties, CaptchaProperties captcha, HumanPass passes,
			ConnectionLimiter connections, PaintLimiter limiter, PixelPublisher publisher, CanvasReplica replica,
			PixelBroadcaster broadcaster, JsonMapper json, MeterRegistry meters) {
		this.properties = properties;
		this.captcha = captcha;
		this.passes = passes;
		this.connections = connections;
		this.limiter = limiter;
		this.publisher = publisher;
		this.replica = replica;
		this.broadcaster = broadcaster;
		this.json = json;
		this.meters = meters;
	}

	@Override
	public void afterConnectionEstablished(WebSocketSession session) throws IOException {
		String userId = UriComponentsBuilder.fromUri(session.getUri()).build().getQueryParams().getFirst("uid");
		if (userId == null || !USER_ID.matcher(userId).matches()) {
			session.close(CloseStatus.POLICY_VIOLATION.withReason("missing or invalid uid"));
			return;
		}
		String address = ClientAddress.key(session.getRemoteAddress());
		if (!connections.tryAcquire(address)) {
			countRefusedClient("too-many-connections");
			session.close(CloseStatus.POLICY_VIOLATION.withReason("too many connections"));
			return;
		}
		session.getAttributes().put(ADDRESS, address);
		session.getAttributes().put(BUDGET, new MessageBudget());
		session.getAttributes().put(USER, userId);
		Hello hello = new Hello(properties.width(), properties.height(), properties.cooldown().toMillis(),
				properties.heartbeat().toMillis(), properties.resend().toMillis(),
				captcha.enabled() ? captcha.siteKey() : null);
		session.getAttributes().put(CLIENT, broadcaster.add(session, message(hello)));
	}

	@Override
	protected void handleTextMessage(WebSocketSession session, TextMessage message) {
		CanvasClient client = (CanvasClient) session.getAttributes().get(CLIENT);
		if (client == null) {
			return;
		}
		if (!((MessageBudget) session.getAttributes().get(BUDGET)).spend()) {
			countRefusedClient("flood");
			session.getAttributes().remove(CLIENT); // ignore everything it still sends
			client.closeInOrder(CloseStatus.POLICY_VIOLATION.withReason("too many messages"));
			return;
		}
		if (message.getPayloadLength() == 0) { // a waiting client finds out whether its connection still works
			return;
		}
		long startedAt = System.nanoTime();
		Place place;
		try {
			place = json.readValue(message.getPayload(), Place.class);
		}
		catch (JacksonException ex) {
			reject(client, null, "invalid", 0, startedAt);
			return;
		}
		if (place == null || place.x() < 0 || place.x() >= properties.width() || place.y() < 0
				|| place.y() >= properties.height() || place.color() < 0 || place.color() >= COLORS) {
			reject(client, place == null ? null : place.id(), "invalid", 0, startedAt);
			return;
		}
		Long id = place.id();
		if (id != null && replica.hasRecent(id)) { // only the answer to it got lost
			confirm(client, id, "repeated", startedAt);
			return;
		}

		String userId = (String) session.getAttributes().get(USER);
		if (!passes.allows(userId, place.pass())) {
			reject(client, id, "captcha", 0, startedAt);
			return;
		}
		String address = (String) session.getAttributes().get(ADDRESS);
		try {
			PaintLimiter.Decision decision = limiter.tryPaint(userId, address);
			switch (decision.outcome()) {
				case USER_COOLDOWN -> reject(client, id, "cooldown", decision.retryMs(), startedAt);
				case ADDRESS_LIMIT -> reject(client, id, "address-limit", decision.retryMs(), startedAt);
				case ALLOWED -> {
					if (publisher.publish(new PixelEvent(properties.indexOf(place.x(), place.y()), place.color()), id)) {
						confirm(client, id, "placed", startedAt);
					}
					else {
						reject(client, id, "unavailable", 0, startedAt);
						limiter.refund(userId, address);
					}
				}
			}
		}
		catch (DataAccessException ex) {
			log.debug("Redis failed while placing a pixel: {}", ex.toString());
			reject(client, id, "unavailable", 0, startedAt);
		}
	}

	@Override
	public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
		broadcaster.remove(session);
		String address = (String) session.getAttributes().remove(ADDRESS);
		if (address != null) {
			connections.release(address);
		}
	}

	private void confirm(CanvasClient client, Long id, String result, long startedAt) {
		recordPlace(result, startedAt);
		if (id != null) {
			broadcaster.send(client, message(new Placed(id)));
		}
	}

	private void reject(CanvasClient client, Long id, String reason, long retryMs, long startedAt) {
		recordPlace(reason, startedAt);
		broadcaster.send(client, message(new Rejected(id, reason, retryMs)));
	}

	private TextMessage message(Object payload) {
		return new TextMessage(json.writeValueAsString(payload));
	}

	/** How long the user waited for an answer. A histogram, because percentiles of nodes cannot be added up. */
	private void recordPlace(String result, long startedAt) {
		Timer.builder("canvas.place")
			.tag("result", result)
			.publishPercentileHistogram()
			.maximumExpectedValue(Duration.ofSeconds(10))
			.register(meters)
			.record(System.nanoTime() - startedAt, TimeUnit.NANOSECONDS);
	}

	private void countRefusedClient(String reason) {
		meters.counter("canvas.clients.refused", "reason", reason).increment();
	}

}
