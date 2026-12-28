'use strict';

// Index in this list = the 4-bit colour value stored on the server.
const PALETTE = [
  '#ffffff', '#e4e4e4', '#888888', '#222222', '#ffa7d1', '#e50000', '#e59500', '#a06a42',
  '#e5d900', '#94e044', '#02be01', '#00d3dd', '#0083c7', '#0000ea', '#cf6ee4', '#820080',
];
// As a little-endian 32-bit number: alpha, blue, green, red.
function toPixel(hex) {
  const [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));
  return (255 << 24 | b << 16 | g << 8 | r) >>> 0;
}
const RGBA = PALETTE.map(toPixel);
const COLOR_NAMES = [
  'Trắng', 'Xám nhạt', 'Xám', 'Đen', 'Hồng', 'Đỏ', 'Cam', 'Nâu',
  'Vàng', 'Xanh lá mạ', 'Xanh lá', 'Xanh ngọc', 'Xanh dương', 'Xanh đậm', 'Tím nhạt', 'Tím',
];

const $ = (id) => document.getElementById(id);
const viewport = $('viewport');
const canvas = $('canvas');
const ctx = canvas.getContext('2d');

let width = 0;
let height = 0;
let color = 5;
let socket = null;
let retries = 0;
let cooldownMs = 0;
let readyAt = 0;
let lastMessageAt = 0;
let maxSilenceMs = 12000; // until the server says how often it sends something
let resendMs = 0;
let unconfirmed = null; // the pixel that the server has not answered yet
let resendTimer = 0;
let captchaSiteKey = null;

// ---- Canvas state ----

let image = null; // the live canvas
let pending = null; // frames that arrive while the snapshot is loading; null once it is applied
let dirty = false;

// An ImageData for the browser and the same memory as one 32-bit number per pixel, which is faster.
function newImage() {
  const data = ctx.createImageData(width, height);
  const pixels = new Uint32Array(data.data.buffer);
  pixels.fill(RGBA[0]);
  return { data, pixels };
}

function scheduleDraw() {
  if (dirty) return;
  dirty = true;
  requestAnimationFrame(() => {
    dirty = false;
    // See history.js and heatmap.js. Both replace the picture while they are open.
    ctx.putImageData((playback ?? heatmap ?? { image }).image.data, 0, 0);
    updateOverview(); // see grid.js
  });
}

// 3 bytes per pixel: 20 bits position, 4 bits colour. The server sends the writes to one pixel in
// the right order, so the last one to arrive is the newest.
function applyFrame(frame) {
  for (let i = 0; i < frame.length; i += 3) {
    const packed = frame[i] << 16 | frame[i + 1] << 8 | frame[i + 2];
    image.pixels[packed >> 4] = RGBA[packed & 15];
  }
  if (!playback && !heatmap) scheduleDraw();
}

async function loadSnapshot(forSocket) {
  const response = await fetch('/api/canvas');
  if (!response.ok) throw new Error(`snapshot: HTTP ${response.status}`);
  const packed = new Uint8Array(await response.arrayBuffer());
  if (socket !== forSocket) return; // reconnected in the meantime
  image = newImage();
  for (let i = 0; i < width * height; i++) {
    image.pixels[i] = RGBA[i % 2 === 0 ? packed[i >> 1] >> 4 : packed[i >> 1] & 15];
  }
  scheduleDraw();
  if (!localStorage.getItem('view')) showPainted();
  // The snapshot may come from a cache and miss the last seconds. The first frame repeats those, so
  // nothing is lost. It may also be newer than some of these frames. That corrects itself: whatever
  // is newer in the snapshot also arrives in a later frame.
  const missed = pending;
  pending = null;
  missed.forEach(applyFrame);
  setStatus('Đã kết nối', true);
}

// ---- Connection ----

function setStatus(text, connected) {
  $('status').textContent = text;
  $('status').classList.toggle('connected', connected);
}

