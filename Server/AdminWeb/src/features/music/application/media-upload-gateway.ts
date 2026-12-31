import type { CancellationSignal } from "@/shared/application/cancellation";
import type { MediaUploadCompletion, MediaUploadPurpose, MediaUploadReservation } from "@/shared/domain/media-upload";

export interface MediaUploadGateway<Source> {
  reserve(input: { purpose: MediaUploadPurpose; targetId: string; fileName: string; contentType: string; sizeBytes: number; checksumSha256: string }, signal?: CancellationSignal): Promise<MediaUploadReservation>;
  upload(id: string, file: Source, contentType: string, onProgress?: (percentage: number) => void, signal?: CancellationSignal): Promise<void>;
  complete(id: string, signal?: CancellationSignal): Promise<MediaUploadCompletion>;
}
