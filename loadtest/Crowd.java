import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.StandardSocketOptions;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;

import static java.nio.charset.StandardCharsets.US_ASCII;

/**
 * Many people who watch while a few of them paint. See crowd.sh.
 * <p>
 * k6 runs JavaScript for every frame, and with 10,000 viewers it would need more CPU than the servers. This
 * does only what is needed: a few threads read all connections. It times every pixel at every viewer, and
 * counts them, so that a viewer who misses one is noticed.
 */
public class Crowd {

	static final int SIZE = 1000;

	static final int MAX_MS = 60_000;

	/** When the pixel at this position was painted; 0 if it was not painted while measuring. */
	static final AtomicLongArray paintedAt = new AtomicLongArray(1 << 20);

	static final AtomicInteger open = new AtomicInteger();

	static final AtomicInteger failed = new AtomicInteger();

	static final AtomicInteger confirmed = new AtomicInteger();

	static final AtomicInteger refused = new AtomicInteger();

	static volatile boolean closing;

	static final class Viewer {

		SocketChannel channel;

		boolean upgraded;

		boolean ready;

		byte[] rest = {}; // the start of a frame whose end has not arrived yet

		long seen;

	}

	static final class Loop extends Thread {

		final Selector selector = Selector.open();

		final List<Viewer> viewers = new ArrayList<>();

		final long[] latency = new long[MAX_MS + 1];

		final ByteBuffer buffer = ByteBuffer.allocateDirect(1 << 18);

		final InetSocketAddress server;

		final String host;

		Loop(InetSocketAddress server, String host) throws IOException {
			this.server = server;
			this.host = host;
		}

		/** Called by the main thread. */
		void connect(int number) throws IOException {
			Viewer viewer = new Viewer();
			viewer.channel = SocketChannel.open();
			viewer.channel.configureBlocking(false);
			viewer.channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
			viewer.channel.setOption(StandardSocketOptions.SO_LINGER, 0); // no TIME_WAIT that would block ports
			viewer.channel.connect(server);
			synchronized (viewers) {
				viewers.add(viewer);
			}
			viewer.channel.register(selector, SelectionKey.OP_CONNECT, viewer);
			selector.wakeup();
		}

		@Override
		public void run() {
			try {
				while (!closing) {
					selector.select(this::handle, 100);
				}
			}
			catch (IOException ex) {
				throw new IllegalStateException(ex);
			}
		}

		void handle(SelectionKey key) {
			Viewer viewer = (Viewer) key.attachment();
			try {
				if (key.isConnectable()) {
					viewer.channel.finishConnect();
					key.interestOps(SelectionKey.OP_READ);
					viewer.channel.write(ByteBuffer.wrap(("GET /ws?uid=crowd-" + Long.toHexString(ThreadLocalRandom.current().nextLong())
							+ " HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
							+ "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n").getBytes(US_ASCII)));
					return;
				}
				buffer.clear().put(viewer.rest);
				if (viewer.channel.read(buffer) < 0) {
					throw new IOException("closed by the server");
				}
				long now = System.nanoTime();
				buffer.flip();
				if (!viewer.upgraded && !skipResponse(viewer)) {
					return;
				}
				while (readFrame(viewer, now)) {
				}
				viewer.rest = new byte[buffer.remaining()];
				buffer.get(viewer.rest);
			}
			catch (IOException ex) {
				key.cancel();
				if (viewer.ready) {
					open.decrementAndGet();
				}
				if (failed.getAndIncrement() == 0) {
					System.err.println("First failed connection: " + ex);
				}
			}
		}

		boolean skipResponse(Viewer viewer) throws IOException {
			byte[] bytes = new byte[buffer.remaining()];
			buffer.get(0, bytes);
			String text = new String(bytes, US_ASCII);
			int end = text.indexOf("\r\n\r\n");
			if (end < 0) {
				viewer.rest = bytes;
				return false;
			}
			if (!text.startsWith("HTTP/1.1 101")) {
				throw new IOException(text.lines().findFirst().orElse(""));
			}
			buffer.position(end + 4);
			viewer.upgraded = true;
			return true;
		}

