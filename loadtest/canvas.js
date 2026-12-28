// Opens CONNECTIONS WebSockets and paints PIXELS_PER_SEC pixels per second in total.
// One connection per VU decodes the frames and times the pixels painted by the other connections of
// that VU; the others only count frames, so that decoding in k6 does not become the bottleneck.
import { WebSocket } from 'k6/websockets';
import { setTimeout, setInterval, clearInterval } from 'k6/timers';
import { Counter, Trend } from 'k6/metrics';
import exec from 'k6/execution';

const URL = __ENV.URL || 'ws://localhost:8080/ws';
const CONNECTIONS = Number(__ENV.CONNECTIONS || 1000);
const PIXELS_PER_SEC = Number(__ENV.PIXELS_PER_SEC || 50);
const RAMP_SEC = Number(__ENV.RAMP_SEC || 10);
const DURATION_SEC = Number(__ENV.DURATION_SEC || 30);
const VUS = Math.min(Number(__ENV.VUS || 50), CONNECTIONS);
// Set RECONNECT=1 to stop nodes during the test: closed connections are opened again.
const RECONNECT = __ENV.RECONNECT === '1';
const SIZE = 1000;
const COLORS = 16;

const latency = new Trend('paint_to_seen_ms');
const frames = new Counter('frames_received');
// Pixels seen by the measuring connections: about pixels_sent x VUS when nothing gets lost.
const observed = new Counter('pixels_observed');
const lost = new Counter('pixels_lost');
const painted = new Counter('pixels_sent');
const rejected = new Counter('pixels_rejected');
// Time between two frames with pixels. When something fails, the maximum is how long nobody could paint.
const silence = new Trend('silence_ms');
const reconnectTime = new Trend('reconnect_ms');
const unexpectedCloses = new Counter('unexpected_closes');
// Painted when the connection was about to break, or already dead without a sign. These may be lost.
const inDoubt = new Counter('pixels_in_doubt');

export const options = {
  scenarios: {
    canvas: {
      executor: 'per-vu-iterations',
      vus: VUS,
      iterations: 1,
      maxDuration: `${RAMP_SEC + DURATION_SEC + 30}s`,
    },
  },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
  thresholds: {
    paint_to_seen_ms: ['p(99)<300'],
    ...(RECONNECT ? {} : {
      unexpected_closes: ['count==0'],
      pixels_rejected: ['count==0'],
      pixels_lost: ['count==0'],
    }),
  },
};

const startedAt = Date.now();
const measureFrom = startedAt + RAMP_SEC * 1000;
const endAt = measureFrom + DURATION_SEC * 1000;
// With failures, answers can take seconds. Leave time for them, so that every pixel is accounted for.
const paintUntil = endAt - (RECONNECT ? 5000 : 0);
const paintEveryMs = (CONNECTIONS / PIXELS_PER_SEC) * 1000;

// Pixels painted by this VU that its measuring connection has not seen yet: packed pixel -> time.
const inFlight = new Map();
let lastFrameAt = 0;

export default function () {
  const mine = Math.floor(CONNECTIONS / VUS) + (__VU <= CONNECTIONS % VUS ? 1 : 0);
  let received = 0;
  const flush = setInterval(() => {
    frames.add(received);
    received = 0;
  }, 1000);
  for (let i = 0; i < mine; i++) {
    setTimeout(() => open(i, () => { received++; }), Math.random() * RAMP_SEC * 1000);
  }
  setTimeout(() => {
    clearInterval(flush);
    frames.add(received);
    // Connections close at endAt, so pixels painted just before that may rightly be missing.
    let missing = 0;
    inFlight.forEach((paintedAt) => { if (paintedAt < endAt - 2000) missing++; });
    lost.add(missing);
    if (lastFrameAt) silence.add(Math.max(0, paintUntil - lastFrameAt)); // it may never have recovered
  }, endAt + 1000 - Date.now());
}

// Never the same position twice: the server sends only the newest of several writes to one position,
// and the older one would count as lost. Each VU has its own positions and visits them in steps of a
// large prime, so that the pixels spread over the canvas.
const positions = Math.floor(SIZE * SIZE / VUS);
let step = Math.floor(Math.random() * positions);
function nextPosition() {
  step = (step + 7919) % positions;
  return __VU - 1 + VUS * step;
}

