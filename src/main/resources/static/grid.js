'use strict';

// Everything that belongs to the screen and not to the picture: the lines between the pixels, the rulers, the
// pixel under the cursor and the overview. The lines are drawn on a canvas of their own, because on the one with
// the picture they would grow with every zoom.

const RULER_LEFT = 36;
const RULER_TOP = 72; // its lower edge; the header is above it
// Like squared paper: thin lines around every pixel, stronger ones around 10 and 100. The colours have to show
// on white as well as on black pixels.
const GRID_LINES = [
  { step: 1, color: '125 138 190', alpha: 0.6 },
  { step: 10, color: '92 96 168', alpha: 0.9 },
  { step: 100, color: '74 38 140', alpha: 1 },
];
const RULER_STEPS = [1, 2, 5, 10, 20, 50, 100, 200, 500];

const grid = $('grid').getContext('2d');
const overview = $('overview').getContext('2d');
let hovered = null; // the pixel under the mouse
let gridDue = false;

function scheduleGrid() {
  if (gridDue) return;
  gridDue = true;
  requestAnimationFrame(() => {
    gridDue = false;
    if (!width) return; // not connected yet
    drawGrid();
    drawOverview();
  });
}

function drawGrid() {
  const ratio = devicePixelRatio;
  const w = Math.round(innerWidth * ratio);
  const h = Math.round(innerHeight * ratio);
  if (grid.canvas.width !== w || grid.canvas.height !== h) {
    grid.canvas.width = w;
    grid.canvas.height = h;
  }
  grid.setTransform(1, 0, 0, 1, 0, 0);
  grid.clearRect(0, 0, w, h);
  drawLines(ratio, w, h);
  grid.setTransform(ratio, 0, 0, ratio, 0, 0);
  if (hovered) drawHovered();
  drawRulers();
}

// In pixels of the screen, not of the page: a line between two of them would be blurred.
function drawLines(ratio, w, h) {
  const size = view.scale * ratio;
  const left = view.x * ratio;
  const top = view.y * ratio;
  const right = Math.min(w, left + width * size);
  const bottom = Math.min(h, top + height * size);
  const x0 = Math.max(0, left);
  const y0 = Math.max(0, top);
  const thickness = Math.max(1, Math.round(ratio));
  // Lines too close to each other would only turn the picture grey, so they fade away.
  const strength = (step) => Math.max(0, Math.min(1, (step * view.scale - 4) / 8));
  for (const { step, color: rgb, alpha } of GRID_LINES) {
    if (strength(step) === 0) continue;
    // Strong only among finer lines. Without those, the picture is small and should not drown in lines.
    const contrast = 0.4 + 0.6 * strength(step / 10);
    grid.fillStyle = `rgb(${rgb} / ${alpha * strength(step) * (step === 1 ? 1 : contrast)})`;
    const covered = (i) => step < 100 && i % (step * 10) === 0; // by a stronger line
    for (let i = Math.ceil((x0 - left) / size / step) * step; i <= width && left + i * size <= w; i += step) {
      if (!covered(i)) grid.fillRect(Math.round(left + i * size), y0, thickness, bottom - y0);
    }
    for (let i = Math.ceil((y0 - top) / size / step) * step; i <= height && top + i * size <= h; i += step) {
      if (!covered(i)) grid.fillRect(x0, Math.round(top + i * size), right - x0, thickness);
    }
  }
}

function drawHovered() {
  if (view.scale < 4 || playback || heatmap || drag?.moved) return;
  const x = view.x + hovered.x * view.scale;
  const y = view.y + hovered.y * view.scale;
  if (!unconfirmed && Date.now() >= readyAt) { // how it would look
    grid.fillStyle = PALETTE[color];
    grid.fillRect(x, y, view.scale, view.scale);
  }
  grid.lineWidth = 2;
  grid.strokeStyle = '#ffffff';
  grid.strokeRect(x - 1, y - 1, view.scale + 2, view.scale + 2);
  grid.strokeStyle = '#4a268c';
  grid.strokeRect(x - 3, y - 3, view.scale + 6, view.scale + 6);
}

