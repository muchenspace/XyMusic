const FRAME_ROUNDING_MS = 0.5;
const DEFAULT_PAINT_RATE = 60;

/** Keep expensive secondary paints evenly spaced on high-refresh displays.
 * Track deadlines instead of skipping a fixed number of frames so that a
 * variable refresh rate or a missed frame never slows down the animation.
 */
export function createPaintCadence(rate = DEFAULT_PAINT_RATE) {
  const interval = 1_000 / rate;
  let deadline: number | undefined;
  return {
    due(timestamp: number): boolean {
      if (deadline !== undefined && timestamp + FRAME_ROUNDING_MS < deadline) return false;
      const next = (deadline ?? timestamp) + interval;
      deadline = next > timestamp + FRAME_ROUNDING_MS ? next : timestamp + interval;
      return true;
    },
    reset(): void {
      deadline = undefined;
    },
  };
}
