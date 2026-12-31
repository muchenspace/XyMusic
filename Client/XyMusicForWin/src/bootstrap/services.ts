import { createCancellation } from "../infrastructure/scheduling/BrowserCancellation";
import type { ApplicationServices } from "../application/services";
import { CatalogUseCases } from "../application/use-cases/CatalogUseCases";
import { FavoriteUseCases } from "../application/use-cases/FavoriteUseCases";
import { LibraryUseCases } from "../application/use-cases/LibraryUseCases";
import { MemoriesUseCases } from "../application/use-cases/MemoriesUseCases";
import { PlaybackUseCases } from "../application/use-cases/PlaybackUseCases";
import { PlaybackStateUseCases } from "../application/use-cases/PlaybackStateUseCases";
import { PlaylistUseCases } from "../application/use-cases/PlaylistUseCases";
import { QueueLoadingUseCases } from "../application/use-cases/QueueLoadingUseCases";
import { PlaybackGrantCache } from "../application/services/PlaybackGrantCache";
import { PlaybackDesktopIntegration } from "../application/services/PlaybackDesktopIntegration";
import { DesktopWindowController } from "../application/services/DesktopWindowController";
import { DesktopLyricsController } from "../application/services/DesktopLyricsController";
import { HomeFeedService } from "../application/services/HomeFeedService";
import { LibraryBrowserService } from "../application/services/LibraryBrowserService";
import { LyricsCacheService } from "../application/services/LyricsCacheService";
import { ArtworkPaletteService } from "../application/services/ArtworkPaletteService";
import { LyricsPreferencePersistence } from "../application/services/LyricsPreferencePersistence";
import { PlaybackStatePersistence } from "../application/services/PlaybackStatePersistence";
import { PlaybackPreferences } from "../application/services/PlaybackPreferences";
import { PlaybackSession } from "../application/services/PlaybackSession";
import { PlaybackHandoff } from "../application/services/PlaybackHandoff";
import { SessionUseCases } from "../application/use-cases/SessionUseCases";
import { HtmlAudioPlayer } from "../infrastructure/audio/HtmlAudioPlayer";
import { BrowserArtworkPaletteExtractor } from "../infrastructure/media/BrowserArtworkPaletteExtractor";
import { WindowsMediaBridge } from "../infrastructure/windows/WindowsMediaBridge";
import { TauriDesktopWindow } from "../infrastructure/windows/TauriDesktopWindow";
import { TauriDesktopLyrics } from "../infrastructure/windows/TauriDesktopLyrics";
import { ApiClient } from "../infrastructure/http/ApiClient";
import { decodeLyrics } from "../infrastructure/lyrics/decodeLyrics";
import { HttpCatalogRepository } from "../infrastructure/repositories/HttpCatalogRepository";
import { HttpLibraryRepository } from "../infrastructure/repositories/HttpLibraryRepository";
import { HttpMemoriesRepository } from "../infrastructure/repositories/HttpMemoriesRepository";
import { HttpPlaybackRepository } from "../infrastructure/repositories/HttpPlaybackRepository";
import { HttpPlaylistRepository } from "../infrastructure/repositories/HttpPlaylistRepository";
import { HttpSessionRepository } from "../infrastructure/repositories/HttpSessionRepository";
import { LocalPlaybackStateRepository } from "../infrastructure/playback/LocalPlaybackStateRepository";
import { LocalPlayerPreferences } from "../infrastructure/playback/LocalPlayerPreferences";
import { LocalUserInterfacePreferences } from "../infrastructure/preferences/LocalUserInterfacePreferences";
import { TauriNotifier } from "../infrastructure/desktop/TauriNotifier";
import { TauriDiagnostics } from "../infrastructure/diagnostics/TauriDiagnostics";
import { BrowserTaskScheduler } from "../infrastructure/scheduling/BrowserTaskScheduler";
import { BrowserPageLifecycle } from "../infrastructure/scheduling/BrowserPageLifecycle";
import { presentFailure } from "../presentation/utils/errorMessage";
import { BrowserSessionIdGenerator, createDesktopLyricsTransportEpoch } from "../infrastructure/scheduling/BrowserSessionIdGenerator";

export function createApplicationServices(): ApplicationServices {
  const api = new ApiClient();
  const catalog = new HttpCatalogRepository(api, decodeLyrics);
  const library = new HttpLibraryRepository(api);
  const playlists = new HttpPlaylistRepository(api);
  const playback = new HttpPlaybackRepository(api);
  const playbackUseCases = new PlaybackUseCases(playback);
  const diagnostics = new TauriDiagnostics();
  const artworkPalette = new ArtworkPaletteService(createCancellation, new BrowserArtworkPaletteExtractor());
  const localPlayback = new LocalPlaybackStateRepository();
  const playbackState = new PlaybackStateUseCases(localPlayback);
  const sessionIds = new BrowserSessionIdGenerator();
  const scheduler = new BrowserTaskScheduler();
  const audio = new HtmlAudioPlayer();
  const playerPreferences = new LocalPlayerPreferences();
  const playbackPersistence = new PlaybackStatePersistence(playbackState, diagnostics, scheduler, Date.now);
  const desktopPlayback = new PlaybackDesktopIntegration(new WindowsMediaBridge(), diagnostics);
  const desktopWindow = new TauriDesktopWindow();
  const desktopWindowController = new DesktopWindowController(desktopWindow, diagnostics, scheduler, presentFailure);
  const desktopLyrics = new TauriDesktopLyrics();
  const uiPreferences = new LocalUserInterfacePreferences();
  const pageLifecycle = new BrowserPageLifecycle();
  const catalogUseCases = new CatalogUseCases(catalog, playlists);
  const libraryUseCases = new LibraryUseCases(library);
  const playlistUseCases = new PlaylistUseCases(createCancellation, playlists);
  const playbackSession = new PlaybackSession(
    createCancellation,
    audio,
    playbackUseCases,
    new PlaybackGrantCache(playbackUseCases, Date.now, createCancellation),
    playbackPersistence,
    new PlaybackPreferences(audio, playerPreferences, scheduler),
    desktopPlayback,
    diagnostics,
    new TauriNotifier(),
    scheduler,
    pageLifecycle,
    sessionIds,
    presentFailure,
    Math.random,
  );
  return {
    catalog: catalogUseCases,
    library: libraryUseCases,
    memories: new MemoriesUseCases(new HttpMemoriesRepository(api), playbackSession, sessionIds),
    playlists: playlistUseCases,
    playbackSession,
    playbackHandoff: new PlaybackHandoff(
      createCancellation,
      playbackSession, playback, localPlayback, sessionIds, () => api.serverTimeIsoString(), scheduler, diagnostics,
    ),
    session: new SessionUseCases(new HttpSessionRepository(api)),
    desktopLyricsController: new DesktopLyricsController(
      desktopLyrics, uiPreferences, scheduler, pageLifecycle, createDesktopLyricsTransportEpoch(),
    ),
    desktopWindowController,
    diagnostics,
    uiPreferences,
    lyricsPreferencePersistence: new LyricsPreferencePersistence(uiPreferences, scheduler, pageLifecycle),
    homeFeed: new HomeFeedService(createCancellation, catalogUseCases, scheduler),
    libraryBrowser: new LibraryBrowserService(createCancellation, playlistUseCases),
    lyricsCache: new LyricsCacheService(createCancellation, catalog),
    artworkPalette,
    queueLoading: new QueueLoadingUseCases(createCancellation, playbackSession, catalogUseCases, playlistUseCases),
    favorites: new FavoriteUseCases(libraryUseCases),
  };
}