function drawRulers() {
  const step = RULER_STEPS.find((s) => s * view.scale >= 40) ?? 1000;
  const headerBottom = RULER_TOP - 24;
  grid.font = '11px system-ui, sans-serif';
  grid.textBaseline = 'middle';
  grid.fillStyle = '#f5f6fb';
  grid.fillRect(0, headerBottom, innerWidth, RULER_TOP - headerBottom);
  grid.fillRect(0, headerBottom, RULER_LEFT, innerHeight);
  grid.fillStyle = '#b9c0dc';
  grid.fillRect(RULER_LEFT, RULER_TOP - 1, innerWidth, 1);
  grid.fillRect(RULER_LEFT - 1, RULER_TOP, 1, innerHeight);

  const across = (x, current) => {
    const at = view.x + (x + 0.5) * view.scale;
    if (at < RULER_LEFT + 10 || at > innerWidth) return;
    grid.textAlign = 'center';
    label(x, at, headerBottom + 12, at - 17, headerBottom + 2, 34, 20, current);
  };
  const down = (y, current) => {
    const at = view.y + (y + 0.5) * view.scale;
    if (at < RULER_TOP + 8 || at > innerHeight) return;
    grid.textAlign = 'right';
    label(y, RULER_LEFT - 7, at, 2, at - 9, RULER_LEFT - 4, 18, current);
  };
  const firstX = Math.max(0, Math.floor(-view.x / view.scale / step) * step);
  for (let x = firstX; x < width && view.x + x * view.scale < innerWidth; x += step) across(x, false);
  const firstY = Math.max(0, Math.floor(-view.y / view.scale / step) * step);
  for (let y = firstY; y < height && view.y + y * view.scale < innerHeight; y += step) down(y, false);
  if (hovered) {
    across(hovered.x, true);
    down(hovered.y, true);
  }
}

function label(text, x, y, boxX, boxY, boxWidth, boxHeight, current) {
  if (current) {
    grid.fillStyle = '#4a268c';
    grid.fillRect(boxX, boxY, boxWidth, boxHeight);
  }
  grid.fillStyle = current ? '#ffffff' : '#565b7d';
  grid.fillText(text, x, y);
}

// ---- Overview ----

const OVERVIEW_BLOCK = 10; // pixels squared that become one dot
const smallPicture = document.createElement('canvas').getContext('2d');
let smallPictureAt = 0;
let smallPictureTimer = 0;

// Shrinking the picture would make a single pixel too pale to see. So a dot takes the colour of any pixel in its
// block that is not white.
function updateOverview() {
  const wait = smallPictureAt + 500 - Date.now();
  if (wait > 0) { // reading the whole picture for every frame would be a waste
    clearTimeout(smallPictureTimer);
    smallPictureTimer = setTimeout(updateOverview, wait);
    return;
  }
  smallPictureAt = Date.now();
  const { pixels } = (playback ?? heatmap ?? { image }).image;
  const columns = Math.ceil(width / OVERVIEW_BLOCK);
  const rows = Math.ceil(height / OVERVIEW_BLOCK);
  const small = smallPicture.createImageData(columns, rows);
  const dots = new Uint32Array(small.data.buffer).fill(RGBA[0]);
  for (let i = 0; i < pixels.length; i++) {
    if (pixels[i] === RGBA[0]) continue;
    dots[Math.floor(i / width / OVERVIEW_BLOCK) * columns + Math.floor(i % width / OVERVIEW_BLOCK)] = pixels[i];
  }
  smallPicture.canvas.width = columns;
  smallPicture.canvas.height = rows;
  smallPicture.putImageData(small, 0, 0);
  scheduleGrid();
}

function drawOverview() {
  const { width: w, height: h } = overview.canvas;
  overview.imageSmoothingEnabled = false;
  overview.drawImage(smallPicture.canvas, 0, 0, w, h);
  const left = Math.max(0, -view.x / view.scale / width);
  const top = Math.max(0, (RULER_TOP - view.y) / view.scale / height);
  const right = Math.min(1, (innerWidth - view.x) / view.scale / width);
  const bottom = Math.min(1, (innerHeight - view.y) / view.scale / height);
  overview.lineWidth = 4;
  overview.strokeStyle = '#4a268c';
  // At least so large that it can be found.
  overview.strokeRect(left * w, top * h, Math.max(10, (right - left) * w), Math.max(10, (bottom - top) * h));
}

function moveToOverview(event) {
  if (!width || event.buttons === 0) return;
  const box = overview.canvas.getBoundingClientRect();
  lookAt((event.clientX - box.left) / box.width * width, (event.clientY - box.top) / box.height * height, view.scale);
}

$('overview').addEventListener('pointerdown', (event) => {
  event.target.setPointerCapture(event.pointerId);
  moveToOverview(event);
});
$('overview').addEventListener('pointermove', moveToOverview);
