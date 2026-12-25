"""Exercise authenticated playback, lyrics, and a virtualized long list locally.

The app remains served by Vite. Every API and audio request is intercepted in
the browser so this smoke test never contacts a configured music server.

Start Vite with ``npm run dev``, then run ``npm run test:performance-smoke``.
Set XYMUSIC_SMOKE_CHANNEL to msedge to test the installed Windows browser.
"""

from __future__ import annotations

import json
import math
import os
import re
import struct
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from playwright.sync_api import Page, Route, sync_playwright


APP_URL = os.environ.get("XYMUSIC_SMOKE_APP_URL", "http://127.0.0.1:1420")
ARTIFACTS = Path(os.environ.get("XYMUSIC_SMOKE_ARTIFACTS", "artifacts"))
REPORT_PATH = ARTIFACTS / "playback-performance-smoke.json"
SCREENSHOT_PATH = ARTIFACTS / "playback-performance-smoke.png"
LYRICS_SCREENSHOT_PATH = ARTIFACTS / "playback-performance-lyrics.png"
ACCESS_TOKEN = "performance-smoke-access"
TRACK_ID = "track-1"
STREAM_PATH = f"/api/v1/playback/streams/{TRACK_ID}"
COVER_PATH = "/api/v1/assets/11111111-1111-1111-1111-111111111111/12345"
ALBUM_ID = "album-1"
HISTORY_CURSOR = "history-page-2"
REOPEN_COUNT = 4
PAGE_SWITCH_COUNT = 3
FIRST_OPEN_EVENT_THRESHOLD_MS = 16
FIRST_OPEN_BUDGET_MS = 100
FIRST_OPEN_EARLY_MS = 125
PLAYBACK_TRANSITION_MS = 400


def make_track(index: int) -> dict[str, object]:
    return {
        "id": f"track-{index}",
        "title": f"Performance Track {index:03d}",
        "artists": [{"id": "artist-1", "name": "Performance Artist"}],
        "album": {"id": ALBUM_ID, "title": "Performance Album"},
        "artwork": {"url": f"{APP_URL}{COVER_PATH}", "cacheKey": "smoke-cover"},
        "durationMs": 24_000,
        "isFavorite": False,
        "publishedAt": "2026-08-02T00:00:00.000Z",
    }


TRACKS = [make_track(index) for index in range(1, 101)]


def positive_int_from_environment(name: str, default: int, *, maximum: int) -> int:
    value = os.environ.get(name)
    if value is None:
        return default
    try:
        parsed = int(value)
    except ValueError as error:
        raise ValueError(f"{name} must be an integer") from error
    if not 1 <= parsed <= maximum:
        raise ValueError(f"{name} must be between 1 and {maximum}")
    return parsed


def positive_float_from_environment(name: str, default: float) -> float:
    value = os.environ.get(name)
    if value is None:
        return default
    try:
        parsed = float(value)
    except ValueError as error:
        raise ValueError(f"{name} must be a number") from error
    if not math.isfinite(parsed) or parsed <= 0:
        raise ValueError(f"{name} must be a finite number greater than zero")
    return parsed


def cpu_throttle_rate_from_environment() -> float:
    value = os.environ.get("XYMUSIC_SMOKE_CPU_THROTTLE")
    if value is None:
        return 1
    try:
        parsed = float(value)
    except ValueError as error:
        raise ValueError("XYMUSIC_SMOKE_CPU_THROTTLE must be a number") from error
    if not math.isfinite(parsed) or not 1 <= parsed <= 8:
        raise ValueError("XYMUSIC_SMOKE_CPU_THROTTLE must be between 1 and 8")
    return parsed


LYRIC_LINE_COUNT = positive_int_from_environment("XYMUSIC_SMOKE_LYRIC_LINES", 12, maximum=2_000)
LYRIC_LINE_SPACING_SECONDS = positive_float_from_environment(
    "XYMUSIC_SMOKE_LYRIC_LINE_SPACING_SECONDS",
    2,
)
RAPID_LYRIC_LINE_INTERVAL_SECONDS = 0.25
CPU_THROTTLE_RATE = cpu_throttle_rate_from_environment()


def make_word_lrc() -> str:
    lines: list[str] = []
    word_spacing = LYRIC_LINE_SPACING_SECONDS / 4
    for index in range(LYRIC_LINE_COUNT):
        start = index * LYRIC_LINE_SPACING_SECONDS
        lines.append(
            f"[{timestamp(start)}]"
            f"<{timestamp(start)}>Frame"
            f"<{timestamp(start + word_spacing)}> stable"
            f"<{timestamp(start + word_spacing * 2)}> while"
            f"<{timestamp(start + word_spacing * 3)}> playing"
        )
    return "\n".join(lines)


def timestamp(seconds: float) -> str:
    minutes, remainder = divmod(seconds, 60)
    return f"{int(minutes):02d}:{remainder:05.2f}"


WORD_LRC = make_word_lrc()


