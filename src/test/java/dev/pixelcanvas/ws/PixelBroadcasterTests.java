package dev.pixelcanvas.ws;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import dev.pixelcanvas.canvas.CanvasProperties;
import dev.pixelcanvas.canvas.PixelEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

class PixelBroadcasterTests {

	private static final int QUEUE_FRAMES = 3;

	private static final int LAST_INDEX = 1_048_575;

	private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

	private PixelBroadcaster broadcaster = broadcaster(Duration.ofMinutes(1), Duration.ofMinutes(1));

	private record Pixel(int index, int color) {
	}

	@Test
	void sendsAllWaitingPixelsInOneFrameWithThreeBytesEach() throws Exception {
		BlockingQueue<List<Pixel>> frames = connect("a");
		broadcaster.onPixel(new PixelEvent(0, 0));
		broadcaster.onPixel(new PixelEvent(70_000, 9));
		broadcaster.onPixel(new PixelEvent(LAST_INDEX, 15));

		broadcaster.flush();
		broadcaster.flush(); // nothing new, so no second frame

		assertThat(next(frames)).containsExactly(new Pixel(0, 0), new Pixel(70_000, 9), new Pixel(LAST_INDEX, 15));
		assertThat(frames.poll(200, TimeUnit.MILLISECONDS)).isNull();
	}

	@Test
	void sendsOnlyTheLastOfSeveralWritesToOnePosition() throws Exception {
		BlockingQueue<List<Pixel>> frames = connect("a");
		broadcaster.onPixel(new PixelEvent(5, 1));
		broadcaster.onPixel(new PixelEvent(6, 2));
		broadcaster.onPixel(new PixelEvent(5, 3));
		broadcaster.flush();
		assertThat(next(frames)).containsExactlyInAnyOrder(new Pixel(5, 3), new Pixel(6, 2));
	}

	@Test
	void aNewClientFirstReceivesTheRecentPixelsInOrder() throws Exception {
		broadcaster.onPixel(new PixelEvent(1, 1));
		broadcaster.flush();
		broadcaster.onPixel(new PixelEvent(1, 2));
		broadcaster.flush();

		BlockingQueue<List<Pixel>> frames = connect("late");
		broadcaster.onPixel(new PixelEvent(3, 3));
		broadcaster.flush();

		assertThat(next(frames)).containsExactly(new Pixel(1, 1), new Pixel(1, 2));
		assertThat(next(frames)).containsExactly(new Pixel(3, 3));
	}

	@Test
	void pixelsOlderThanTheReplayPeriodAreNotRepeated() throws Exception {
		broadcaster = broadcaster(Duration.ofMillis(20), Duration.ofMinutes(1));
		broadcaster.onPixel(new PixelEvent(1, 1));
		broadcaster.flush();
		Thread.sleep(50);

		assertThat(connect("late").poll(200, TimeUnit.MILLISECONDS)).isNull();
	}

	@Test
	void clientsReceiveAnEmptyFrameOnlyWhenNobodyPaintsForAWhile() throws Exception {
		broadcaster = broadcaster(Duration.ofMinutes(1), Duration.ofMillis(300));
		BlockingQueue<List<Pixel>> frames = connect("a");
		broadcaster.onPixel(new PixelEvent(1, 1));
		broadcaster.flush();
		broadcaster.flush(); // too early
		Thread.sleep(350);
		broadcaster.flush();
		broadcaster.flush(); // too early again

		assertThat(next(frames)).containsExactly(new Pixel(1, 1));
		assertThat(next(frames)).isEmpty();
		assertThat(frames.poll(200, TimeUnit.MILLISECONDS)).isNull();
	}

	@Test
	void everyClientReceivesTheWholeFrame() throws Exception {
		List<BlockingQueue<List<Pixel>>> clients = new ArrayList<>();
		for (int i = 0; i < 50; i++) {
			clients.add(connect("client-" + i));
		}

		broadcaster.onPixel(new PixelEvent(1, 1));
		broadcaster.onPixel(new PixelEvent(2, 2));
		broadcaster.flush();

		for (BlockingQueue<List<Pixel>> frames : clients) {
			assertThat(next(frames)).containsExactly(new Pixel(1, 1), new Pixel(2, 2));
		}
	}

	@Test
	void aStuckClientIsDroppedWithoutDelayingTheOthers() throws Exception {
		CountDownLatch never = new CountDownLatch(1);
		WebSocketSession stuck = session("stuck");
		willAnswer(call -> {
			never.await();
			return null;
		}).given(stuck).sendMessage(any());
		broadcaster.add(stuck, new TextMessage("hello"));
		BlockingQueue<List<Pixel>> healthy = connect("healthy");

		// The stuck client holds one message in its blocked write and QUEUE_FRAMES in its queue.
		for (int i = 0; i < QUEUE_FRAMES + 2; i++) {
			broadcaster.onPixel(new PixelEvent(i, 1));
			broadcaster.flush();
			assertThat(next(healthy)).containsExactly(new Pixel(i, 1));
		}

		verify(stuck, timeout(1000)).close(CloseStatus.SESSION_NOT_RELIABLE);
		assertThat(meters.get("canvas.clients.dropped").counter().count()).isEqualTo(1);
		assertThat(meters.get("canvas.clients").gauge().value()).isEqualTo(1);
	}

	private PixelBroadcaster broadcaster(Duration replay, Duration heartbeat) {
		return new PixelBroadcaster(
				new CanvasProperties("test", 1024, 1024, Duration.ZERO, Duration.ZERO, replay, Duration.ZERO, Duration.ZERO, 1,
						heartbeat, QUEUE_FRAMES), meters);
	}

	/** Connects a client that, like a real session, consumes the buffer of each message it sends. */
	private BlockingQueue<List<Pixel>> connect(String id) throws Exception {
		BlockingQueue<List<Pixel>> frames = new LinkedBlockingQueue<>();
		CountDownLatch hello = new CountDownLatch(1);
		WebSocketSession session = session(id);
		willAnswer(call -> {
			if (call.getArgument(0) instanceof BinaryMessage message) {
				frames.add(decode(message.getPayload()));
			}
			else {
				hello.countDown();
			}
			return null;
		}).given(session).sendMessage(any());
		broadcaster.add(session, new TextMessage("hello"));
		assertThat(hello.await(1, TimeUnit.SECONDS)).as("hello sent first").isTrue();
		return frames;
	}

	private static List<Pixel> decode(ByteBuffer frame) {
		List<Pixel> pixels = new ArrayList<>();
		while (frame.hasRemaining()) {
			int packed = (frame.get() & 0xFF) << 16 | (frame.get() & 0xFF) << 8 | frame.get() & 0xFF;
			pixels.add(new Pixel(packed >> 4, packed & 0xF));
		}
		return pixels;
	}

	private static WebSocketSession session(String id) {
		WebSocketSession session = mock(WebSocketSession.class);
		given(session.getId()).willReturn(id);
		return session;
	}

	private static List<Pixel> next(BlockingQueue<List<Pixel>> frames) throws InterruptedException {
		List<Pixel> frame = frames.poll(1, TimeUnit.SECONDS);
		assertThat(frame).as("a frame within 1s").isNotNull();
		return frame;
	}

}
