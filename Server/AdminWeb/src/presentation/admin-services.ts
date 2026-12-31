import type { AdminCache } from "@/presentation/admin-cache";
import { inject, type InjectionKey } from "vue";
import type { AuthSessionCoordinator, AuthSessionStatePort } from "@/features/auth/application/auth-session-coordinator";
import type { LoadDashboard } from "@/features/dashboard/application/load-dashboard";
import type { LoadServiceReadiness } from "@/features/health/application/load-service-readiness";
import type { JobAdminUseCases } from "@/features/jobs/application/job-admin-use-cases";
import type { ArtworkUploadUseCase } from "@/features/music/application/artwork-upload-use-case";
import type { MusicAdminUseCases } from "@/features/music/application/music-admin-use-cases";
import type { SaveTrackMetadataUseCase } from "@/features/music/application/track-metadata-save";
import type { TagScrapingUseCases } from "@/features/scraping/application/tag-scraping-use-cases";
import type { SettingsAdminUseCases } from "@/features/settings/application/settings-admin-use-cases";
import type { SetupUseCases } from "@/features/setup/application/setup-use-cases";
import type { SourceAdminUseCases } from "@/features/sources/application/source-admin-use-cases";
import type { UserAdminUseCases } from "@/features/users/application/user-admin-use-cases";

export interface AdminServices {
  readonly cache: AdminCache;
  createAuthSessionCoordinator(state: AuthSessionStatePort): AuthSessionCoordinator;
  readonly dashboard: LoadDashboard;
  readonly health: LoadServiceReadiness;
  readonly jobAdmin: JobAdminUseCases;
  readonly artworkUpload: ArtworkUploadUseCase<File>;
  readonly musicAdmin: MusicAdminUseCases;
  readonly trackMetadataSave: SaveTrackMetadataUseCase;
  readonly tagScraping: TagScrapingUseCases;
  readonly settingsAdmin: SettingsAdminUseCases;
  readonly setup: SetupUseCases;
  readonly sourceAdmin: SourceAdminUseCases;
  readonly userAdmin: UserAdminUseCases;
}

export const adminServicesKey: InjectionKey<AdminServices> = Symbol("admin-services");

export function useAdminServices(): AdminServices {
  const services = inject(adminServicesKey);
  if (!services) throw new Error("Administrator services are not configured");
  return services;
}