def make_silent_wav(duration_seconds: int = 26, sample_rate: int = 8_000) -> bytes:
    sample_count = duration_seconds * sample_rate
    pcm = b"\x00\x00" * sample_count
    byte_rate = sample_rate * 2
    return b"".join(
        [
            b"RIFF",
            struct.pack("<I", 36 + len(pcm)),
            b"WAVEfmt ",
            struct.pack("<IHHIIHH", 16, 1, 1, sample_rate, byte_rate, 2, 16),
            b"data",
            struct.pack("<I", len(pcm)),
            pcm,
        ]
    )


AUDIO_BYTES = make_silent_wav()


class LocalApi:
    def __init__(self) -> None:
        self.requests: list[dict[str, object]] = []
        self.contract_failures: list[str] = []

    def handle(self, route: Route) -> None:
        request = route.request
        parsed = urlparse(request.url)
        path = parsed.path
        method = request.method
        query = parse_qs(parsed.query)
        self.requests.append({"method": method, "path": path, "query": query})

        if path == COVER_PATH and method == "GET":
            route.fulfill(
                content_type="image/svg+xml",
                body='<svg xmlns="http://www.w3.org/2000/svg" width="400" height="400">'
                     '<rect width="400" height="400" fill="#384fa5"/><circle cx="165" cy="210" r="140" fill="#e78468"/></svg>',
            )
            return
        if path not in {"/api/v1/auth/login", STREAM_PATH}:
            authorization = request.headers.get("authorization")
            if authorization != f"Bearer {ACCESS_TOKEN}":
                self.contract_failures.append(f"Missing bearer token for {method} {path}")

        if method == "POST" and path == "/api/v1/auth/login":
            body = self._json_body(request, "login")
            if body.get("username") != "performance" or body.get("password") != "performance":
                self.contract_failures.append("Login request did not contain the smoke credentials")
            device = body.get("device")
            if not isinstance(device, dict) or not device.get("installationId") or device.get("platform") != "WINDOWS":
                self.contract_failures.append("Login request did not contain a valid Windows device payload")
            self._json(
                route,
                {
                    "user": {
                        "id": "performance-user",
                        "username": "performance",
                        "displayName": "Performance Smoke",
                        "bio": None,
                        "role": "USER",
                        "version": 1,
                    },
                    "tokens": {"accessToken": ACCESS_TOKEN, "refreshToken": "performance-smoke-refresh"},
                },
            )
            return

        if method == "GET" and path == "/api/v1/tracks":
            if query.get("albumId") == [ALBUM_ID]:
                self._json(route, {"items": TRACKS, "nextCursor": None})
            else:
                self._json(route, {"items": [], "nextCursor": None})
            return

        if method == "GET" and path == "/api/v1/playlists":
            self._json(route, {"items": [], "nextCursor": None})
            return

        if path == "/api/v1/library/playback-snapshot":
            if method == "GET":
                if set(query) - {"afterRevision", "afterOccurredAt", "excludePauseId"}:
                    self.contract_failures.append(f"Unexpected playback snapshot filters: {query}")
                self._json(route, {"snapshot": None})
                return
            if method == "PUT":
                body = self._json_body(request, "playback snapshot")
                if not body.get("queueId") or body.get("state") not in {"PLAYING", "PAUSED", "COMPLETED", "INACTIVE"}:
                    self.contract_failures.append("Playback snapshot needs a queue and a valid state")
                route.fulfill(status=204)
                return

        if method == "POST" and path == "/api/v1/albums/random":
            if self._json_body(request, "random albums").get("limit") != 5:
                self.contract_failures.append("Random albums request did not ask for five items")
            self._json(route, {"items": []})
            return

        if method == "POST" and path == "/api/v1/tracks/random":
            if self._json_body(request, "random tracks").get("limit") != 10:
                self.contract_failures.append("Random tracks request did not ask for ten items")
            self._json(route, {"items": TRACKS[:10]})
            return

        if method == "GET" and path == "/api/v1/library/history":
            if query.get("limit") != ["50"]:
                self.contract_failures.append(f"History request used an unexpected limit: {query}")
            if "cursor" not in query:
                self._json(route, {"items": [{"track": track} for track in TRACKS[:50]], "nextCursor": HISTORY_CURSOR})
            elif query.get("cursor") == [HISTORY_CURSOR]:
                self._json(route, {"items": [{"track": track} for track in TRACKS[50:]], "nextCursor": None})
            else:
                self.contract_failures.append(f"History request used an unexpected cursor: {query}")
                self._json(route, {"items": [], "nextCursor": None})
            return

        if method == "POST" and re.fullmatch(r"/api/v1/tracks/track-\d+/playback", path):
            body = self._json_body(request, "playback grant")
            if body != {}:
                self.contract_failures.append("Playback grant request must not contain a quality or codec selector")
            self._json(
                route,
                {
                    "trackId": TRACK_ID,
                    "streamUrl": f"{STREAM_PATH}?ticket=performance",
                    "expiresAt": "2099-01-01T00:00:00.000Z",
                    "mimeType": "audio/wav",
                    "codec": "pcm_s16le",
                    "container": "wav",
                    "bitrate": 128000,
                    "sampleRate": 8000,
                    "contentLength": len(AUDIO_BYTES),
                },
            )
            return

        if method == "PUT" and re.fullmatch(r"/api/v1/library/history/track-\d+", path):
            body = self._json_body(request, "playback history")
            if not isinstance(body.get("playbackSessionId"), str) or not body.get("playbackSessionId"):
                self.contract_failures.append("Playback history request did not contain a session id")
            if not isinstance(body.get("positionMs"), (int, float)) or body["positionMs"] < 0:
                self.contract_failures.append("Playback history request did not contain a valid position")
            if body.get("event") not in {"STARTED", "PROGRESS", "PAUSED", "COMPLETED"}:
                self.contract_failures.append("Playback history request did not contain a valid event")
            if not request.headers.get("idempotency-key"):
                self.contract_failures.append("Playback history request did not contain an idempotency key")
            route.fulfill(status=204)
            return

        if method == "GET" and path == f"/api/v1/tracks/{TRACK_ID}":
            detail = {
                **TRACKS[0],
                "lyric": {
                    "id": "lyric-1",
                    "trackId": TRACK_ID,
                    "language": "en",
                    "format": "LRC",
                    "timing": "WORD",
                    "offsetTenths": 0,
                    "content": WORD_LRC,
                    "trackVersion": 1,
                    "updatedAt": "2026-08-02T00:00:00.000Z",
                },
            }
            self._json(route, detail)
            return

        if method == "GET" and path == STREAM_PATH:
            self._audio(route)
            return

        self.contract_failures.append(f"Unexpected API request: {method} {path}?{parsed.query}")
        self._json(route, {"error": "not mocked"}, status=404)

    def _json_body(self, request, endpoint: str) -> dict[str, object]:
        try:
            value = json.loads(request.post_data or "")
        except json.JSONDecodeError:
            self.contract_failures.append(f"{endpoint} request body was not valid JSON")
            return {}
        if not isinstance(value, dict):
            self.contract_failures.append(f"{endpoint} request body was not an object")
            return {}
        return value

    @staticmethod
    def _json(route: Route, value: object, status: int = 200) -> None:
        route.fulfill(
            status=status,
            content_type="application/json; charset=utf-8",
            body=json.dumps(value),
        )

    @staticmethod
    def _audio(route: Route) -> None:
        range_header = route.request.headers.get("range", "")
        match = re.fullmatch(r"bytes=(\d+)-(\d*)", range_header)
        if match:
            start = min(int(match.group(1)), len(AUDIO_BYTES) - 1)
            end = min(int(match.group(2)) if match.group(2) else len(AUDIO_BYTES) - 1, len(AUDIO_BYTES) - 1)
            body = AUDIO_BYTES[start:end + 1]
            route.fulfill(
                status=206,
                body=body,
                headers={
                    "Content-Type": "audio/wav",
                    "Accept-Ranges": "bytes",
                    "Content-Range": f"bytes {start}-{end}/{len(AUDIO_BYTES)}",
                    "Content-Length": str(len(body)),
                },
            )
            return
        route.fulfill(
            status=200,
            body=AUDIO_BYTES,
            headers={
                "Content-Type": "audio/wav",
                "Accept-Ranges": "bytes",
                "Content-Length": str(len(AUDIO_BYTES)),
            },
        )


