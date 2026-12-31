import type { CancellationSignal } from "@/shared/application/cancellation";
import type { ChecksumPort } from "@/features/music/application/checksum-port";
import type { MediaUploadGateway } from "@/features/music/application/media-upload-gateway";
import type { MediaUploadCompletion, MediaUploadPurpose } from "@/shared/domain/media-upload";

export interface ArtworkSource {
  readonly name: string;
  readonly type: string;
  readonly size: number;
}

export class UploadCancelled extends Error {
  constructor() {
    super("上传已取消");
    this.name = "AbortError";
  }
}

export type ArtworkUploadPhase = "validating" | "hashing" | "reserving" | "uploading" | "completing";

interface ArtworkUploadOptions {
  signal?: CancellationSignal;
  onPhase?: (phase: ArtworkUploadPhase) => void;
  onProgress?: (percentage: number) => void;
}

const MAX_ARTWORK_BYTES = 20 * 1024 * 1024;
const MAX_AVATAR_BYTES = 5 * 1024 * 1024;
const contentTypes = new Set(["image/jpeg", "image/png", "image/webp"]);
const extensionContentTypes: Record<string, string> = { jpg: "image/jpeg", jpeg: "image/jpeg", png: "image/png", webp: "image/webp" };

function contentType(file: ArtworkSource, purpose: MediaUploadPurpose): string {
  if (!file.name.trim() || file.name.length > 255) throw new Error("文件名不能为空且不能超过 255 个字符");
  if (file.size < 1) throw new Error("不能上传空文件");
  const maximumBytes = purpose === "USER_AVATAR" ? MAX_AVATAR_BYTES : MAX_ARTWORK_BYTES;
  if (file.size > maximumBytes) {
    throw new Error(purpose === "USER_AVATAR" ? "头像文件不能超过 5 MiB" : "封面文件不能超过 20 MiB");
  }
  const inferred = extensionContentTypes[file.name.toLowerCase().split(".").pop() ?? ""];
  if (!inferred) throw new Error("仅支持 JPG、PNG 或 WebP 图片");
  const declared = file.type.trim().toLowerCase();
  if (declared && !contentTypes.has(declared)) throw new Error("图片 MIME 类型不受支持");
  return declared || inferred;
}

export class ArtworkUploadUseCase<Source extends ArtworkSource> {
  constructor(
    private readonly gateway: MediaUploadGateway<Source>,
    private readonly checksumPort: ChecksumPort<Source>,
  ) {}

  async execute(
    purpose: MediaUploadPurpose,
    targetId: string,
    file: Source,
    options: ArtworkUploadOptions = {},
  ): Promise<MediaUploadCompletion> {
    const { signal, onPhase, onProgress } = options;
    const ensureActive = () => {
      if (signal?.aborted) throw new UploadCancelled();
    };
    const enter = (phase: ArtworkUploadPhase) => {
      ensureActive();
      onPhase?.(phase);
      ensureActive();
    };

    enter("validating");
    const resolvedContentType = contentType(file, purpose);
    try {
      enter("hashing");
      const checksumSha256 = await this.checksumPort.checksum(file, signal);
      enter("reserving");
      const reservation = await this.gateway.reserve({
        purpose, targetId, fileName: file.name, contentType: resolvedContentType, sizeBytes: file.size, checksumSha256,
      }, signal);
      enter("uploading");
      await this.gateway.upload(reservation.id, file, resolvedContentType, onProgress, signal);
      enter("completing");
      const result = await this.gateway.complete(reservation.id, signal);
      ensureActive();
      return result;
    } catch (error) {
      ensureActive();
      throw error;
    }
  }
}
