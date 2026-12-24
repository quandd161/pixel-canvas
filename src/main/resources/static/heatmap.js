'use strict';

// Shows how often each block of the canvas was painted. It replaces the picture instead of covering
// it, because the colours underneath would change how the scale looks.

const HEAT_REFRESH_MS = 5000;
// One hue from light to dark, so that darker always means more. White is left for "never".
const HEAT_RAMP = [
  '#cce3fd', '#b6d5f8', '#9dc8f7', '#84b9f3', '#6aabf1', '#519ced', '#338ced', '#257de0', '#2370cd',
  '#1b64be', '#1757ac', '#0f4a96', '#0e3d7e',
];
const HEAT_COLORS = HEAT_RAMP.map(toPixel);
const HEAT_NEVER = toPixel('#ffffff');
const countFormat = new Intl.NumberFormat('vi-VN');

let heatmap = null; // { image, blockSize, columns, counts, timer }

function heatColor(count, max) {
  if (count === 0) return HEAT_NEVER;
  // Logarithmic: otherwise one very busy block would make all others look the same.
  const share = max > 1 ? Math.log(count) / Math.log(max) : 1;
  return HEAT_COLORS[Math.round(share * (HEAT_COLORS.length - 1))];
}

function heatAt({ x, y }) {
  const { blockSize, columns, counts } = heatmap;
  return counts[Math.floor(y / blockSize) * columns + Math.floor(x / blockSize)];
}

async function loadHeatmap() {
  const { blockSize, columns, counts } = await (await fetchOk('/api/heatmap')).json();
  const max = counts.reduce((a, b) => Math.max(a, b), 0);
  const heat = { image: newImage(), blockSize, columns, counts };
  for (let y = 0; y < height; y++) {
    const row = Math.floor(y / blockSize) * columns;
    for (let x = 0; x < width; x += blockSize) {
      const from = y * width + x;
      heat.image.pixels.fill(heatColor(counts[row + x / blockSize], max), from, Math.min(from + blockSize, (y + 1) * width));
    }
  }
  return { heat, max };
}

function showHeatmap({ heat, max }) {
  heatmap = heat;
  const { blockSize, columns, counts } = heat;
  // The scale is logarithmic, so its middle is the square root of its end.
  const middle = Math.round(Math.sqrt(max));
  $('heat-min').textContent = max > 1 ? '1' : '';
  $('heat-middle').textContent = middle > 1 && middle < max ? countFormat.format(middle) : '';
  $('heat-max').textContent = countFormat.format(max);
  const hottest = counts.indexOf(max);
  $('heat-hottest').textContent = max === 0 ? 'Chưa ai tô ô nào'
    : `Nhiều nhất: ${countFormat.format(max)} lần, quanh ô ${hottest % columns * blockSize + blockSize / 2}, `
      + `${Math.floor(hottest / columns) * blockSize + blockSize / 2}`;
  scheduleDraw();
}

async function openHeatmap() {
  if (!image) return;
  $('heat-open').disabled = true;
  try {
    showHeatmap(await loadHeatmap());
    document.body.classList.add('heatmap');
    $('heat-close').focus();
    refreshLater();
  } catch (error) {
    console.error(error);
    $('hint').textContent = 'Không tải được heatmap, hãy thử lại';
  } finally {
    $('heat-open').disabled = false;
  }
}

function refreshLater() {
  const current = heatmap;
  current.timer = setTimeout(async () => {
    try {
      const next = await loadHeatmap();
      if (heatmap === current) showHeatmap(next);
    } catch (error) {
      console.error(error); // keep the old one and try again
    }
    if (heatmap) refreshLater();
  }, HEAT_REFRESH_MS);
}

function closeHeatmap() {
  clearTimeout(heatmap.timer);
  heatmap = null;
  document.body.classList.remove('heatmap');
  $('position').textContent = '';
  scheduleDraw();
  $('heat-open').focus();
}

$('heat-scale').style.background = `linear-gradient(to right, ${HEAT_RAMP.join(', ')})`;
$('heat-open').onclick = openHeatmap;
$('heat-close').onclick = closeHeatmap;