function userId() {
  let id = localStorage.getItem('uid');
  if (!id) {
    // crypto.randomUUID needs HTTPS or localhost; getRandomValues works everywhere.
    id = Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) => b.toString(16).padStart(2, '0')).join('');
    localStorage.setItem('uid', id);
  }
  return id;
}

function connect() {
  const ws = new WebSocket(`${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/ws?uid=${userId()}`);
  ws.binaryType = 'arraybuffer';
  socket = ws;
  lastMessageAt = Date.now();
  ws.onmessage = (event) => {
    if (socket !== ws) return; // given up, but it hung and now sends old pixels after all
    lastMessageAt = Date.now();
    if (event.data instanceof ArrayBuffer) {
      const frame = new Uint8Array(event.data);
      if (pending) pending.push(frame);
      else applyFrame(frame);
      return;
    }
    const message = JSON.parse(event.data);
    if (message.type === 'hello') onHello(ws, message);
    else if (message.type === 'placed') onPlaced(message);
    else if (message.type === 'rejected') onRejected(message);
  };
  ws.onclose = (event) => reconnect(ws, event.code === 1008 // refused by the server
    ? 'Quá nhiều kết nối hoặc thao tác, đang thử lại…' : 'Mất kết nối, đang thử lại…');
}

function reconnect(ws, status) {
  if (socket !== ws) return;
  socket = null;
  setStatus(status, false);
  // Random delay, so that a server restart does not bring every client back at the same moment.
  setTimeout(connect, Math.random() * Math.min(30000, 1000 * 2 ** retries++));
}

// A server or proxy that hangs, or loses its power, does not close the connection. Even close() would
// wait for its answer, so do not wait for onclose.
setInterval(() => {
  const ws = socket;
  if (!ws) return;
  if (Date.now() - lastMessageAt < maxSilenceMs) {
    // No answer to a pixel yet. If another proxy has taken over, it does not know this connection, and
    // sending anything makes it say so. That is much faster than waiting for the silence.
    if (unconfirmed && ws.readyState === WebSocket.OPEN && Date.now() - unconfirmed.sentAt > 900) ws.send('');
    return;
  }
  ws.close();
  reconnect(ws, 'Mất kết nối, đang thử lại…');
}, 1000);

function onHello(ws, hello) {
  cooldownMs = hello.cooldownMs;
  maxSilenceMs = 3 * hello.heartbeatMs;
  resendMs = hello.resendMs;
  captchaSiteKey = hello.captchaSiteKey;
  pending = [];
  if (width !== hello.width || height !== hello.height) {
    width = canvas.width = hello.width;
    height = canvas.height = hello.height;
    showStart();
  }
  loadSnapshot(ws).then(() => { retries = 0; }, (error) => {
    console.error(error);
    ws.close();
  });
  if (unconfirmed) { // the connection broke before the answer came
    unconfirmed.repeated = true;
    sendUnconfirmed();
  }
}

// ---- Painting ----

function paint(x, y) {
  if (!socket || socket.readyState !== WebSocket.OPEN || pending || unconfirmed || Date.now() < readyAt) return;
  // The server paints an id only once, however often it arrives. So sending it again does no harm.
  const id = 1 + Math.floor(Math.random() * Number.MAX_SAFE_INTEGER);
  unconfirmed = { id, x, y, color, until: Date.now() + resendMs, repeated: false };
  sendUnconfirmed();
  startCooldown(cooldownMs);
}

function sendUnconfirmed() {
  clearTimeout(resendTimer);
  if (!unconfirmed) return;
  if (Date.now() > unconfirmed.until) {
    forgetUnconfirmed();
    $('hint').textContent = 'Không tô được, hãy thử lại';
  } else if (socket?.readyState === WebSocket.OPEN) { // otherwise onHello sends it
    unconfirmed.sentAt = Date.now();
    const { id, x, y, color } = unconfirmed;
    const pass = localStorage.getItem('pass') ?? undefined; // see captcha.js
    socket.send(JSON.stringify({ id, x, y, color, pass }));
  }
}

function forgetUnconfirmed() {
  unconfirmed = null;
  startCooldown(0);
}

