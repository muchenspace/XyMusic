export function formatOffsetSeconds(tenths: number): string {
  const digits = Math.abs(tenths).toString().padStart(2, "0");
  return `${tenths < 0 ? "-" : ""}${digits.slice(0, -1)}.${digits.slice(-1)}`;
}

export function parseOffsetSeconds(text: string): number | null {
  const match = /^([+-]?)(\d*)(?:\.(\d?))?$/.exec(text.trim());
  if (!match || (!match[2] && !match[3])) return null;
  const tenths = Number(`${match[1]}${match[2]}${match[3] || "0"}`);
  return Number.isSafeInteger(tenths) ? tenths || 0 : null;
}

const metadataLine = /^\s*(?:\[[A-Za-z][A-Za-z0-9_-]*:[^\[\]\r\n]*\]\s*)+$/;
const offsetTag = /\[offset:\s*([+-]?\d+)\s*\]/gi;

// Pasted LRC uses integer milliseconds. Keep only the independent form field.
export function importLrcOffset(content: string): { content: string; offsetTenths: number } | null {
  if (!/\[offset:/i.test(content)) return null;
  const lines: string[] = [];
  let offsetTenths: number | undefined;
  for (const line of content.replace(/^\uFEFF/, "").split(/\r\n?|\n/)) {
    if (!metadataLine.test(line)) {
      lines.push(line);
      continue;
    }
    const cleaned = line.replace(offsetTag, (_, raw: string) => {
      const value = BigInt(raw);
      offsetTenths ??= Number((value + (value < 0n ? -50n : 50n)) / 100n);
      return "";
    });
    if (cleaned.trim()) lines.push(cleaned);
  }
  if (offsetTenths === undefined || !Number.isSafeInteger(offsetTenths)) return null;
  return { content: lines.join("\n"), offsetTenths };
}
