import type { CreditRole, TrackTagPatch, TrackTagValues } from "@/features/music/domain/models";

export interface TrackTagScalarInput {
  releaseDate: string;
  trackNumber: number | string;
  trackTotal: number | string;
  discNumber: number | string;
  discTotal: number | string;
  bpm: number | string;
  isrc: string;
  lyricsLanguage: string;
}

export interface TrackTagForm extends TrackTagScalarInput {
  title: string;
  primary: string;
  albumArtists: string;
  featured: string;
  composers: string;
  lyricists: string;
  producers: string;
  album: string;
  genres: string;
  copyright: string;
  comment: string;
  lyrics: string;
  offsetTenths: number;
  lyricsTranslation: string;
  lyricsRomanization: string;
  lyricsFormat: "PLAIN" | "LRC";
  lyricsTiming: "LINE" | "WORD";
}

const creditFields = {
  primary: "PRIMARY",
  featured: "FEATURED",
  composers: "COMPOSER",
  lyricists: "LYRICIST",
  producers: "PRODUCER",
} as const satisfies Record<string, CreditRole>;

type EditableTagField = keyof TrackTagPatch;

const fieldInputs = {
  title: ["title"],
  credits: ["primary", "featured", "composers", "lyricists", "producers"],
  albumArtists: ["albumArtists"],
  album: ["album"],
  releaseDate: ["releaseDate"],
  trackNumber: ["trackNumber"],
  trackTotal: ["trackTotal"],
  discNumber: ["discNumber"],
  discTotal: ["discTotal"],
  genres: ["genres"],
  bpm: ["bpm"],
  isrc: ["isrc"],
  copyright: ["copyright"],
  comment: ["comment"],
  lyrics: ["lyrics", "offsetTenths", "lyricsTranslation", "lyricsRomanization", "lyricsFormat", "lyricsTiming", "lyricsLanguage"],
} as const satisfies Record<EditableTagField, readonly (keyof TrackTagForm)[]>;

export function trackTagNames(value: string): string[] {
  return value.split(/[;\n]/).map((item) => item.trim()).filter(Boolean);
}

export function trackTagGenres(value: string): string[] {
  return value.split(/[,，;\n]/).map((item) => item.trim()).filter(Boolean);
}

export function trackTagCredits(value: TrackTagValues | undefined, role: CreditRole): string {
  return value?.credits.filter((credit) => credit.role === role).map((credit) => credit.name).join("; ") ?? "";
}

export function trackTagForm(value?: TrackTagValues): TrackTagForm {
  return {
    title: value?.title ?? "",
    primary: trackTagCredits(value, "PRIMARY"),
    albumArtists: value?.albumArtists.join("; ") ?? "",
    featured: trackTagCredits(value, "FEATURED"),
    composers: trackTagCredits(value, "COMPOSER"),
    lyricists: trackTagCredits(value, "LYRICIST"),
    producers: trackTagCredits(value, "PRODUCER"),
    album: value?.album ?? "",
    releaseDate: value?.releaseDate ?? "",
    trackNumber: value?.trackNumber ?? "",
    trackTotal: value?.trackTotal ?? "",
    discNumber: value?.discNumber ?? "",
    discTotal: value?.discTotal ?? "",
    genres: value?.genres.join(", ") ?? "",
    bpm: value?.bpm ?? "",
    isrc: value?.isrc ?? "",
    copyright: value?.copyright ?? "",
    comment: value?.comment ?? "",
    lyrics: value?.lyrics?.content ?? "",
    offsetTenths: value?.lyrics?.offsetTenths ?? 0,
    lyricsTranslation: value?.lyrics?.translation ?? "",
    lyricsRomanization: value?.lyrics?.romanization ?? "",
    lyricsFormat: value?.lyrics?.format ?? "PLAIN",
    lyricsTiming: value?.lyrics?.format === "LRC" ? value.lyrics.timing : "LINE",
    lyricsLanguage: value?.lyrics?.language ?? "und",
  };
}