function sendAfterCaptcha() {
  if (!unconfirmed) return;
  unconfirmed.until = Date.now() + resendMs;
  sendUnconfirmed();
}

function onPlaced({ id }) {
  if (unconfirmed?.id !== id) return;
  // A repeated pixel may have been painted only now, and with it the cooldown began only now.
  const left = unconfirmed.repeated ? cooldownMs : Math.max(0, readyAt - Date.now());
  unconfirmed = null;
  startCooldown(left);
}

function onRejected({ id, reason, retryMs }) {
  if (id !== null && unconfirmed?.id !== id) return;
  if (reason === 'captcha') {
    unconfirmed.repeated = true;
    unconfirmed.until = unconfirmed.sentAt = Infinity; // takes as long as the user needs
    askForCaptcha(captchaSiteKey);
    return;
  }
  // A repeated pixel can run into the cooldown that its own first attempt started.
  if (id !== null && (reason === 'unavailable' || (unconfirmed.repeated && reason !== 'invalid'))) {
    unconfirmed.repeated = true;
    clearTimeout(resendTimer);
    resendTimer = setTimeout(sendUnconfirmed, Math.max(1000, retryMs) + Math.random() * 1000);
    return;
  }
  unconfirmed = null;
  startCooldown(retryMs, reason === 'address-limit' ? 'Mạng của bạn đang tô quá nhanh. ' : '');
  if (retryMs === 0) $('hint').textContent = 'Không tô được, hãy thử lại';
}

let cooldownTimer = 0;
function startCooldown(ms, why = '') {
  readyAt = Date.now() + ms;
  clearInterval(cooldownTimer);
  const tick = () => {
    const left = readyAt - Date.now();
    $('painting').style.setProperty('--waiting', Math.max(0, Math.min(1, left / cooldownMs)) || 0);
    $('hint').textContent = left > 0 ? `${why}Ô tiếp theo sau ${Math.ceil(left / 1000)} giây`
      : unconfirmed ? 'Đang ghi ô vừa tô…' : 'Sẵn sàng tô';
    if (left > 0) return;
    clearInterval(cooldownTimer);
    scheduleGrid(); // the pixel under the mouse can be painted again
  };
  cooldownTimer = setInterval(tick, 200);
  tick();
}

// ---- Pan and zoom ----

const MIN_SCALE = 0.2;
const MAX_SCALE = 64;
const START_SCALE = 24; // large enough to see single pixels and to hit them
const view = { x: 0, y: 0, scale: 1 };

function render() {
  canvas.style.transform = `translate(${view.x}px, ${view.y}px) scale(${view.scale})`;
  center = lookingAt();
  scheduleGrid(); // see grid.js
}

// The part of the window that shows the canvas, between the rulers and the colours.
function visibleArea() {
  const bottom = innerHeight - 110;
  return { width: innerWidth - RULER_LEFT, height: bottom - RULER_TOP,
    centerX: (RULER_LEFT + innerWidth) / 2, centerY: (RULER_TOP + bottom) / 2 };
}

function lookAt(x, y, scale) {
  const { centerX, centerY } = visibleArea();
  view.scale = Math.min(MAX_SCALE, Math.max(MIN_SCALE, scale));
  view.x = centerX - x * view.scale;
  view.y = centerY - y * view.scale;
  render();
}

function lookingAt() {
  const { centerX, centerY } = visibleArea();
  return { x: (centerX - view.x) / view.scale, y: (centerY - view.y) / view.scale, scale: view.scale };
}

// Where the user was last time, or the middle.
function showStart() {
  const { x, y, scale } = JSON.parse(localStorage.getItem('view')) ?? { x: width / 2, y: height / 2, scale: START_SCALE };
  lookAt(Math.min(width, Math.max(0, x)), Math.min(height, Math.max(0, y)), scale);
}