def start_frame_sampler(page: Page, name: str) -> None:
    page.evaluate(
        """name => {
          const samplers = window.__xymusicFrameSamplers ??= {};
          const samples = [];
          let previous = performance.now();
          const tick = now => {
            samples.push(now - previous);
            previous = now;
            samplers[name].frame = requestAnimationFrame(tick);
          };
          samplers[name] = { samples, frame: requestAnimationFrame(tick) };
        }""",
        name,
    )


def stop_frame_sampler(page: Page, name: str) -> dict[str, float | int]:
    return page.evaluate(
        """name => {
          const sampler = window.__xymusicFrameSamplers?.[name];
          if (!sampler) return { count: 0, p95: 0, max: 0, over50: 0 };
          cancelAnimationFrame(sampler.frame);
          const samples = sampler.samples.slice(1).sort((left, right) => left - right);
          const percentile = ratio => samples.length ? samples[Math.min(samples.length - 1, Math.floor((samples.length - 1) * ratio))] : 0;
          return {
            count: samples.length,
            median: Number(percentile(0.5).toFixed(2)),
            p95: Number(percentile(0.95).toFixed(2)),
            max: Number((samples.at(-1) ?? 0).toFixed(2)),
            over50: samples.filter(value => value > 50).length,
          };
        }""",
        name,
    )