		boolean readFrame(Viewer viewer, long now) throws IOException {
			int at = buffer.position();
			int available = buffer.remaining();
			if (available < 2) {
				return false;
			}
			int opcode = buffer.get(at) & 0x0F;
			int length = buffer.get(at + 1) & 0x7F;
			int header = 2;
			if (length == 126) {
				if (available < 4) {
					return false;
				}
				length = buffer.getShort(at + 2) & 0xFFFF;
				header = 4;
			}
			else if (length == 127) {
				throw new IOException("a frame of more than 64 KB");
			}
			if (available < header + length) {
				return false;
			}
			int from = at + header;
			if (opcode == 2) {
				for (int i = from; i < from + length; i += 3) {
					int index = (buffer.get(i) & 0xFF) << 12 | (buffer.get(i + 1) & 0xFF) << 4 | (buffer.get(i + 2) & 0xFF) >> 4;
					long painted = paintedAt.get(index);
					if (painted != 0) {
						viewer.seen++;
						latency[(int) Math.min(MAX_MS, (now - painted) / 1_000_000)]++;
					}
				}
			}
			else if (opcode == 1) {
				byte[] text = new byte[length];
				buffer.get(from, text);
				String message = new String(text, US_ASCII);
				if (message.contains("\"hello\"")) {
					viewer.ready = true;
					open.incrementAndGet();
				}
				else {
					(message.contains("\"placed\"") ? confirmed : refused).incrementAndGet();
				}
			}
			else if (opcode == 8) {
				throw new IOException("closed by the server");
			}
			buffer.position(from + length);
			return true;
		}

	}

	static void paint(Viewer viewer, int index) throws IOException {
		byte[] text = "{\"id\":%d,\"x\":%d,\"y\":%d,\"color\":%d}"
			.formatted(ThreadLocalRandom.current().nextLong(1, 1L << 53), index % SIZE, index / SIZE, index % 15 + 1)
			.getBytes(US_ASCII);
		ByteBuffer frame = ByteBuffer.allocate(6 + text.length); // shorter than 126, with a mask of zeros
		frame.put((byte) 0x81).put((byte) (0x80 | text.length)).putInt(0).put(text).flip();
		paintedAt.set(index, System.nanoTime());
		viewer.channel.write(frame);
	}

	/** CPU time used so far, in microseconds. */
	static Map<String, Long> cpu(Map<String, Path> groups) throws IOException {
		Map<String, Long> used = new LinkedHashMap<>();
		for (var group : groups.entrySet()) {
			String usage = Files.readAllLines(group.getValue().resolve("cpu.stat")).getFirst();
			used.put(group.getKey(), Long.parseLong(usage.substring(usage.indexOf(' ') + 1)));
		}
		used.put("this tool", ProcessHandle.current().info().totalCpuDuration().orElseThrow().toNanos() / 1000);
		// user, nice, system, idle, iowait, irq, softirq in hundredths of a second, all cores together
		String[] all = Files.readAllLines(Path.of("/proc/stat")).getFirst().trim().split("\\s+");
		long busy = 0;
		for (int i : new int[] { 1, 2, 3, 6, 7 }) {
			busy += Long.parseLong(all[i]);
		}
		used.put("whole machine", busy * 10_000);
		return used;
	}

