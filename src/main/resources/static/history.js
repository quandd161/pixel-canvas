'use strict';

// Plays back how the canvas was painted. While it is open, app.js draws playback.image and keeps the
// live canvas up to date in the background.

const PLAYBACK_SECONDS = 20;
const PARALLEL_DOWNLOADS = 4;
const timeFormat = new Intl.DateTimeFormat('vi-VN', { dateStyle: 'short', timeStyle: 'medium' });

let playback = null; // { image, packed, times, position, playing }

// A chunk holds: 8 bytes start time, 3 bytes per pixel, then 4 bytes per pixel with the time since the
// start in units of 100 ms.
function decodeChunk(buffer) {
  const view = new DataView(buffer);
  const count = (buffer.byteLength - 8) / 7;
  const start = Number(view.getBigInt64(0));
  const packed = new Uint32Array(count);
  const times = new Float64Array(count);
  for (let i = 0; i < count; i++) {
    packed[i] = view.getUint8(8 + i * 3) << 16 | view.getUint16(9 + i * 3);
    times[i] = start + view.getUint32(8 + count * 3 + i * 4) * 100;
  }
  return { packed, times };
}

async function fetchOk(url) {
  const response = await fetch(url);
  if (!response.ok) throw new Error(`${url}: HTTP ${response.status}`);
  return response;
}

async function loadHistory(onProgress) {
  const { id, pixels, chunkSize } = await (await fetchOk('/api/history')).json();
  const chunks = new Array(Math.ceil(pixels / chunkSize));
  let next = 0;
  let done = 0;
  const download = async () => {
    while (next < chunks.length) {
      const n = next++;
      chunks[n] = decodeChunk(await (await fetchOk(`/api/history/${id}/${n}`)).arrayBuffer());
      onProgress(++done / chunks.length);
    }
  };
  await Promise.all(Array.from({ length: PARALLEL_DOWNLOADS }, download));

  const total = chunks.reduce((sum, chunk) => sum + chunk.packed.length, 0);
  const packed = new Uint32Array(total);
  const times = new Float64Array(total);
  let at = 0;
  for (const chunk of chunks) {
    packed.set(chunk.packed, at);
    times.set(chunk.times, at);
    at += chunk.packed.length;
  }
  return { packed, times };
}

function seek(position) {
  const { image: target, packed, times } = playback;
  if (position < playback.position) {
    target.pixels.fill(RGBA[0]);
    playback.position = 0;
  }
  for (let i = playback.position; i < position; i++) {
    const index = packed[i] >> 4;
    if (index < target.pixels.length) target.pixels[index] = RGBA[packed[i] & 15];
  }
  playback.position = position;
  $('history-position').value = position;
  $('history-time').textContent = position ? timeFormat.format(times[position - 1]) : 'Canvas trống';
  scheduleDraw();
}

function setPlaying(playing) {
  playback.playing = playing;
  $('history-play').textContent = playing ? 'Dừng' : 'Phát';
  if (!playing) return;
  if (playback.position === playback.packed.length) seek(0);
  const current = playback;
  // By number of pixels, not by time: otherwise a quiet night would be minutes of nothing.
  const pixelsPerMs = current.packed.length / (PLAYBACK_SECONDS * 1000);
  const from = current.position;
  let startedAt = null;
  const step = (now) => {
    if (playback !== current || !current.playing) return;
    startedAt ??= now;
    seek(Math.min(current.packed.length, Math.floor(from + (now - startedAt) * pixelsPerMs)));
    if (current.position === current.packed.length) setPlaying(false);
    else requestAnimationFrame(step);
  };
  requestAnimationFrame(step);
}

async function openHistory() {
  if (!image) return;
  const button = $('history-open');
  button.disabled = true;
  try {
    const { packed, times } = await loadHistory((share) => {
      button.textContent = `Đang tải ${Math.round(share * 100)}%`;
    });
    if (packed.length === 0) {
      $('hint').textContent = 'Chưa có gì để xem lại';
      return;
    }
    playback = { image: newImage(), packed, times, position: 0, playing: false };
    $('history-position').max = packed.length;
    document.body.classList.add('playback');
    seek(0);
    setPlaying(true);
    $('history-play').focus();
  } catch (error) {
    console.error(error);
    $('hint').textContent = 'Không tải được lịch sử, hãy thử lại';
  } finally {
    button.disabled = false;
    button.textContent = 'Xem lại';
  }
}

function closeHistory() {
  playback = null;
  document.body.classList.remove('playback');
  scheduleDraw();
  $('history-open').focus();
}

$('history-open').onclick = openHistory;
$('history-close').onclick = closeHistory;
$('history-play').onclick = () => setPlaying(!playback.playing);
$('history-position').oninput = (event) => {
  setPlaying(false);
  seek(Number(event.target.value));
};