def observe_first_open(page: Page) -> None:
    """Include long frames that start before a boundary and finish after it."""
    page.evaluate("""({threshold, duration}) => {
      const state = { samples: 0, clicks: 0, durationMs: null, frames: [] };
      const mounts = new MutationObserver(records => {
        for (const record of records) {
          for (const node of record.addedNodes) {
            if (node instanceof Element && node.matches('.playback-effects-warmup')) state.samples++;
          }
        }
      });
      mounts.observe(document.querySelector('.app-shell'), { childList: true, subtree: true });
      const timing = new PerformanceObserver(list => {
        for (const entry of list.getEntries()) {
          if (entry.name === 'click' && entry.startTime >= state.startedAt)
            state.durationMs = entry.duration;
        }
      });
      timing.observe({type: 'event', durationThreshold: threshold});
      let previous;
      const tick = now => {
        if (state.clicks && previous !== undefined && now > state.startedAt) {
          state.frames.push({start: previous - state.startedAt, gap: now - previous});
          if (now >= state.startedAt + duration) return;
        }
        previous = now;
        frame = requestAnimationFrame(tick);
      };
      let frame = requestAnimationFrame(tick);
      document.addEventListener('click', function onOpen(event) {
        if (!event.target.closest('.now-playing, .player-art')) return;
        state.clicks++;
        state.startedAt = event.timeStamp;
        document.removeEventListener('click', onOpen, true);
      }, true);
      window.stopPlaybackObservation = () => {
        cancelAnimationFrame(frame);
        timing.disconnect();
        mounts.disconnect();
        delete window.stopPlaybackObservation;
        return state;
      };
    }""", {"threshold": FIRST_OPEN_EVENT_THRESHOLD_MS, "duration": PLAYBACK_TRANSITION_MS})


def verify_first_open(first_open: dict, frame_ms: float) -> None:
    require(first_open["clicks"] == 1 and first_open["samples"] == 1,
            f"Expected one preparation before the first click: {first_open}")
    # Event Timing can finish before the lyric layer has even been rasterized.
    if first_open["durationMs"] is not None and CPU_THROTTLE_RATE == 1:
        require(first_open["durationMs"] <= FIRST_OPEN_BUDGET_MS,
                f"First playback click stalled: {first_open}")
    frames = first_open["frames"]
    require(frames and frames[0]["start"] <= 0
            and frames[-1]["start"] + frames[-1]["gap"] >= PLAYBACK_TRANSITION_MS,
            f"Incomplete first-open frame coverage: {frames}")
    for key, end in (("early", FIRST_OPEN_EARLY_MS), ("full", PLAYBACK_TRANSITION_MS)):
        gaps = [frame["gap"] for frame in frames if frame["start"] < end]
        first_open[key] = {
            "windowMs": end,
            "count": len(gaps),
            "max": round(max(gaps), 2),
            "estimatedMissedFrames": sum(max(0, round(gap / frame_ms) - 1) for gap in gaps),
        }
    if CPU_THROTTLE_RATE == 1:
        require(first_open["full"]["max"] <= max(50, frame_ms * 4),
                f"First playback animation stalled: {first_open['early']}, {first_open['full']}")


def sample_highlight_widths(page: Page, count: int = 8) -> list[float]:
    return page.evaluate(
        r"""async sampleCount => {
          const readProgress = () => {
            const overlay = document.querySelector('.lyric-line.active .word-by-word-lyric-overlay');
            if (!overlay) return 0;
            // Each merged rectangle is M left top H right V bottom H left Z.
            // Read the inline path without forcing layout during frame sampling.
            const path = overlay.style.clipPath;
            const rectangles = path.match(/M[^Z]+Z/g) ?? [];
            if (!rectangles.length) throw Error('Missing lyric clip rectangles: ' + path);
            let width = 0;
            for (const rectangle of rectangles) {
              const coords = rectangle.match(/[-+]?(?:\d+\.?\d*|\.\d+)(?:e[-+]?\d+)?/gi);
              if (coords?.length !== 5) throw Error('Invalid lyric clip rectangle: ' + rectangle);
              width += Math.max(0, Number(coords[2]) - Number(coords[0]));
            }
            return width;
          };
          const samples = [];
          for (let index = 0; index < sampleCount; index += 1) {
            await new Promise(requestAnimationFrame);
            samples.push(readProgress());
          }
          return samples;
        }""",
        count,
    )


