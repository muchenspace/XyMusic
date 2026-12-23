// Small menus often reopen at exactly the same size. Only cache geometry,
// never cover art or rendered background pixels.
const maps = new Map<string, string>();
const MAX_MAPS = 10;

// Map the normal of a rounded rectangle to the red/green displacement channels.
// The blue channel blends a narrow refracting rim with a diffuse interior.
export function lensMap(width: number, height: number, radius: number): string {
  const key = `${width}:${height}:${radius}`;
  const previous = maps.get(key);
  if (previous) {
    maps.delete(key);
    maps.set(key, previous);
    return previous;
  }
  const canvas = document.createElement("canvas");
  // Only the edge needs detail. Bound bitmap work for large windows and high DPI.
  const scale = Math.min(1, Math.sqrt(96_000 / (width * height)));
  const w = canvas.width = Math.max(1, Math.round(width * scale));
  const h = canvas.height = Math.max(1, Math.round(height * scale));
  const context = canvas.getContext("2d")!;
  const pixels = context.createImageData(w, h);
  const packed = new Uint32Array(pixels.data.buffer, pixels.data.byteOffset, w * h);
  const r = Math.min(radius * scale, w / 2, h / 2);
  const rim = Math.min(20 * scale, r * 0.64);
  // The straight edges have identical normals. Copy packed RGBA values after
  // clamping so the map stays pixel-identical even at fractional DPI scales.
  const firstColumn = Math.ceil(r - 0.5);
  const endColumn = w - firstColumn;
  let centerRow = -1;
  for (let y = 0; y < h; y++) {
    const dy = y + 0.5 - Math.max(r, Math.min(y + 0.5, h - r));
    if (dy === 0) {
      if (centerRow >= 0) {
        packed.copyWithin(y * w, centerRow * w, (centerRow + 1) * w);
        continue;
      }
      centerRow = y;
    }
    for (let x = 0; x < w; x++) {
      const dx = x + 0.5 - Math.max(r, Math.min(x + 0.5, w - r));
      const i = (y * w + x) * 4;
      const distance = Math.sqrt(dx * dx + dy * dy);
      const depth = Math.max(0, r - distance);
      const edge = Math.max(0, 1 - depth / rim);
      const bend = 0.44 * edge * edge / Math.max(1, distance);
      pixels.data[i] = 255 * (0.5 - dx * bend);
      pixels.data[i + 1] = 255 * (0.5 - dy * bend);
      pixels.data[i + 2] = 255 * Math.min(1, depth / (rim * 0.85));
      pixels.data[i + 3] = 255;
      if (x === firstColumn && endColumn > x + 1) {
        packed.fill(packed[y * w + x]!, y * w + x + 1, y * w + endColumn);
        x = endColumn - 1;
      }
    }
  }
  context.putImageData(pixels, 0, 0);
  const url = canvas.toDataURL();
  if (maps.size >= MAX_MAPS) maps.delete(maps.keys().next().value!);
  maps.set(key, url);
  return url;
}
