// A simple bot: many invented users on one machine, each painting as soon as its cooldown allows, with
// a made-up X-Forwarded-For header. Prints how many pixels per second it got through.
import { WebSocket } from 'k6/websockets';
import { setInterval, clearInterval, setTimeout } from 'k6/timers';
import { Counter } from 'k6/metrics';

const URL = __ENV.URL || 'ws://localhost:8090/ws';
const USERS = Number(__ENV.USERS || 200);
const SECONDS = Number(__ENV.SECONDS || 20);

const accepted = new Counter('bot_pixels_accepted');
const refused = new Counter('bot_pixels_refused');
const closed = new Counter('bot_connections_refused');

export default function () {
  for (let i = 0; i < USERS; i++) {
    const ws = new WebSocket(`${URL}?uid=bot-${Date.now()}-${i}`, null, {
      headers: { 'X-Forwarded-For': `198.51.${i >> 8}.${i & 255}` },
    });
    let timer = null;
    let done = false;
    let waiting = false; // for the answer to the last pixel
    const paint = () => {
      if (waiting) accepted.add(1); // only refusals are answered
      waiting = true;
      ws.send(JSON.stringify({ x: Math.floor(Math.random() * 1000), y: Math.floor(Math.random() * 1000), color: 5 }));
    };
    ws.onmessage = (event) => {
      if (typeof event.data !== 'string') return;
      const message = JSON.parse(event.data);
      if (message.type === 'hello') {
        paint();
        timer = setInterval(paint, message.cooldownMs + 50);
      } else if (message.type === 'rejected') {
        waiting = false;
        refused.add(1);
      }
    };
    ws.onclose = () => {
      if (timer) clearInterval(timer);
      if (!done) closed.add(1);
    };
    setTimeout(() => {
      done = true;
      if (waiting) accepted.add(1);
      ws.close();
    }, SECONDS * 1000);
  }
}