export function trackTagFormIsDirty(form: TrackTagForm, populated: TrackTagForm): boolean {
  return (Object.keys(populated) as Array<keyof TrackTagForm>).some((field) => !Object.is(form[field], populated[field]));
}

export function trackTagPatch(form: TrackTagForm, populated: TrackTagForm, effective: TrackTagValues): TrackTagPatch {
  const title = form.title.trim();
  const primary = trackTagNames(form.primary);
  const albumArtists = trackTagNames(form.albumArtists);
  if (!title || !primary.length || !albumArtists.length) throw new Error("标题、主要艺术家和专辑艺术家不能为空");
  if (form.lyricsFormat === "LRC" && !Number.isSafeInteger(form.offsetTenths)) {
    throw new Error("歌词时间轴偏移必须以 0.1 秒为单位");
  }

  const { lyricsLanguage, ...scalars } = normalizeTrackTagScalars(form);
  const next: Required<TrackTagPatch> = {
    ...scalars,
    title,
    credits: mergeTrackTagCredits(form, populated, effective.credits),
    albumArtists,
    album: form.album.trim() || null,
    genres: trackTagGenres(form.genres),
    copyright: form.copyright.trim() || null,
    comment: form.comment.trim() || null,
    lyrics: form.lyrics.trim() ? {
      content: form.lyrics,
      offsetTenths: form.lyricsFormat === "LRC" ? form.offsetTenths : 0,
      format: form.lyricsFormat,
      timing: form.lyricsFormat === "LRC" ? form.lyricsTiming : "LINE",
      language: lyricsLanguage,
      ...(form.lyricsTranslation.trim() ? { translation: form.lyricsTranslation } : {}),
      ...(form.lyricsRomanization.trim() ? { romanization: form.lyricsRomanization } : {}),
    } : null,
  };
  const patch: TrackTagPatch = {};
  for (const field of Object.keys(fieldInputs) as EditableTagField[]) {
    // Display values can be lossy (for example list delimiters). Only compare
    // normalized values for a field whose displayed input actually changed.
    if (!fieldInputs[field].some((input) => !Object.is(form[input], populated[input]))) continue;
    const currentValue = field === "lyrics" ? normalizeEffectiveLyrics(effective.lyrics) : effective[field];
    if (JSON.stringify(next[field]) !== JSON.stringify(currentValue)) Object.assign(patch, { [field]: next[field] });
  }
  return patch;
}

function normalizeEffectiveLyrics(lyrics: TrackTagValues["lyrics"]): TrackTagValues["lyrics"] {
  if (!lyrics) return null;
  const translation = lyrics.translation?.trim();
  const romanization = lyrics.romanization?.trim();
  return {
    content: lyrics.content,
    offsetTenths: lyrics.offsetTenths,
    format: lyrics.format,
    timing: lyrics.timing,
    language: lyrics.language,
    ...(translation ? { translation: lyrics.translation } : {}),
    ...(romanization ? { romanization: lyrics.romanization } : {}),
  };
}

function mergeTrackTagCredits(
  form: TrackTagForm,
  populated: TrackTagForm,
  existingCredits: TrackTagValues["credits"],
): TrackTagValues["credits"] {
  const byRole = new Map<CreditRole, TrackTagValues["credits"]>();
  for (const field of fieldInputs.credits) {
    const role = creditFields[field];
    const items = form[field] === populated[field]
      ? existingCredits.filter((credit) => credit.role === role)
      : trackTagNames(form[field]).map((name) => ({ name, role }));
    byRole.set(role, [...items]);
  }
  const lastRoleSlot = new Map<CreditRole, number>();
  existingCredits.forEach((credit, index) => {
    lastRoleSlot.set(credit.role, index);
  });
  const merged: TrackTagValues["credits"] = [];
  const emittedRoles = new Set<CreditRole>();
  existingCredits.forEach((credit, index) => {
    const bucket = byRole.get(credit.role);
    if (!bucket) return;
    if (bucket.length) merged.push(bucket.shift()!);
    if (lastRoleSlot.get(credit.role) === index) {
      while (bucket.length) merged.push(bucket.shift()!);
      emittedRoles.add(credit.role);
    }
  });
  for (const field of fieldInputs.credits) {
    const role = creditFields[field];
    if (emittedRoles.has(role)) continue;
    const remaining = byRole.get(role);
    if (remaining?.length) merged.push(...remaining);
  }
  return merged;
}