// For somebody who is here for the first time: a canvas that is still nearly empty should not look all empty.
function showPainted() {
  let nearest = null;
  let distance = Infinity;
  image.pixels.forEach((pixel, i) => {
    if (pixel === RGBA[0]) return;
    const d = Math.hypot(i % width - width / 2, Math.floor(i / width) - height / 2);
    if (d < distance) [nearest, distance] = [i, d];
  });
  if (nearest !== null) lookAt(nearest % width, Math.floor(nearest / width), START_SCALE);
}

function showAll() {
  const area = visibleArea();
  lookAt(width / 2, height / 2, Math.min(area.width / width, area.height / height) * 0.96);
}

// Keeps this point of the window in place.
function zoom(factor, atX, atY) {
  const scale = Math.min(MAX_SCALE, Math.max(MIN_SCALE, view.scale * factor));
  view.x = atX - (atX - view.x) * (scale / view.scale);
  view.y = atY - (atY - view.y) * (scale / view.scale);
  view.scale = scale;
  render();
}

function zoomCenter(factor) {
  const { centerX, centerY } = visibleArea();
  zoom(factor, centerX, centerY);
}

function pixelAt(event) {
  if (event.clientX < RULER_LEFT || event.clientY < RULER_TOP) return null; // on a ruler
  const x = Math.floor((event.clientX - view.x) / view.scale);
  const y = Math.floor((event.clientY - view.y) / view.scale);
  return x >= 0 && x < width && y >= 0 && y < height ? { x, y } : null;
}

viewport.addEventListener('wheel', (event) => {
  event.preventDefault();
  zoom(Math.exp(-event.deltaY * 0.0015), event.clientX, event.clientY);
}, { passive: false });
$('zoom-in').onclick = () => zoomCenter(1.6);
$('zoom-out').onclick = () => zoomCenter(1 / 1.6);
$('zoom-all').onclick = showAll;
let center = null; // stays in the middle while the window changes its size
addEventListener('resize', () => {
  if (width) lookAt(center.x, center.y, center.scale);
});
addEventListener('pagehide', () => {
  if (width) localStorage.setItem('view', JSON.stringify(lookingAt()));
});

let drag = null;
viewport.addEventListener('pointerdown', (event) => {
  viewport.setPointerCapture(event.pointerId);
  drag = { startX: event.clientX, startY: event.clientY, viewX: view.x, viewY: view.y, moved: false };
});
viewport.addEventListener('pointermove', (event) => {
  const pixel = pixelAt(event);
  if (event.pointerType === 'mouse') hovered = pixel;
  scheduleGrid();
  $('position').textContent = !pixel ? '' : `${pixel.x}, ${pixel.y}`
    + (heatmap ? `: khối này được tô ${countFormat.format(heatAt(pixel))} lần` : '');
  if (!drag) return;
  const dx = event.clientX - drag.startX;
  const dy = event.clientY - drag.startY;
  if (Math.hypot(dx, dy) > 4) drag.moved = true;
  if (drag.moved) {
    view.x = drag.viewX + dx;
    view.y = drag.viewY + dy;
    render();
  }
});
viewport.addEventListener('pointerup', (event) => {
  const pixel = pixelAt(event);
  if (drag && !drag.moved && pixel && !playback && !heatmap) paint(pixel.x, pixel.y);
  drag = null;
  scheduleGrid();
});
viewport.addEventListener('pointercancel', () => { drag = null; });
viewport.addEventListener('pointerleave', () => {
  hovered = null;
  $('position').textContent = '';
  scheduleGrid();
});

// ---- Start ----

PALETTE.forEach((hex, index) => {
  const button = document.createElement('button');
  button.type = 'button';
  button.style.background = hex;
  button.setAttribute('role', 'radio');
  button.title = COLOR_NAMES[index];
  button.setAttribute('aria-label', COLOR_NAMES[index]);
  button.setAttribute('aria-checked', index === color);
  button.onclick = () => {
    $('palette').children[color].setAttribute('aria-checked', false);
    color = index;
    button.setAttribute('aria-checked', true);
  };
  $('palette').append(button);
});
addEventListener('load', connect); // once the other scripts are there too
