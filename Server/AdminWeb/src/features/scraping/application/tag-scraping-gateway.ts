import type { CancellationSignal } from "@/shared/application/cancellation";
import type {
  ApplyArtistArtworkInput,
  ApplyArtistArtworkResult,
  ApplyTagInput,
  ApplyTagResult,
  ArtistArtworkBatch,
  ArtistCandidate,
  ArtistSearchInput,
  CreateArtistArtworkBatchInput,
  CreateArtistArtworkBatchResult,
  CreateBatchInput,
  TagCandidate,
  TagCandidateDetail,
  TagCandidateDetailInput,
  TagScrapingBatch,
  TagSearchInput,
} from "../domain/models";

export interface TagScrapingGateway {
  search(input: TagSearchInput, signal?: CancellationSignal): Promise<TagCandidate[]>;
  candidateDetail(input: TagCandidateDetailInput, signal?: CancellationSignal): Promise<TagCandidateDetail>;
  apply(trackId: string, input: ApplyTagInput): Promise<ApplyTagResult>;
  createBatch(input: CreateBatchInput): Promise<TagScrapingBatch>;
  batch(id: string, updatedAfter?: string, signal?: CancellationSignal): Promise<TagScrapingBatch>;
  cancelBatch(id: string): Promise<TagScrapingBatch>;
  retryBatch(id: string): Promise<TagScrapingBatch>;
  searchArtists(input: ArtistSearchInput, signal?: CancellationSignal): Promise<ArtistCandidate[]>;
  applyArtistArtwork(artistId: string, input: ApplyArtistArtworkInput): Promise<ApplyArtistArtworkResult>;
  createArtistArtworkBatch(input: CreateArtistArtworkBatchInput): Promise<CreateArtistArtworkBatchResult>;
  artistArtworkBatch(id: string, updatedAfter?: string, signal?: CancellationSignal): Promise<ArtistArtworkBatch>;
  cancelArtistArtworkBatch(id: string): Promise<ArtistArtworkBatch>;
  retryArtistArtworkBatch(id: string): Promise<ArtistArtworkBatch>;
  artworkUrl(remoteUrl: string): string;
}