	/** Arguments: URL, connections, pixels per second, seconds to measure, then name=cgroup directory of services. */
	public static void main(String[] args) throws Exception {
		URI url = URI.create(args[0]);
		int connections = Integer.parseInt(args[1]);
		int pixelsPerSecond = Integer.parseInt(args[2]);
		int seconds = Integer.parseInt(args[3]);
		Map<String, Path> groups = new LinkedHashMap<>();
		for (int i = 4; i < args.length; i++) {
			String[] group = args[i].split("=", 2);
			groups.put(group[0], Path.of(group[1]));
		}

		Loop[] loops = new Loop[2];
		for (int i = 0; i < loops.length; i++) {
			loops[i] = new Loop(new InetSocketAddress(url.getHost(), url.getPort() < 0 ? 80 : url.getPort()), url.getAuthority());
			loops[i].setDaemon(true);
			loops[i].start();
		}
		long started = System.nanoTime();
		int perSecond = Integer.parseInt(System.getenv().getOrDefault("CONNECT_PER_SEC", "1000"));
		for (int i = 0; i < connections; i++) {
			loops[i % loops.length].connect(i);
			long early = started + (i + 1L) * 1_000_000_000L / perSecond - System.nanoTime();
			if (early > 0) {
				Thread.sleep(early / 1_000_000, (int) (early % 1_000_000));
			}
		}
		for (int i = 0; i < 200 && open.get() < connections && failed.get() == 0; i++) {
			Thread.sleep(100);
		}
		System.out.printf("%d of %d connected after %.1f s%n", open.get(), connections, (System.nanoTime() - started) / 1e9);
		List<Viewer> viewers = new ArrayList<>();
		for (Loop loop : loops) {
			viewers.addAll(loop.viewers);
		}
		viewers.removeIf(viewer -> !viewer.ready);
		Thread.sleep(2000); // until the snapshots of the connections are done

		Map<String, Long> before = cpu(groups);
		long start = System.nanoTime();
		int total = pixelsPerSecond * seconds;
		int position = ThreadLocalRandom.current().nextInt(SIZE * SIZE);
		for (int i = 0; i < total; i++) {
			position = (position + 7919) % (SIZE * SIZE); // a large prime, so never the same one twice
			paint(viewers.get((int) ((long) i * 7919 % viewers.size())), position);
			long early = start + (i + 1L) * 1_000_000_000L / pixelsPerSecond - System.nanoTime();
			if (early > 0) {
				Thread.sleep(early / 1_000_000, (int) (early % 1_000_000));
			}
		}
		double elapsed = (System.nanoTime() - start) / 1e6;
		Map<String, Long> after = cpu(groups);
		long expected = (long) total * viewers.size();
		for (int i = 0; i < 100 && viewers.stream().mapToLong(viewer -> viewer.seen).sum() < expected; i++) {
			Thread.sleep(100);
		}
		closing = true;
		for (Loop loop : loops) {
			loop.join();
		}

		long[] latency = new long[MAX_MS + 1];
		long seen = 0;
		for (Loop loop : loops) {
			for (int ms = 0; ms <= MAX_MS; ms++) {
				latency[ms] += loop.latency[ms];
				seen += loop.latency[ms];
			}
		}
		System.out.printf("painted %d in %.1f s, confirmed %d, refused %d, connections lost %d%n", total, elapsed / 1000,
				confirmed.get(), refused.get(), failed.get());
		System.out.printf("seen %d of %d, viewers who missed a pixel: %d%n", seen, expected,
				viewers.stream().filter(viewer -> viewer.seen < total).count());
		System.out.printf("paint to seen, every pixel at every viewer: p50 %d ms, p95 %d ms, p99 %d ms, max %d ms%n",
				percentile(latency, seen, 0.5), percentile(latency, seen, 0.95), percentile(latency, seen, 0.99),
				percentile(latency, seen, 1));
		StringBuilder usage = new StringBuilder("CPU, 100%% is one of %d threads:".formatted(Runtime.getRuntime().availableProcessors()));
		after.forEach((name, used) -> usage.append(" %s %.0f%%,".formatted(name, (used - before.get(name)) / elapsed / 10)));
		System.out.println(usage.substring(0, usage.length() - 1));
		for (Viewer viewer : viewers) {
			viewer.channel.close();
		}
		System.exit(seen == expected && failed.get() == 0 ? 0 : 1);
	}

	static int percentile(long[] histogram, long count, double part) {
		long left = (long) Math.ceil(count * part);
		for (int ms = 0; ms < histogram.length; ms++) {
			left -= histogram[ms];
			if (left <= 0) {
				return ms;
			}
		}
		return histogram.length - 1;
	}

}
