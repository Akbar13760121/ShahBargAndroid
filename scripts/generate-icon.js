// Generates Akbar pasur launcher icons (two fanned playing cards) as PNGs.
// Pure Node: minimal PNG encoder + per-pixel SDF rendering, no dependencies.
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

function crc32(buf) {
  let table = crc32.table;
  if (!table) {
    table = crc32.table = [];
    for (let n = 0; n < 256; n++) {
      let c = n;
      for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
      table[n] = c >>> 0;
    }
  }
  let crc = 0xffffffff;
  for (let i = 0; i < buf.length; i++) crc = table[(crc ^ buf[i]) & 0xff] ^ (crc >>> 8);
  return (crc ^ 0xffffffff) >>> 0;
}

function chunk(type, data) {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(data.length);
  const body = Buffer.concat([Buffer.from(type, 'ascii'), data]);
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(body));
  return Buffer.concat([len, body, crc]);
}

function encodePng(size, rgba) {
  const raw = Buffer.alloc(size * (size * 4 + 1));
  for (let y = 0; y < size; y++) {
    raw[y * (size * 4 + 1)] = 0;
    rgba.copy(raw, y * (size * 4 + 1) + 1, y * size * 4, (y + 1) * size * 4);
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(size, 0);
  ihdr.writeUInt32BE(size, 4);
  ihdr[8] = 8; ihdr[9] = 6;
  return Buffer.concat([
    Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]),
    chunk('IHDR', ihdr),
    chunk('IDAT', zlib.deflateSync(raw, { level: 9 })),
    chunk('IEND', Buffer.alloc(0)),
  ]);
}

const clamp = (v, a, b) => Math.max(a, Math.min(b, v));
const mix = (a, b, t) => a.map((v, i) => v + (b[i] - v) * t);

function roundedRectSdf(x, y, hw, hh, r) {
  const qx = Math.abs(x) - (hw - r);
  const qy = Math.abs(y) - (hh - r);
  const ax = Math.max(qx, 0), ay = Math.max(qy, 0);
  return Math.hypot(ax, ay) + Math.min(Math.max(qx, qy), 0) - r;
}

// Heart SDF (approx): two circles + rotated square, in unit space.
function heartSdf(x, y) {
  const s = 0.72;
  x /= s; y /= s;
  const c1 = Math.hypot(x + 0.42, y + 0.32) - 0.46;
  const c2 = Math.hypot(x - 0.42, y + 0.32) - 0.46;
  const rx = (x + y) / Math.SQRT2, ry = (y - x) / Math.SQRT2;
  const sq = Math.max(Math.abs(rx) - 0.52, Math.abs(ry + 0.18) - 0.52);
  return Math.min(c1, c2, sq) * s;
}

function spadeSdf(x, y) {
  const heart = heartSdf(x, -y - 0.08);
  // stem: small triangle below
  const stem = Math.max(Math.abs(x) - (0.30 - (y - 0.45) * 0.55), Math.abs(y - 0.72) - 0.30);
  return Math.min(heart, stem);
}

function segmentDist(x, y, x1, y1, x2, y2) {
  const dx = x2 - x1, dy = y2 - y1;
  const t = clamp(((x - x1) * dx + (y - y1) * dy) / (dx * dx + dy * dy), 0, 1);
  return Math.hypot(x - (x1 + dx * t), y - (y1 + dy * t));
}

// Letter "A" as strokes, centered at origin, height 2.
function letterASdf(x, y) {
  return Math.min(
    segmentDist(x, y, -0.55, 1, 0, -1),
    segmentDist(x, y, 0.55, 1, 0, -1),
    segmentDist(x, y, -0.30, 0.25, 0.30, 0.25)
  );
}

