import type { CancellationSignal } from "@/shared/application/cancellation";
import { apiRequest } from "@/api/transport";
import type { SetupGateway } from "@/features/setup/application/setup-gateway";
import type {
  MediaStorageConfig,
  SetupCompleteInput,
  SetupCompletion,
  SetupStatus,
  SetupValidationResult,
  SetupMediaConfig,
  SetupSourceInput,
} from "@/features/setup/domain/models";

export function normalizeMediaStorageConfig(input: MediaStorageConfig): MediaStorageConfig {
  return {
    ...input,
    assetDirectory: input.assetDirectory.trim(),
  };
}

export function normalizeSetupSourceInput(input: SetupSourceInput): SetupSourceInput {
  const scanInterval = input.scanIntervalMinutes;
  return {
    ...input,
    scanIntervalMinutes: typeof scanInterval === "number" && Number.isFinite(scanInterval)
      ? scanInterval
      : null,
  };
}

export function normalizeSetupPaths(input: SetupCompleteInput["paths"]): SetupCompleteInput["paths"] {
  return {
    migrationsDirectory: input.migrationsDirectory.trim(),
    adminWebDirectory: input.adminWebDirectory.trim(),
  };
}

export const SETUP_COMPLETION_TIMEOUT_MS = 180_000;

export function normalizeMediaConfig(input: SetupMediaConfig): {
  directory?: string;
  ffmpegPath?: string;
  ffprobePath?: string;
} {
  return input.mode === "DIRECTORY"
    ? { directory: input.directory.trim() }
    : {
        ffmpegPath: input.ffmpegPath.trim(),
        ffprobePath: input.ffprobePath.trim(),
      };
}

export class HttpSetupGateway implements SetupGateway {
  status(signal?: CancellationSignal): Promise<SetupStatus> {
    return apiRequest<SetupStatus>("/api/setup/status", { signal });
  }

  testHttp(input: SetupCompleteInput["http"]): Promise<SetupValidationResult> {
    return apiRequest<SetupValidationResult>("/api/setup/http/test", {
      method: "POST",
      body: input,
    });
  }

  testPaths(input: SetupCompleteInput["paths"]): Promise<SetupValidationResult> {
    return apiRequest<SetupValidationResult>("/api/setup/paths/test", {
      method: "POST",
      body: normalizeSetupPaths(input),
    });
  }

  testDatabase(input: {
    database: SetupCompleteInput["database"];
    migrationsDirectory: string;
  }): Promise<SetupValidationResult> {
    return apiRequest<SetupValidationResult>("/api/setup/database/test", { method: "POST", body: input });
  }

  testStorage(input: MediaStorageConfig): Promise<SetupValidationResult> {
    return apiRequest<SetupValidationResult>("/api/setup/storage/test", {
      method: "POST",
      body: normalizeMediaStorageConfig(input),
    });
  }

  testMedia(input: SetupMediaConfig): Promise<SetupValidationResult> {
    return apiRequest<SetupValidationResult>("/api/setup/media/test", { method: "POST", body: normalizeMediaConfig(input) });
  }

  testSource(input: SetupCompleteInput["source"]): Promise<SetupValidationResult> {
    return apiRequest<SetupValidationResult>("/api/setup/source/test", {
      method: "POST",
      body: normalizeSetupSourceInput(input),
    });
  }

  testAdministrator(
    input: SetupCompleteInput["administrator"],
  ): Promise<SetupValidationResult> {
    return apiRequest<SetupValidationResult>("/api/setup/administrator/test", {
      method: "POST",
      body: input,
    });
  }

  complete(input: SetupCompleteInput): Promise<SetupCompletion> {
    return apiRequest<SetupCompletion>("/api/setup/complete", {
      method: "POST",
      timeoutMs: SETUP_COMPLETION_TIMEOUT_MS,
      body: {
        ...input,
        paths: normalizeSetupPaths(input.paths),
        storage: normalizeMediaStorageConfig(input.storage),
        media: normalizeMediaConfig(input.media),
        source: normalizeSetupSourceInput(input.source),
      },
    });
  }
}