export interface TrackTagScalars {
  releaseDate: string | null;
  trackNumber: number | null;
  trackTotal: number | null;
  discNumber: number | null;
  discTotal: number | null;
  bpm: number | null;
  isrc: string | null;
  lyricsLanguage: string;
}

const LANGUAGE_PATTERN = /^(?:[A-Za-z]{2,8}(?:-[A-Za-z0-9]{2,8})*|und)$/;
const ISRC_PATTERN = /^[A-Z]{2}[A-Z0-9]{3}[0-9]{7}$/;

export function normalizeTrackTagScalars(input: TrackTagScalarInput): TrackTagScalars {
  const trackNumber = optionalNumber(input.trackNumber, "音轨号", 9_999, true);
  const trackTotal = optionalNumber(input.trackTotal, "总音轨", 9_999, true);
  const discNumber = optionalNumber(input.discNumber, "碟号", 999, true);
  const discTotal = optionalNumber(input.discTotal, "总碟数", 999, true);

  if (trackTotal !== null && trackNumber === null) throw new Error("填写总音轨时也需要填写音轨号");
  if (trackNumber !== null && trackTotal !== null && trackNumber > trackTotal) throw new Error("音轨号不能大于总音轨");
  if (discTotal !== null && discNumber === null) throw new Error("填写总碟数时也需要填写碟号");
  if (discNumber !== null && discTotal !== null && discNumber > discTotal) throw new Error("碟号不能大于总碟数");

  return {
    releaseDate: normalizeReleaseDate(input.releaseDate),
    trackNumber,
    trackTotal,
    discNumber,
    discTotal,
    bpm: optionalNumber(input.bpm, "BPM", 999.99, false),
    isrc: normalizeIsrc(input.isrc),
    lyricsLanguage: normalizeLanguage(input.lyricsLanguage),
  };
}

function optionalNumber(value: number | string, label: string, maximum: number, integer: boolean): number | null {
  const input = typeof value === "string" ? value.trim() : value;
  if (input === "") return null;
  const parsed = Number(input);
  if (!Number.isFinite(parsed) || parsed < 1 || parsed > maximum || (integer && !Number.isInteger(parsed))) {
    const range = integer ? `1–${maximum} 的整数` : `1–${maximum} 的数字`;
    throw new Error(`${label}必须是${range}`);
  }
  return parsed;
}

function normalizeReleaseDate(value: string): string | null {
  const text = value.trim();
  if (!text) return null;
  const match = /^(\d{4})(?:-(\d{2})(?:-(\d{2}))?)?$/.exec(text);
  if (!match) throw new Error("发行日期须使用 YYYY、YYYY-MM 或 YYYY-MM-DD 格式");
  const month = match[2] ? Number(match[2]) : undefined;
  const day = match[3] ? Number(match[3]) : undefined;
  if (month !== undefined && (month < 1 || month > 12)) throw new Error("发行日期中的月份无效");
  if (day !== undefined && month !== undefined) {
    const year = Number(match[1]);
    const maximumDay = [31, leapYear(year) ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][month - 1] ?? 0;
    if (day < 1 || day > maximumDay) throw new Error("发行日期中的日期无效");
  }
  return text;
}

function normalizeIsrc(value: string): string | null {
  const text = value.trim().toUpperCase().replace(/[\s-]+/g, "");
  if (!text) return null;
  if (!ISRC_PATTERN.test(text)) throw new Error("ISRC 须为 12 位标准编码，例如 USABC1234567");
  return text;
}

function normalizeLanguage(value: string): string {
  const text = value.trim() || "und";
  if (text.length > 35 || !LANGUAGE_PATTERN.test(text)) throw new Error("歌词语言须为有效语言标签，例如 zh-CN 或 und");
  return text;
}

function leapYear(year: number): boolean {
  return year % 4 === 0 && (year % 100 !== 0 || year % 400 === 0);
}
