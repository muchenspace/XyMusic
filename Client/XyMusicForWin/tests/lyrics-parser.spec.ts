import { describe, expect, it } from "vitest";
import type { LyricTiming } from "../src/domain/music";
import { buildLyrics as parseSingleLyrics, type LyricResource } from "../src/infrastructure/lyrics/LyricsParser";

describe("lyrics parser", () => {
	it("parses ordinary LRC as line-timed lyrics", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "LINE",
			content: "[00:01.00]First line\n[00:03.00]Second line",
			isDefault: true,
		}]);

		expect(result).toMatchObject({
			 timing: "LINE",
			 synchronized: true,
			 lines: [
				{ time: 1, text: "First line" },
				{ time: 3, text: "Second line" },
			],
		});
	});

	it("rejects complete word-timed content when the server declares LINE", () => {
		expect(() => buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "LINE",
			content: "[00:01.00]<00:01.00>First<00:01.50> second",
			isDefault: true,
		}])).toThrow();
	});

	it("parses a mixed document as LINE without using embedded word times", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "LINE",
			content: "[00:01.00]<00:01.00>First<00:01.50> line\n[00:03.00]Second line",
			isDefault: true,
		}]);

		expect(result).toMatchObject({
			timing: "LINE",
			lines: [{ time: 1, text: "First line" }, { time: 3, text: "Second line" }],
		});
		expect(result?.lines[0]?.words).toBeUndefined();
	});

	it("normalizes a leading BOM before enforcing declared timing", () => {
		expect(() => buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "LINE",
			content: "\uFEFF[00:01]<00:01>word",
			isDefault: true,
		}])).toThrow();
	});

	it("treats an NBSP-prefixed enhanced line as server-declared LINE", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "LINE",
			content: "\u00A0[00:01]<00:01>word",
			isDefault: true,
		}]);

		expect(result?.lines).toEqual([{ time: 1, text: "word" }]);
		expect(result?.lines[0]?.words).toBeUndefined();
	});

	it("displays a server-declared LINE resource prefixed with U+0085", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "LINE",
			content: "\u0085[00:01]line",
			isDefault: true,
		}]);

		expect(result?.lines).toEqual([{ time: 1, text: "line" }]);
	});

	it("parses every line timestamp when timestamps are separated by whitespace", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "LINE",
			content: "[00:01] [00:02]chorus",
			isDefault: true,
		}]);

		expect(result?.lines).toEqual([
			{ time: 1, text: "chorus" },
			{ time: 2, text: "chorus" },
		]);
	});

	it("parses Enhanced LRC word markers only when the server declares WORD", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "[00:01.00]<00:01.00>First<00:01.50> second<00:02.00>",
			isDefault: true,
		}]);

		expect(result).toMatchObject({
			timing: "WORD",
			synchronized: true,
			lines: [{
				time: 1,
				text: "First second",
				words: [
					{ time: 1, endTime: 1.5, text: "First" },
					{ time: 1.5, endTime: 2, text: " second" },
				],
			}],
		});
	});

	it("parses a terminal Enhanced LRC marker as the final word end time", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "[00:01.00]<00:01.00>First<00:02.00>",
			isDefault: true,
		}]);

		expect(result?.lines[0]?.words).toEqual([{ time: 1, endTime: 2, text: "First" }]);
	});

	it("validates empty intervals, strips inline tags and preserves timed whitespace", () => {
		const resource = {
			language: "zh", format: "LRC", timing: "WORD",
			content: "[00:01]\u0085<00:01.1><00:01.12>A[tag]<00:01.123> B <00:02>",
		} satisfies TestResource;
		expect(buildLyrics("track-1", resource)?.lines).toEqual([{
			time: 1, text: "A B ",
			words: [
				{ time: 1.12, endTime: 1.123, text: "A" },
				{ time: 1.123, endTime: 2, text: " B " },
			],
		}]);
		expect(() => buildLyrics("track-1", {
			...resource, content: "[00:01]<00:01.12><00:01.1>A",
		})).toThrow("Lyrics timing does not match lyrics content");
	});

	it("finalizes repeated lines independently after sorting and offsetting the next boundary", () => {
		const result = buildLyrics("track-1", {
			language: "en", format: "LRC", timing: "WORD", offsetTenths: 5,
			content: "[00:04][00:01]<00:04>repeat\n[00:01.1]<00:01.1>next",
			translation: "[00:01]first\n[00:04]second",
		});
		const lines = result?.lines;
		expect(lines?.[0]?.words).not.toBe(lines?.[2]?.words);
		expect(lines?.[0]).toEqual({
			time: 1.5, text: "repeat", translation: "first",
			words: [{ time: 1.5, endTime: 1.6, text: "repeat" }],
		});
		expect(lines?.[2]).toEqual({
			time: 4.5, text: "repeat", translation: "second",
			words: [{ time: 4.5, endTime: 5.04, text: "repeat" }],
		});
	});

	it("rejects multiple resources instead of selecting a primary lyric", () => {
		expect(() => buildLyrics("track-1", [
			{
				language: "zh",
				format: "LRC",
				timing: "LINE",
				content: "[00:01.00]Primary line",
				isDefault: true,
			},
			{
				language: "en",
				format: "LRC",
				timing: "WORD",
				content: "[00:01.00]<00:01.00>Translated line",
				isDefault: false,
			},
		])).toThrow();
	});

	it("rejects multiple resources even when one is word-timed", () => {
		expect(() => buildLyrics("track-1", [
			{
				language: "zh",
				format: "LRC",
				timing: "WORD",
				content: "[00:01.00]<00:01.00>Primary<00:01.50> line",
				isDefault: true,
			},
			{
				language: "en",
				format: "LRC",
				timing: "LINE",
				content: "[00:01.00]Translated line",
				isDefault: false,
			},
		])).toThrow();
	});

	it("rejects a WORD resource without word timestamps", () => {
		expect(() => buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "[00:01.00]First line",
			isDefault: true,
		}])).toThrow();
	});

	it("rejects WORD content with text before the first word timestamp", () => {
		expect(() => buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "[00:01.00]prefix<00:01.00>word",
			isDefault: true,
		}])).toThrow();
	});

	it("rejects invalid WORD timestamps and unknown formats", () => {
		expect(() => buildLyrics("track-1", [{
			language: "zh", format: "LRC", timing: "WORD",
			content: "[00:01.00]<00:60.00>word", isDefault: true,
		}])).toThrow();
		expect(() => buildLyrics("track-1", [{
			language: "zh", format: "QRC", timing: "LINE",
			content: "plain", isDefault: true,
		}])).toThrow();
	});

	it("rejects an invalid WORD marker left after a valid word timestamp", () => {
		expect(() => buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "[00:01.00]<00:01.00>valid<00:60.00>invalid",
			isDefault: true,
		}])).toThrow();
	});

	it("rejects an unterminated invalid WORD marker left after a valid word timestamp", () => {
		expect(() => buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "[00:01.00]<00:01.00>valid<00:60.00invalid",
			isDefault: true,
		}])).toThrow();
	});

	it("rejects a missing or unknown server timing instead of assuming LINE", () => {
		for (const timing of [undefined, "UNKNOWN"]) {
			expect(() => buildLyrics("track-1", [{
				language: "zh",
				format: "LRC",
				timing: timing as LyricTiming,
				content: "[00:01.00]line",
				isDefault: true,
			}])).toThrow();
		}
	});

	it("rejects WORD timing for plain lyrics", () => {
		expect(() => buildLyrics("track-1", [{
			language: "zh",
			format: "PLAIN",
			timing: "WORD",
			content: "plain lyric",
			isDefault: true,
		}])).toThrow();
	});

	it("rejects an empty PLAIN resource declared as WORD", () => {
		expect(() => buildLyrics("track-1", [{
			language: "zh",
			format: "PLAIN",
			timing: "WORD",
			content: "",
			isDefault: true,
		}])).toThrow();
	});

	it("rejects a Unicode-whitespace LRC resource declared as WORD", () => {
		expect(() => buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "\u00A0\u0085\t",
			isDefault: true,
		}])).toThrow();
	});

	it("omits a valid whitespace-only LINE resource after validation", () => {
		expect(buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "LINE",
			content: "\u00A0\u0085\t",
			isDefault: true,
		}])).toBeNull();
	});

	it("rejects an invalid unselected third resource", () => {
		expect(() => buildLyrics("track-1", [
			{
				language: "zh",
				format: "LRC",
				timing: "LINE",
				content: "[00:01.00]Primary line",
				isDefault: true,
			},
			{
				language: "en",
				format: "LRC",
				timing: "LINE",
				content: "[00:01.00]Translation",
				isDefault: false,
			},
			{
				language: "ja",
				format: "LRC",
				timing: "WORD",
				content: "[00:01.00]Missing word marker",
				isDefault: false,
			},
		])).toThrow();
	});

	it("rejects an invalid unselected blank third resource", () => {
		expect(() => buildLyrics("track-1", [
			{
				language: "zh",
				format: "LRC",
				timing: "LINE",
				content: "[00:01.00]Primary line",
				isDefault: true,
			},
			{
				language: "en",
				format: "LRC",
				timing: "LINE",
				content: "[00:01.00]Translation",
				isDefault: false,
			},
			{
				language: "ja",
				format: "LRC",
				timing: "WORD",
				content: "\u3000",
				isDefault: false,
			},
		])).toThrow();
	});

	it("preserves invalid closed and unterminated markers in LINE lyrics", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "LINE",
			content: "[00:01]<00:01>valid<bad>invalid\n[00:02]<00:02>valid<bad",
			isDefault: true,
		}]);

		expect(result?.lines).toEqual([
			{ time: 1, text: "valid<bad>invalid" },
			{ time: 2, text: "valid<bad" },
		]);
		expect(result?.lines.every((line) => line.words === undefined)).toBe(true);
	});

	it("rejects a WORD document whose marked lyric text is only whitespace", () => {
		expect(() => buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "[00:01.00]<00:01.00>   ",
			isDefault: true,
		}])).toThrow();
	});

	it("accepts untimed ordinary text mixed with enhanced content when declared LINE", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "LINE",
			content: "[00:01.00]<00:01.00>Timed line\nordinary untimed text",
			isDefault: true,
		}]);

		expect(result?.lines).toEqual([{ time: 1, text: "Timed line" }]);
	});

	it("accepts metadata-only lines alongside complete enhanced WORD lyrics", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "[ar:Artist]\n[custom_key:value]\n[00:01.0]<00:01.0>Word",
			isDefault: true,
		}]);

		expect(result?.lines).toEqual([{
			time: 1,
			text: "Word",
			words: [{ time: 1, endTime: 1.36, text: "Word" }],
		}]);
	});

	it("rejects decreasing WORD timestamps within one line", () => {
		expect(() => buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "[00:01]<00:11>later<00:10>earlier",
			isDefault: true,
		}])).toThrow();
	});

	it("accepts duplicate WORD timestamps within one line", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "[00:01]<00:10>same<00:10> time",
			isDefault: true,
		}]);

		expect(result?.lines[0]?.words?.map((word) => word.time)).toEqual([10, 10]);
	});

	it("resets WORD timestamp ordering at each new lyric line", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "[00:01]<00:11>first\n[00:02]<00:10>second",
			isDefault: true,
		}]);

		expect(result?.lines.map((line) => line.words?.[0]?.time)).toEqual([11, 10]);
	});

	it("normalizes BOM and mixed line endings without joining lines", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "LINE",
			content: "\uFEFF[00:01]first\r[00:02]second\r\n[00:03]third\n[00:04]fourth",
			isDefault: true,
		}]);

		expect(result?.lines.map((line) => line.text)).toEqual(["first", "second", "third", "fourth"]);
	});

	it("applies offset to lines and words and clamps negative results", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			offsetTenths: -15,
			content: "[00:01]<00:01>A<00:02>B<00:03>",
			isDefault: true,
		}]);

		expect(result?.lines[0]).toEqual({
			time: 0,
			text: "AB",
			words: [
				{ time: 0, endTime: 0.5, text: "A" },
				{ time: 0.5, endTime: 1.5, text: "B" },
			],
		});
	});

	it("rebases word intervals for every repeated line timestamp", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "[00:01][00:10]<00:01>A<00:02>B<00:03>",
			isDefault: true,
		}]);

		expect(result?.lines.map((line) => line.words)).toEqual([
			[
				{ time: 1, endTime: 2, text: "A" },
				{ time: 2, endTime: 3, text: "B" },
			],
			[
				{ time: 10, endTime: 11, text: "A" },
				{ time: 11, endTime: 12, text: "B" },
			],
		]);
	});

	it("infers final word ends and bounds them at the next line", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "[00:01]<00:01>final\n[00:01.20]<00:01.20>next",
			isDefault: true,
		}]);

		expect(result?.lines[0]?.words?.[0]?.endTime).toBe(1.2);
		expect(result?.lines[1]?.words?.[0]?.endTime).toBe(1.56);
	});

	it("keeps explicit final word ends authoritative past the next line", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "WORD",
			content: "[00:01]<00:01>A<00:03>\n[00:02]<00:02>B",
			isDefault: true,
		}]);

		expect(result?.lines[0]?.words?.[0]?.endTime).toBe(3);
	});

	it("applies the server offset to repeated word boundaries", () => {
		const sharedOffset = buildLyrics("track-1", [{
			language: "zh", format: "LRC", timing: "WORD",
			offsetTenths: 5,
			content: "[ar:Artist]\n[00:01]<00:01>A", isDefault: true,
		}]);
		const duplicates = buildLyrics("track-2", [{
			language: "zh", format: "LRC", timing: "WORD",
			offsetTenths: -20,
			content: "[00:01][00:02]<00:01>A", isDefault: true,
		}]);

		expect(sharedOffset?.lines[0]).toEqual({
			time: 1.5,
			text: "A",
			words: [{ time: 1.5, endTime: 1.74, text: "A" }],
		});
		expect(duplicates?.lines.map((line) => line.words?.[0]?.endTime)).toEqual([0, 0.24]);
	});

	it("keeps timestamps on the playback timeline for a very large negative offset", () => {
		const result = buildLyrics("track-1", [{
			language: "zh", format: "LRC", timing: "WORD",
			offsetTenths: -Number.MAX_SAFE_INTEGER,
			content: "[00:01]<00:01>A<00:02>", isDefault: true,
		}]);

		expect(result?.lines[0]).toEqual({
			time: 0,
			text: "A",
			words: [{ time: 0, endTime: 0, text: "A" }],
		});
	});

	it("only parses line timestamps at the prefix and strips following LRC tags", () => {
		const result = buildLyrics("track-1", [{
			language: "zh",
			format: "LRC",
			timing: "LINE",
			content: "[00:10.50][Verse] Later\ntext [00:02]not a prefix",
			isDefault: true,
		}]);

		expect(result?.lines).toEqual([{ time: 10.5, text: "Later" }]);
	});

	it("aligns LRC translations onto both LINE and WORD lyrics while stripping placeholders", () => {
		const wordResult = buildLyrics("track-1", [{
			language: "ja",
			format: "LRC",
			timing: "WORD",
			content: [
				"[00:00.000]<00:00.000>Lemon<00:00.500>",
				"[00:01.134]<00:01.134>夢<00:01.462>ならば<00:02.380>",
				"[00:06.950]<00:06.950>未だに<00:08.000>",
			].join("\n"),
			translation: [
				"[kana:123]",
				"[00:00.00]//",
				"[00:01.13]要是这是场梦",
				"[00:06.80]至今仍会梦见你",
			].join("\n"),
			isDefault: true,
		}]);

		expect(wordResult?.lines.map((line) => ({ text: line.text, translation: line.translation }))).toEqual([
			{ text: "Lemon", translation: undefined },
			{ text: "夢ならば", translation: "要是这是场梦" },
			{ text: "未だに", translation: "至今仍会梦见你" },
		]);
	});

	it("shares the global offset and expands repeated chorus timestamps for translations", () => {
		const result = buildLyrics("track-1", [{
			language: "en",
			format: "LRC",
			timing: "LINE",
			offsetTenths: 5,
			content: "[00:10.00][00:30.00]Shape of you",
			translation: "[00:10.00][00:30.00]你的模样",
			isDefault: true,
		}]);

		expect(result?.lines).toEqual([
			{ time: 10.5, text: "Shape of you", translation: "你的模样" },
			{ time: 30.5, text: "Shape of you", translation: "你的模样" },
		]);
	});

	it("aligns matching plain-text translations onto PLAIN lyrics", () => {
		const result = buildLyrics("track-1", [{
			language: "en",
			format: "PLAIN",
			timing: "LINE",
			content: "Line one\nLine two",
			translation: "第一行\n第二行",
			isDefault: true,
		}]);

		expect(result?.lines).toEqual([
			{ time: null, text: "Line one", translation: "第一行" },
			{ time: null, text: "Line two", translation: "第二行" },
		]);
	});

	it("aligns both timed translation and romanization independently onto LRC lines", () => {
		const result = buildLyrics("track-1", [{
			language: "ja",
			format: "LRC",
			timing: "WORD",
			content: [
				"[00:01.134]<00:01.134>夢<00:01.462>ならば<00:02.380>",
				"[00:06.950]<00:06.950>未だに<00:08.000>",
			].join("\n"),
			translation: "[00:01.13]要是这是场梦\n[00:06.95]至今仍会梦见你",
			romanization: "[00:01.134]yu me na ra ba\n[00:06.950]i ma da ni",
			isDefault: true,
		}]);

		expect(result?.lines.map((line) => ({
			text: line.text,
			translation: line.translation,
			romanization: line.romanization,
		}))).toEqual([
			{ text: "夢ならば", translation: "要是这是场梦", romanization: "yu me na ra ba" },
			{ text: "未だに", translation: "至今仍会梦见你", romanization: "i ma da ni" },
		]);
	});
});

type TestResource = Omit<LyricResource, "offsetTenths"> & { offsetTenths?: number; isDefault?: boolean };

function buildLyrics(trackId: string, resources: TestResource | TestResource[]): ReturnType<typeof parseSingleLyrics> {
	if (Array.isArray(resources) && resources.length > 1) throw new Error("Multiple lyric resources are not supported");
	const resource = Array.isArray(resources) ? resources[0] : resources;
	return parseSingleLyrics(trackId, resource ? { offsetTenths: 0, ...resource } : null);
}
