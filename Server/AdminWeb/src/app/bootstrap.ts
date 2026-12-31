import type { AdminServices } from "@/presentation/admin-services";
import {
  AuthSessionCoordinator,
  type SessionCoordinationPort,
} from "@/features/auth/application/auth-session-coordinator";
import { activateHttpSession, HttpAuthGateway } from "@/features/auth/infrastructure/http-auth-gateway";
import {
  applyAdminSettings,
  clearAdminQueryCache,
  invalidateAdminJobEventQueries,
  invalidateAdminJobQueries,
  invalidateAdminMusicQueries,
  invalidateAdminSettingsDependents,
  invalidateAdminUserQueries,
  onBackgroundError,
  scanCachePort,
  trackCachePort,
} from "@/app/query-client";
import { invalidateSetupState } from "@/app/setup-status";
import { LoadDashboard } from "@/features/dashboard/application/load-dashboard";
import { HttpDashboardGateway } from "@/features/dashboard/infrastructure/http-dashboard-gateway";
import { LoadServiceReadiness } from "@/features/health/application/load-service-readiness";
import { HttpReadinessGateway } from "@/features/health/infrastructure/http-readiness-gateway";
import { JobAdminUseCases } from "@/features/jobs/application/job-admin-use-cases";
import { HttpJobAdminGateway } from "@/features/jobs/infrastructure/http-job-admin-gateway";
import { ArtworkUploadUseCase } from "@/features/music/application/artwork-upload-use-case";
import { MusicAdminUseCases } from "@/features/music/application/music-admin-use-cases";
import { SaveTrackMetadataUseCase } from "@/features/music/application/track-metadata-save";
import { BrowserChecksumPort } from "@/features/music/infrastructure/browser-checksum-port";
import { HttpMediaUploadGateway } from "@/features/music/infrastructure/http-media-upload-gateway";
import { HttpMusicAdminGateway } from "@/features/music/infrastructure/http-music-admin-gateway";
import { TagScrapingUseCases } from "@/features/scraping/application/tag-scraping-use-cases";
import { HttpTagScrapingGateway } from "@/features/scraping/infrastructure/http-tag-scraping-gateway";
import { SettingsAdminUseCases } from "@/features/settings/application/settings-admin-use-cases";
import { HttpSettingsAdminGateway } from "@/features/settings/infrastructure/http-settings-admin-gateway";
import { SetupUseCases } from "@/features/setup/application/setup-use-cases";
import { HttpSetupGateway } from "@/features/setup/infrastructure/http-setup-gateway";
import { SourceAdminUseCases } from "@/features/sources/application/source-admin-use-cases";
import { HttpSourceAdminGateway } from "@/features/sources/infrastructure/http-source-admin-gateway";
import { UserAdminUseCases } from "@/features/users/application/user-admin-use-cases";
import { HttpUserAdminGateway } from "@/features/users/infrastructure/http-user-admin-gateway";

const auth = new HttpAuthGateway();
const sessionCoordination: SessionCoordinationPort = {
  activateSession: activateHttpSession,
  clearQueryCache: () => clearAdminQueryCache(),
};
const dashboard = new LoadDashboard(new HttpDashboardGateway());
const health = new LoadServiceReadiness(new HttpReadinessGateway());
const jobs = new JobAdminUseCases(new HttpJobAdminGateway());
const musicGateway = new HttpMusicAdminGateway();
const artworkUpload = new ArtworkUploadUseCase<File>(new HttpMediaUploadGateway(), new BrowserChecksumPort());
const musicAdmin = new MusicAdminUseCases(musicGateway);
const trackMetadataSave = new SaveTrackMetadataUseCase(musicGateway, trackCachePort);
const tagScraping = new TagScrapingUseCases(new HttpTagScrapingGateway());
const settingsAdmin = new SettingsAdminUseCases(new HttpSettingsAdminGateway());
const setup = new SetupUseCases(new HttpSetupGateway());
const sources = new SourceAdminUseCases(new HttpSourceAdminGateway());
const users = new UserAdminUseCases(new HttpUserAdminGateway());

export const adminServices: AdminServices = {
  cache: {
    tracks: trackCachePort,
    scans: scanCachePort,
    refreshMusic: invalidateAdminMusicQueries,
    refreshJobs: invalidateAdminJobQueries,
    refreshJobEvents: invalidateAdminJobEventQueries,
    refreshUsers: invalidateAdminUserQueries,
    async saveSettings(settings) {
      applyAdminSettings(settings);
      await invalidateAdminSettingsDependents();
    },
    invalidateSetup: invalidateSetupState,
    onBackgroundError,
  },
  createAuthSessionCoordinator: (state) => new AuthSessionCoordinator(auth, sessionCoordination, state),
  dashboard,
  health,
  jobAdmin: jobs,
  artworkUpload,
  musicAdmin,
  trackMetadataSave,
  tagScraping,
  settingsAdmin,
  setup,
  sourceAdmin: sources,
  userAdmin: users,
};