function measure(frame) {
  if (frame.length === 0) return; // only says that the connection is alive
  const now = Date.now();
  observed.add(frame.length / 3);
  if (lastFrameAt > measureFrom) silence.add(now - lastFrameAt);
  lastFrameAt = now;
  for (let at = 0; at < frame.length; at += 3) {
    const packed = frame[at] << 16 | frame[at + 1] << 8 | frame[at + 2];
    const paintedAt = inFlight.get(packed);
    if (paintedAt !== undefined) {
      latency.add(now - paintedAt);
      inFlight.delete(packed);
    }
  }
}

// Rejected pixels are never broadcast, so the test would measure less load than it claims.
function checkCooldown(cooldownMs) {
  if (cooldownMs > 0 && paintEveryMs < cooldownMs * 1.5) {
    exec.test.abort(`each connection paints every ${paintEveryMs} ms but the cooldown is ${cooldownMs} ms: `
      + 'start the app with a shorter --canvas.cooldown or use more connections');
  }
}

function open(i, countFrame) {
  let ws;
  let closing = false;
  let closedAt = 0;
  let painter = null;
  let lastPainted = 0;
  let paintedAt = []; // on the current connection, the last few seconds

  const paint = () => {
    if (ws.readyState !== 1 || Date.now() > paintUntil) return; // reconnecting, or done
    painted.add(1);
    const index = nextPosition();
    const color = Math.floor(Math.random() * COLORS);
    lastPainted = index << 4 | color;
    if (i !== 0) inFlight.set(lastPainted, Date.now());
    paintedAt = [...paintedAt.filter((at) => Date.now() - at < 15000), Date.now()];
    ws.send(JSON.stringify({ x: index % SIZE, y: Math.floor(index / SIZE), color }));
  };

  const connect = () => {
    const connection = new WebSocket(`${URL}?uid=load-${__VU}-${i}-${startedAt}`);
    ws = connection;
    let gone = false;
    let watchdog = null;
    let lastMessageAt = Date.now();
    let maxSilenceMs = 12000;
    const onGone = () => {
      if (gone) return;
      gone = true;
      if (watchdog) clearInterval(watchdog);
      if (closing) return;
      if (closedAt === 0) {
        unexpectedCloses.add(1);
        closedAt = Date.now();
        // The answer to a pixel can take a while, so also count those from just before the silence.
        inDoubt.add(paintedAt.filter((at) => at > lastMessageAt - 1000).length);
      }
      paintedAt = [];
      if (RECONNECT) setTimeout(connect, Math.random() * 1000); // like the browser does
    };
    connection.onclose = onGone;
    if (RECONNECT) {
      // Like the browser: whatever hangs does not close the connection.
      watchdog = setInterval(() => {
        if (!closing && Date.now() - lastMessageAt < maxSilenceMs) return;
        connection.close();
        onGone();
      }, 1000);
    }
    connection.binaryType = 'arraybuffer';
    connection.onmessage = (event) => {
      if (gone) return;
      lastMessageAt = Date.now();
      countFrame();
      if (typeof event.data === 'string') {
        const message = JSON.parse(event.data);
        if (message.type === 'rejected') {
          rejected.add(1);
          inFlight.delete(lastPainted); // refused, so not lost
        }
        else if (message.type === 'hello') {
          checkCooldown(message.cooldownMs);
          maxSilenceMs = 3 * message.heartbeatMs;
          if (closedAt) reconnectTime.add(Date.now() - closedAt);
          closedAt = 0;
        }
      } else if (i === 0) {
        measure(new Uint8Array(event.data));
      }
    };
  };
  connect();

  // Everyone starts painting after the ramp, spread evenly over one interval.
  const firstPaint = measureFrom - Date.now() + Math.random() * paintEveryMs;
  // A timer beyond the end would keep k6 running, and holding its memory, until it fires.
  if (Date.now() + firstPaint < endAt) {
    setTimeout(() => {
      if (closing) return;
      paint();
      painter = setInterval(paint, paintEveryMs);
    }, Math.max(1, firstPaint));
  }
  setTimeout(() => {
    closing = true;
    if (painter) clearInterval(painter);
    ws.close();
  }, Math.max(1, endAt - Date.now()));
}