def measure_transitions(page: Page, actions: list[str], frame_ms: float) -> list[dict]:
    """Include the first frame after the click and retain each run so intermittent stalls are visible."""
    return page.evaluate(
        """async ({actions, frameMs, playbackMs}) => {
          const frame = () => new Promise(requestAnimationFrame);
          const durations = {open: playbackMs, close: playbackMs, recent: 340, discover: 340};
          const selectors = {
            open: '.player-art', close: '.lyrics-collapse',
            recent: '.sidebar-nav [aria-label="最近播放"]', discover: '.sidebar-nav [aria-label="发现音乐"]',
          };
          const expected = {
            open: '.lyrics-view .lyric-line', close: '.lyrics-surface:not(.visible)',
            recent: '.track-table', discover: '.random-track-card',
          };
          const report = [];
          const measure = Range.prototype.getClientRects;
          let ranges = 0;
          Range.prototype.getClientRects = function() { ranges++; return measure.call(this); };
          try {
            for (const action of actions) {
              const button = document.querySelector(selectors[action]);
              if (!button) throw Error(`Missing ${action} control`);
              ranges = 0;
              const gaps = [];
              let previous = await frame();
              const end = previous + durations[action] + 50;
              button.click();
              while (previous < end) {
                const now = await frame();
                gaps.push(now - previous);
                previous = now;
              }
              await new Promise(resolve => setTimeout(resolve, 100));
              if (!document.querySelector(expected[action]) || (action === 'close' && document.querySelector('.lyrics-view')))
                throw Error(`Did not finish ${action}`);
              if (action === 'open') {
                const refs = window.__lyricWindows ??= [];
                refs.push(new WeakRef(document.querySelector('.lyrics-scroll')));
              }
              gaps.sort((a, b) => a - b);
              report.push({action, frames: gaps.length, ranges,
                estimatedMissedFrames: gaps.reduce((n, gap) => n + Math.max(0, Math.round(gap/frameMs) - 1), 0),
                median: +gaps[Math.floor(gaps.length / 2)].toFixed(2),
                p95: +gaps[Math.ceil(gaps.length * .95) - 1].toFixed(2),
                max: +gaps.at(-1).toFixed(2)});
            }
          } finally {
            Range.prototype.getClientRects = measure;
          }
          return report;
        }""",
        {"actions": actions, "frameMs": frame_ms, "playbackMs": PLAYBACK_TRANSITION_MS},
    )


