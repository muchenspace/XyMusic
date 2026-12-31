import { describe, expect, it } from "vitest";
import { createPaintCadence } from "../src/ui/frameClock";

describe("secondary paint scheduling", () => {
  it.each([30, 60, 75, 90, 120, 144, 165, 180, 240])("keeps a steady rate at %d Hz", (hz) => {
    const cadence = createPaintCadence();
    const times = Array.from({ length: hz }, (_, index) => (index * 1_000) / hz);
    const painted = times.filter(time => cadence.due(time));
    expect(painted).toHaveLength(Math.min(hz, 60));
    expect(painted[0]).toBe(0);
  });

  it("does not accumulate missed paints and restarts immediately after a pause", () => {
    const cadence = createPaintCadence();
    expect(cadence.due(0)).toBe(true);
    expect(cadence.due(2_000)).toBe(true);
    expect(cadence.due(2_005)).toBe(false);
    cadence.reset();
    expect(cadence.due(2_006)).toBe(true);
  });
});