function render(size, foregroundOnly) {
  const rgba = Buffer.alloc(size * size * 4);
  const scale = foregroundOnly ? 0.70 : 1.0;
  for (let py = 0; py < size; py++) {
    for (let px = 0; px < size; px++) {
      // master coords: -256..256
      let x = ((px + 0.5) / size) * 512 - 256;
      let y = ((py + 0.5) / size) * 512 - 256;
      let col;
      if (foregroundOnly) {
        col = [0, 0, 0, 0];
      } else {
        const d = Math.hypot(x, y) / 360;
        const bg = mix([23, 102, 71], [6, 41, 29], clamp(d, 0, 1));
        col = [bg[0], bg[1], bg[2], 255];
        const ring = Math.abs(Math.hypot(x, y) - 232);
        if (ring < 5) col = [233, 195, 123, 255];
      }
      x /= scale; y /= scale;

      // two fanned cards: left hearts (red), right spades (black)
      const cards = [
        { cx: -72, cy: 18, rot: -0.21, suit: 'heart', ink: [192, 32, 44] },
        { cx: 72, cy: 18, rot: 0.21, suit: 'spade', ink: [24, 28, 34] },
      ];
      for (const card of cards) {
        const dx = x - card.cx, dy = y - card.cy;
        const cos = Math.cos(-card.rot), sin = Math.sin(-card.rot);
        const lx = dx * cos - dy * sin;
        const ly = dx * sin + dy * cos;
        const sdf = roundedRectSdf(lx, ly, 104, 148, 20);
        const aa = 512 / size;
        if (sdf < aa) {
          const edge = clamp(0.5 - sdf / (2 * aa), 0, 1);
          let face = [250, 247, 238];
          if (sdf > -7) face = [214, 178, 106]; // gold border
          // big suit in center
          const suitSdf = card.suit === 'heart'
            ? heartSdf(lx / 62, (ly - 6) / 62) * 62
            : spadeSdf(lx / 62, (ly - 6) / 62) * 62;
          if (suitSdf < 0) face = card.ink;
          // corner A + small suit, top-left and bottom-right (rotated)
          for (const flip of [1, -1]) {
            const ax = flip * lx, ay = flip * ly;
            const aSdf = letterASdf((ax + 74) / 17, (ay + 112) / 17) * 17;
            if (aSdf < 4.2) face = card.ink;
            const sSdf = (card.suit === 'heart'
              ? heartSdf((ax + 74) / 15, (ay + 74) / 15)
              : spadeSdf((ax + 74) / 15, (ay + 74) / 15)) * 15;
            if (sSdf < 0) face = card.ink;
          }
          col = [
            col[0] + (face[0] - col[0]) * edge,
            col[1] + (face[1] - col[1]) * edge,
            col[2] + (face[2] - col[2]) * edge,
            Math.max(col[3], edge * 255),
          ];
        }
      }
      const i = (py * size + px) * 4;
      rgba[i] = clamp(Math.round(col[0]), 0, 255);
      rgba[i + 1] = clamp(Math.round(col[1]), 0, 255);
      rgba[i + 2] = clamp(Math.round(col[2]), 0, 255);
      rgba[i + 3] = clamp(Math.round(col[3]), 0, 255);
    }
  }
  return encodePng(size, rgba);
}

function generateIcons(resDir) {
  const densities = [
    ['mdpi', 48, 108],
    ['hdpi', 72, 162],
    ['xhdpi', 96, 216],
    ['xxhdpi', 144, 324],
    ['xxxhdpi', 192, 432],
  ];
  for (const [name, iconSize, fgSize] of densities) {
    const dir = path.join(resDir, `mipmap-${name}`);
    fs.mkdirSync(dir, { recursive: true });
    const icon = render(iconSize, false);
    fs.writeFileSync(path.join(dir, 'ic_launcher.png'), icon);
    fs.writeFileSync(path.join(dir, 'ic_launcher_round.png'), icon);
    fs.writeFileSync(path.join(dir, 'ic_launcher_foreground.png'), render(fgSize, true));
    console.log('[generate-icon] mipmap-' + name);
  }
  const valuesDir = path.join(resDir, 'values');
  fs.mkdirSync(valuesDir, { recursive: true });
  fs.writeFileSync(
    path.join(valuesDir, 'ic_launcher_background.xml'),
    '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n    <color name="ic_launcher_background">#06291D</color>\n</resources>\n'
  );
}

if (require.main === module) {
  const out = process.argv[2] || '.';
  fs.mkdirSync(out, { recursive: true });
  fs.writeFileSync(path.join(out, 'icon-preview.png'), render(512, false));
  console.log('wrote icon-preview.png');
}

module.exports = { generateIcons, render };
