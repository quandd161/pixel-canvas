package dev.pixelcanvas.ws;

import java.io.IOException;
import java.util.regex.Pattern;

import dev.pixelcanvas.canvas.CanvasProperties;
import dev.pixelcanvas.canvas.CanvasStore;
import dev.pixelcanvas.canvas.PlaceResult;
import dev.pixelcanvas.events.PixelEvent;
import dev.pixelcanvas.events.PixelPublisher;
import dev.pixelcanvas.ws.Messages.Hello;
import dev.pixelcanvas.ws.Messages.Place;
import dev.pixelcanvas.ws.Messages.Rejected;
import io.micrometer.core.instrument.MeterRegistry;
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

	private static final String CLIENT = "client";

	private static final int COLORS = 16;

	private final CanvasProperties properties;

	private final CanvasStore store;

	private final PixelPublisher publisher;

	private final PixelBroadcaster broadcaster;

	private final JsonMapper json;

	private final MeterRegistry meters;

	CanvasWebSocketHandler(CanvasProperties properties, CanvasStore store, PixelPublisher publisher,
			PixelBroadcaster broadcaster, JsonMapper json, MeterRegistry meters) {
		this.properties = properties;
		this.store = store;
		this.publisher = publisher;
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
		session.getAttributes().put(USER, userId);
		Hello hello = new Hello(properties.width(), properties.height(), properties.cooldown().toMillis());
		session.getAttributes().put(CLIENT, broadcaster.add(session, message(hello)));
	}

	@Override
	protected void handleTextMessage(WebSocketSession session, TextMessage message) {
		CanvasClient client = (CanvasClient) session.getAttributes().get(CLIENT);
		if (client == null) {
			return;
		}
		Place place;
		try {
			place = json.readValue(message.getPayload(), Place.class);
		}
		catch (JacksonException ex) {
			reject(client, "invalid", 0);
			return;
		}
		if (place == null || place.x() < 0 || place.x() >= properties.width() || place.y() < 0
				|| place.y() >= properties.height() || place.color() < 0 || place.color() >= COLORS) {
			reject(client, "invalid", 0);
			return;
		}

		int index = properties.indexOf(place.x(), place.y());
		PlaceResult result;
		try {
			result = store.place((String) session.getAttributes().get(USER), index, place.color());
		}
		catch (DataAccessException ex) {
			log.warn("Redis failed while placing a pixel: {}", ex.toString());
			reject(client, "unavailable", 0);
			return;
		}
		switch (result) {
			case PlaceResult.CoolingDown(long retryMs) -> reject(client, "cooldown", retryMs);
			case PlaceResult.Placed(long seq) -> {
				count("placed");
				publisher.publish(new PixelEvent(index, place.color(), seq));
			}
		}
	}

	@Override
	public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
		broadcaster.remove(session);
	}

	private void reject(CanvasClient client, String reason, long retryMs) {
		count(reason);
		broadcaster.send(client, message(new Rejected(reason, retryMs)));
	}

	private TextMessage message(Object payload) {
		return new TextMessage(json.writeValueAsString(payload));
	}

	private void count(String result) {
		meters.counter("canvas.place", "result", result).increment();
	}

}
