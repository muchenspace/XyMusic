import type { CancellationSignal } from "@/shared/application/cancellation";
/**
 * Port for computing the SHA-256 checksum of an upload file. Implementations
 * may use a Web Worker; the application layer only depends on this contract.
 */
export interface ChecksumPort<Source> {
  checksum(file: Source, signal?: CancellationSignal): Promise<string>;
}
