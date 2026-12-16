import { describe, expect, it } from "vitest";
import type { TrackTagValues } from "@/features/music/domain/models";
import { normalizeTrackTagScalars, trackTagForm, trackTagPatch } from "@/features/music/presentation/track-tag-form";

const validInput = {
  releaseDate: "2024-02-29",
  trackNumber: "2",
  trackTotal: "12",
  discNumber: "1",
  discTotal: "2",
  bpm: "123.45",
  isrc: "us-abc-12-34567",
  lyricsLanguage: "zh-CN",
};

describe("track Tag form normalization", () => {
  it("normalizes scalar fields before they reach the API", () => {
    expect(normalizeTrackTagScalars(validInput)).toEqual({
      releaseDate: "2024-02-29",
      trackNumber: 2,
      trackTotal: 12,
      discNumber: 1,
      discTotal: 2,
      bpm: 123.45,
      isrc: "USABC1234567",
      lyricsLanguage: "zh-CN",
    });
  });

  it("rejects impossible dates and inconsistent totals", () => {
    expect(() => normalizeTrackTagScalars({ ...validInput, releaseDate: "2023-02-29" })).toThrow("日期无效");
    expect(() => normalizeTrackTagScalars({ ...validInput, trackNumber: "13" })).toThrow("音轨号不能大于总音轨");
    expect(() => normalizeTrackTagScalars({ ...validInput, discNumber: "1.5" })).toThrow("碟号必须是");
  });

  it("requires valid ISRC and language tags", () => {
    expect(() => normalizeTrackTagScalars({ ...validInput, isrc: "invalid" })).toThrow("ISRC");
    expect(() => normalizeTrackTagScalars({ ...validInput, lyricsLanguage: "中文" })).toThrow("歌词语言");
  });

  describe("partial credit edit ordering", () => {
    it("preserves untouched credit positions when editing another credit role", () => {
      const effective: TrackTagValues = {
        title: "Song",
        credits: [
          { name: "Composer A", role: "COMPOSER" },
          { name: "Primary B", role: "PRIMARY" },
          { name: "Feat C", role: "FEATURED" },
          { name: "Primary D", role: "PRIMARY" },
        ],
        albumArtists: ["Primary B"],
        album: "Album",
        releaseDate: null,
        trackNumber: 1,
        trackTotal: null,
        discNumber: 1,
        discTotal: null,
        genres: [],
        bpm: null,
        isrc: null,
        comment: null,
        copyright: null,
        lyrics: null,
        hasArtwork: false,
      };
      const populated = trackTagForm(effective);
      const form = { ...populated, featured: "Feat C; Feat E" };

      expect(trackTagPatch(form, populated, effective)).toEqual({
        credits: [
          { name: "Composer A", role: "COMPOSER" },
          { name: "Primary B", role: "PRIMARY" },
          { name: "Feat C", role: "FEATURED" },
          { name: "Feat E", role: "FEATURED" },
          { name: "Primary D", role: "PRIMARY" },
        ],
      });
    });

    it("appends newly introduced roles without disturbing existing credit order", () => {
      const effective: TrackTagValues = {
        title: "Song",
        credits: [
          { name: "Composer A", role: "COMPOSER" },
          { name: "Primary B", role: "PRIMARY" },
        ],
        albumArtists: ["Primary B"],
        album: null,
        releaseDate: null,
        trackNumber: null,
        trackTotal: null,
        discNumber: null,
        discTotal: null,
        genres: [],
        bpm: null,
        isrc: null,
        comment: null,
        copyright: null,
        lyrics: null,
        hasArtwork: false,
      };
      const populated = trackTagForm(effective);
      const form = { ...populated, lyricists: "Lyricist L" };

      expect(trackTagPatch(form, populated, effective)).toEqual({
        credits: [
          { name: "Composer A", role: "COMPOSER" },
          { name: "Primary B", role: "PRIMARY" },
          { name: "Lyricist L", role: "LYRICIST" },
        ],
      });
    });
  });

  describe("lyrics translation editing", () => {
    it("populates, updates, and clears optional lyrics translation", () => {
      const effective: TrackTagValues = {
        title: "Lemon",
        credits: [{ name: "米津玄師", role: "PRIMARY" }],
        albumArtists: ["米津玄師"],
        album: "Lemon",
        releaseDate: null,
        trackNumber: null,
        trackTotal: null,
        discNumber: null,
        discTotal: null,
        genres: [],
        bpm: null,
        isrc: null,
        comment: null,
        copyright: null,
        lyrics: {
          content: "[00:01.13]夢ならば",
          translation: "[00:01.13]要是这是场梦",
          format: "LRC",
          timing: "LINE", offsetTenths: 0,
          language: "ja",
        },
        hasArtwork: false,
      };
      const populated = trackTagForm(effective);
      expect(populated.lyricsTranslation).toBe("[00:01.13]要是这是场梦");

      const updated = { ...populated, lyricsTranslation: "[00:01.13]如果这是场梦" };
      expect(trackTagPatch(updated, populated, effective)).toEqual({
        lyrics: {
          content: "[00:01.13]夢ならば",
          translation: "[00:01.13]如果这是场梦",
          format: "LRC",
          timing: "LINE", offsetTenths: 0,
          language: "ja",
        },
      });

      const cleared = { ...populated, lyricsTranslation: "   " };
      expect(trackTagPatch(cleared, populated, effective)).toEqual({
        lyrics: {
          content: "[00:01.13]夢ならば",
          format: "LRC",
          timing: "LINE", offsetTenths: 0,
          language: "ja",
        },
      });
    });

    it("populates, updates, and clears optional lyrics romanization", () => {
      const effective: TrackTagValues = {
        title: "海阔天空",
        credits: [{ name: "Beyond", role: "PRIMARY" }],
        albumArtists: ["Beyond"],
        album: "乐与怒",
        releaseDate: null,
        trackNumber: null,
        trackTotal: null,
        discNumber: null,
        discTotal: null,
        genres: [],
        bpm: null,
        isrc: null,
        comment: null,
        copyright: null,
        lyrics: {
          content: "[00:19.35]今天我",
          romanization: "[00:19.35]gam tin o",
          format: "LRC",
          timing: "LINE", offsetTenths: 0,
          language: "yue",
        },
        hasArtwork: false,
      };
      const populated = trackTagForm(effective);
      expect(populated.lyricsRomanization).toBe("[00:19.35]gam tin o");

      const updated = { ...populated, lyricsRomanization: "[00:19.35]gan tin o" };
      expect(trackTagPatch(updated, populated, effective)).toEqual({
        lyrics: {
          content: "[00:19.35]今天我",
          romanization: "[00:19.35]gan tin o",
          format: "LRC",
          timing: "LINE", offsetTenths: 0,
          language: "yue",
        },
      });

      const cleared = { ...populated, lyricsRomanization: "   " };
      expect(trackTagPatch(cleared, populated, effective)).toEqual({
        lyrics: {
          content: "[00:19.35]今天我",
          format: "LRC",
          timing: "LINE", offsetTenths: 0,
          language: "yue",
        },
      });
    });
  });
});