def assert_transitions(runs: list[dict], frame_ms: float) -> None:
    for action in ("open", "close", "recent", "discover"):
        group = [run for run in runs if run["action"] == action]
        require(bool(group), f"Missing {action} measurements")
        # Compare against steady playback in this browser, including on high refresh displays.
        stalled = [run for run in group if run["median"] > frame_ms * 1.6 or run["max"] > max(50, frame_ms * 4)]
        require(len(stalled) < (len(group) + 1) // 2, f"Repeated {action} stalls: {stalled}")
    for run in runs:
        if run["action"] == "open":
            lines = math.ceil(0.55 / LYRIC_LINE_SPACING_SECONDS) + 2
            require(run["ranges"] <= lines * len("Frame stable while playing"), f"Excess lyric measurements: {run}")


def verify_playback_geometry(page: Page) -> None:
    page.wait_for_function(
        """() => {
          const cover = document.querySelector('.player-art')?.getBoundingClientRect();
          const target = document.querySelector('.lyrics-cover-space')?.getBoundingClientRect();
          const active = document.querySelector('.lyric-line.active .word-by-word-lyric-text');
          const overlay = active?.querySelector('.word-by-word-lyric-overlay');
          if (!cover || !target || target.width <= 0 || !overlay) return false;
          const source = active.getBoundingClientRect();
          const highlight = overlay.getBoundingClientRect();
          return source.width > 0 && source.height > 0 && getComputedStyle(overlay).clipPath.startsWith('path(')
            && ['left', 'top', 'width', 'height'].every(key =>
              Math.abs(cover[key] - target[key]) < 1 && Math.abs(source[key] - highlight[key]) < 1);
        }""",
        timeout=3_000,
    )


def verify_lyric_window(page: Page) -> dict[str, int]:
    """Check content at both ends and through a window shift, including keyboard focus."""
    scroll = page.locator(".lyrics-scroll")
    rows = scroll.locator(".lyric-line")
    logical = int(scroll.get_attribute("data-line-count") or "0")
    require(logical == LYRIC_LINE_COUNT, f"Unexpected lyric count: {logical}")
    # A viewport of 50px minimum-height lines, with 16 buffered on each side.
    capacity = math.ceil(page.locator(".lyrics-panel").evaluate("panel => panel.clientHeight") / 50) + 32
    rendered = rows.count()
    require(0 < rendered <= min(80, logical), f"Unbounded lyric DOM: {rendered} of {logical}")
    require(rendered == min(capacity, logical), f"Wrong lyric window: {rendered} of {logical}, expected capacity {capacity}")
    if logical > capacity:
        scroll.focus()
        page.keyboard.press("End")
        last = scroll.locator(f'[data-line-index="{logical - 1}"]')
        page.wait_for_function("() => { const el = document.querySelector('.lyrics-scroll'); return el.scrollHeight - el.clientHeight - el.scrollTop <= 1; }", timeout=2_000)
        last.wait_for(state="attached", timeout=2_000)
        require(last.inner_text().strip() == "Frame stable while playing", "Last line text changed")
        require(rows.count() == capacity, "Unexpected lyric window at the last line")
        page.keyboard.press("Home")
        page.wait_for_function("() => document.querySelector('.lyrics-scroll').scrollTop === 0", timeout=2_000)
        scroll.locator('[data-line-index="0"]').wait_for(state="attached", timeout=2_000)
        scroll.locator('[data-line-index="32"]').focus()
        target = min(52, logical - 1)
        for _ in range(32, target):
            page.keyboard.press("Tab")
        focused = page.evaluate("document.activeElement?.dataset.lineIndex")
        require(focused == str(target), f"Tab lost the lyric position at {focused}")
        scroll.evaluate("el => { el.scrollTop = 0; }")
        scroll.locator('[data-line-index="0"]').wait_for(state="attached", timeout=2_000)
    return {"logicalLines": logical, "renderedLines": rendered}


def scroll_virtual_list(page: Page) -> dict[str, object]:
    return page.evaluate(
        """async () => {
          const group = document.querySelector('.track-row-group');
          if (!group) throw new Error('Track row group is unavailable');
          let scroller = group.parentElement;
          while (scroller && !['auto', 'scroll'].includes(getComputedStyle(scroller).overflowY)) scroller = scroller.parentElement;
          const target = scroller ?? document.scrollingElement;
          if (!target) throw new Error('Scrollable parent is unavailable');
          const maximum = Math.max(0, target.scrollHeight - target.clientHeight);
          await new Promise(resolve => {
            let step = 0;
            const steps = 72;
            const tick = () => {
              target.scrollTop = maximum * (step / steps);
              target.dispatchEvent(new Event('scroll'));
              step += 1;
              if (step <= steps) requestAnimationFrame(tick);
              else resolve();
            };
            requestAnimationFrame(tick);
          });
          await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
          return { tagName: target.tagName, maximum, scrollTop: target.scrollTop };
        }"""
    )


def assert_frame_data(name: str, metric: dict[str, float | int]) -> None:
    if metric["count"] < 30:
        raise AssertionError(f"{name} frame sampling returned too few frames: {metric}")
    if metric["p95"] > 50:
        raise AssertionError(f"{name} frame sampling p95 exceeded 50 ms: {metric}")
    if metric["over50"] > max(2, int(metric["count"]) // 20):
        raise AssertionError(f"{name} frame sampling had too many frames above 50 ms: {metric}")


def require(condition: bool, message: str) -> None:
    if not condition:
        raise AssertionError(message)


def verify_required_requests(api: LocalApi) -> None:
    observed = {(str(item["method"]), str(item["path"])) for item in api.requests}
    required = {
        ("POST", "/api/v1/auth/login"),
        ("POST", f"/api/v1/tracks/{TRACK_ID}/playback"),
        ("GET", STREAM_PATH),
        ("PUT", f"/api/v1/library/history/{TRACK_ID}"),
        ("GET", f"/api/v1/tracks/{TRACK_ID}"),
        ("GET", "/api/v1/library/history"),
    }
    missing = sorted(required - observed)
    if missing:
        api.contract_failures.append(f"Required API requests were not observed: {missing}")
    history_queries = [item["query"] for item in api.requests if item["path"] == "/api/v1/library/history"]
    expected_history_queries = [
        {"limit": ["50"]},
        {"limit": ["50"], "cursor": [HISTORY_CURSOR]},
    ] + [{"limit": ["50"]}] * PAGE_SWITCH_COUNT
    if history_queries != expected_history_queries:
        api.contract_failures.append(f"History pagination requests were unexpected: {history_queries}")
    if sum(item["path"] == f"/api/v1/tracks/{TRACK_ID}" for item in api.requests) != 1:
        api.contract_failures.append("Reopening the same track fetched lyrics again")
    artwork = [item["query"] for item in api.requests if item["path"] == COVER_PATH]
    if {"size": ["128"]} not in artwork or {"size": ["512"]} not in artwork:
        api.contract_failures.append(f"Missing thumbnail or expanded artwork request: {artwork}")


def main() -> None:
    ARTIFACTS.mkdir(parents=True, exist_ok=True)
    app_url = urlparse(APP_URL)
    if app_url.scheme not in {"http", "https"} or not app_url.hostname:
        raise ValueError("XYMUSIC_SMOKE_APP_URL must be an absolute HTTP(S) URL")
    server_port = app_url.port or (443 if app_url.scheme == "https" else 80)
    report: dict[str, object] = {
        "appUrl": APP_URL,
        "cpuThrottleRate": CPU_THROTTLE_RATE,
        "startedAt": datetime.now(timezone.utc).isoformat(),
        "metrics": {},
        "virtualization": {},
        "consoleErrors": [],
        "pageErrors": [],
        "requestFailures": [],
        "contractFailures": [],
    }
    api = LocalApi()

    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(headless=True, channel=os.environ.get("XYMUSIC_SMOKE_CHANNEL"))
        try:
            context = browser.new_context(viewport={"width": 1440, "height": 900}, device_scale_factor=1)
            page = context.new_page()
            metrics_session = context.new_cdp_session(page)
            metrics_session.send("Performance.enable")

            def sample_resources() -> dict[str, int | float]:
                metrics = {item["name"]: item["value"] for item in metrics_session.send("Performance.getMetrics")["metrics"]}
                return {key: metrics[key] for key in ("Nodes", "JSHeapUsedSize", "TaskDuration", "LayoutDuration", "RecalcStyleDuration")}

            if CPU_THROTTLE_RATE > 1:
                context.new_cdp_session(page).send(
                    "Emulation.setCPUThrottlingRate",
                    {"rate": CPU_THROTTLE_RATE},
                )
            console_errors = report["consoleErrors"]
            page_errors = report["pageErrors"]
            request_failures = report["requestFailures"]
            assert isinstance(console_errors, list)
            assert isinstance(page_errors, list)
            assert isinstance(request_failures, list)
            page.on("console", lambda message: console_errors.append(message.text) if message.type == "error" else None)
            page.on("pageerror", lambda error: page_errors.append(str(error)))
            page.on("requestfailed", lambda request: request_failures.append(f"{request.method} {request.url}: {request.failure}"))
            page.route("**/api/v1/**", api.handle)

            page.goto(APP_URL, wait_until="networkidle", timeout=20_000)
            page.locator(".login-card").wait_for(state="visible", timeout=10_000)
            page.locator(".server-protocol select").select_option(app_url.scheme)
            page.locator(".server-host input").fill(app_url.hostname)
            page.locator(".server-port input").fill(str(server_port))
            page.locator('input[autocomplete="username"]').fill("performance")
            page.locator('input[autocomplete="current-password"]').fill("performance")
            page.locator("button.login-submit").click()
            page.locator(".random-track-card .random-track-main").first.wait_for(timeout=15_000)
            report["homeScripts"] = page.evaluate(
                "() => performance.getEntriesByType('resource').map(r => new URL(r.name).pathname).filter(p => p.endsWith('.js'))"
            )

            require(
                not page.evaluate("document.documentElement.scrollWidth > document.documentElement.clientWidth"),
                "Authenticated desktop view has horizontal overflow",
            )

            observe_first_open(page)
            page.locator(".random-track-card .random-track-main").first.click()
            page.locator(".player-bar").wait_for(timeout=10_000)
            progress_input = page.locator(".player-bar .progress-row input")
            progress_input.wait_for(timeout=10_000)
            page.wait_for_function(
                """() => {
                  const input = document.querySelector('.player-bar .progress-row input');
                  return input instanceof HTMLInputElement && Number(input.value) > 0.15;
                }""",
                timeout=15_000,
            )
            report["playbackProgress"] = {
                "value": progress_input.input_value(),
                "ariaValueText": progress_input.get_attribute("aria-valuetext"),
            }
            start_frame_sampler(page, "playback")
            page.wait_for_timeout(2_000)
            playback_frames = stop_frame_sampler(page, "playback")
            assert_frame_data("playback", playback_frames)
            report["metrics"] = {"playbackFrames": playback_frames}

            report["beforeLyrics"] = sample_resources()
            require(page.locator(".playback-effects-warmup, .lyrics-view").count() == 0,
                    "Preparation must release its sample and leave the playback page unmounted")
            page.evaluate("""() => {
              window.lyricEntrances = [];
              document.addEventListener('transitionrun', function track(event) {
                if (event.propertyName === 'transform' && event.target.matches(
                  '.lyrics-panel, .lyrics-loading, .lyrics-scroll-frame, .lyrics-empty'
                )) window.lyricEntrances.push(event.target.className);
                if (event.target.matches('.lyrics-surface') && !event.target.matches('.visible'))
                  document.removeEventListener('transitionrun', track);
              });
            }""")
            page.locator(".now-playing").click()
            page.locator(".lyrics-view").wait_for(timeout=10_000)
            page.locator(".lyrics-view .lyric-word").first.wait_for(timeout=10_000)
            rendered_lyric_lines = page.locator(".lyrics-view .lyric-line").count()
            report["afterLyrics"] = sample_resources()
            page.wait_for_selector(".lyric-line.active .word-by-word-lyric-overlay", state="attached", timeout=8_000)
            widths = sample_highlight_widths(page)
            require(
                any(end > start for start, end in zip(widths, widths[1:])),
                f"Word highlight did not advance during playback: {widths}",
            )
            scroll = page.locator(".lyrics-scroll")
            start_scroll = scroll.evaluate("el => el.scrollTop")
            start_frame_sampler(page, "lyrics")
            page.wait_for_timeout(2_000)
            lyrics_frames = stop_frame_sampler(page, "lyrics")
            assert_frame_data("lyrics", lyrics_frames)
            first_open = page.evaluate("window.stopPlaybackObservation()")
            report["firstOpen"] = first_open
            frame_ms = float(playback_frames["median"])
            require(frame_ms > 0, "Unable to measure the display cadence")
            verify_first_open(first_open, frame_ms)
            entrances = page.evaluate("window.lyricEntrances")
            require(entrances == ["lyrics-panel"], f"Unexpected lyric entrances: {entrances}")
            scroll_delta = scroll.evaluate("el => el.scrollTop") - start_scroll
            if LYRIC_LINE_SPACING_SECONDS < RAPID_LYRIC_LINE_INTERVAL_SECONDS and LYRIC_LINE_COUNT * LYRIC_LINE_SPACING_SECONDS >= 6:
                require(scroll_delta > 0, "Dense lyrics did not advance the scroll position")
            page.screenshot(path=str(LYRICS_SCREENSHOT_PATH), full_page=False)
            report["metrics"] = {"playbackFrames": playback_frames, "lyricsFrames": lyrics_frames}
            report["lyrics"] = {
                "configuredLines": LYRIC_LINE_COUNT,
                "renderedLines": rendered_lyric_lines,
                "entrances": entrances,
                "lineSpacingSeconds": LYRIC_LINE_SPACING_SECONDS,
                "highlightWidths": widths,
                "autoFollowScrollDelta": scroll_delta,
            }

            transitions = measure_transitions(page, ["close"] + ["open", "close"] * REOPEN_COUNT + ["recent"], frame_ms)
            report["transitions"] = transitions
            page.locator('.track-table[aria-rowcount="51"]').wait_for(timeout=10_000)
            page.evaluate(
                """() => {
                  const main = document.querySelector('main.main-view');
                  if (!(main instanceof HTMLElement)) throw new Error('Main scroll container is unavailable');
                  main.scrollTop = Math.max(0, main.scrollHeight - main.clientHeight);
                }"""
            )
            table = page.locator('.track-table[aria-rowcount="101"]')
            table.wait_for(timeout=10_000)
            virtual_group = page.locator('.track-row-group[data-virtualized="true"]')
            virtual_group.wait_for(timeout=5_000)
            initial_rows = virtual_group.locator(".track-row").count()
            require(0 < initial_rows <= 40, f"Virtualized list rendered an unbounded initial row count: {initial_rows}")

            page.wait_for_timeout(250)
            start_frame_sampler(page, "virtualScroll")
            scroll_info = scroll_virtual_list(page)
            virtual_frames = stop_frame_sampler(page, "virtualScroll")
            assert_frame_data("virtual-scroll", virtual_frames)
            rendered_indices = virtual_group.locator(".track-row").evaluate_all(
                "rows => rows.map(row => Number(row.getAttribute('aria-rowindex'))).filter(Number.isFinite)"
            )
            require(any(index > 80 for index in rendered_indices), f"Virtual list did not advance after scrolling: {rendered_indices}")
            require(
                not page.evaluate("document.documentElement.scrollWidth > document.documentElement.clientWidth"),
                "Virtualized long-list view has horizontal overflow",
            )
            report["metrics"] = {
                "playbackFrames": playback_frames,
                "lyricsFrames": lyrics_frames,
                "virtualScrollFrames": virtual_frames,
            }
            report["virtualization"] = {
                "initialRenderedRows": initial_rows,
                "renderedRowIndicesAfterScroll": rendered_indices,
                "scroll": scroll_info,
            }
            transitions.extend(measure_transitions(page, ["discover", "recent"] * PAGE_SWITCH_COUNT, frame_ms))
            assert_transitions(transitions, frame_ms)
            # Only the in-page measurements above own these weak references.
            # Locator handles can keep removed nodes alive through the test driver.
            metrics_session.send("HeapProfiler.collectGarbage")
            retained = page.evaluate("window.__lyricWindows.filter(ref => ref.deref()).length")
            report["retainedLyricWindows"] = retained
            require(retained == 0, f"Closed lyric lists still retained: {retained}")
            page.screenshot(path=str(SCREENSHOT_PATH), full_page=True)
            page.locator(".now-playing").click()
            page.wait_for_selector(".lyrics-surface.opaque")
            verify_playback_geometry(page)
            page.set_viewport_size({"width": 1024, "height": 680})
            verify_playback_geometry(page)
            page.keyboard.press("Escape")
            page.wait_for_selector(".lyrics-surface:not(.visible)", state="attached")
            page.evaluate("document.querySelector('.now-playing').click()")
            page.wait_for_selector(".lyrics-surface.opaque")
            verify_playback_geometry(page)
            report["lyricWindow"] = verify_lyric_window(page)
            page.keyboard.press("Escape")
            page.locator(".lyrics-view").wait_for(state="detached", timeout=5_000)

            verify_required_requests(api)
            report["contractFailures"] = api.contract_failures
            require(not api.contract_failures, "; ".join(api.contract_failures))
            require(not console_errors, f"Browser console errors: {console_errors}")
            require(not page_errors, f"Browser page errors: {page_errors}")
            require(not request_failures, f"Browser request failures: {request_failures}")
        except Exception as error:
            report["failure"] = str(error)
            raise
        finally:
            report["finishedAt"] = datetime.now(timezone.utc).isoformat()
            report["apiRequests"] = api.requests
            report["contractFailures"] = api.contract_failures
            REPORT_PATH.write_text(json.dumps(report, ensure_ascii=True, indent=2), encoding="utf-8")
            browser.close()


if __name__ == "__main__":
    main()
