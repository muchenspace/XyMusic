import type { CancellationSignal } from "@/shared/application/cancellation";
import type {
  DatabaseSettingsInput,
  RuntimeSettings,
  RuntimeSettingsUpdate,
  SettingsValidationResult,
  StorageSettingsInput,
  SystemInformation,
} from "@/features/settings/domain/models";
import type { MediaToolsConfig } from "@/shared/domain/runtime-config";

export interface SettingsAdminGateway {
  settings(signal?: CancellationSignal): Promise<RuntimeSettings>;
  systemInformation(signal?: CancellationSignal): Promise<SystemInformation>;
  update(input: RuntimeSettingsUpdate): Promise<RuntimeSettings>;
  testDatabase(input: DatabaseSettingsInput): Promise<SettingsValidationResult>;
  testStorage(input: StorageSettingsInput): Promise<SettingsValidationResult>;
  testMediaTools(input: Partial<MediaToolsConfig>): Promise<SettingsValidationResult>;
  testLocalLibrary(directory?: string): Promise<SettingsValidationResult>;
}
