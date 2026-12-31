import type { CancellationSignal } from "@/shared/application/cancellation";
import { API_BASE } from "@/api/http-core";
import { apiRequest } from "@/api/transport";
import { HttpResponseError } from "@/api/response-errors";
import { NoScrapingNeededError } from "../application/no-scraping-needed";
import type { TagScrapingGateway } from "../application/tag-scraping-gateway";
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

const ROOT = "/api/v1/admin/tag-scraping";
export class HttpTagScrapingGateway implements TagScrapingGateway {
  search(input: TagSearchInput, signal?: CancellationSignal) { return apiRequest<TagCandidate[]>(`${ROOT}/search`, { method: "POST", body: input, signal }); }
  candidateDetail(input: TagCandidateDetailInput, signal?: CancellationSignal) { return apiRequest<TagCandidateDetail>(`${ROOT}/candidates/details`, { method: "POST", body: input, signal }); }
  apply(trackId: string, input: ApplyTagInput) { return apiRequest<ApplyTagResult>(`${ROOT}/tracks/${trackId}/apply`, { method: "POST", body: input }); }
  async createBatch(input: CreateBatchInput): Promise<TagScrapingBatch> {
    try {
      return await apiRequest<TagScrapingBatch>(`${ROOT}/batches`, { method: "POST", body: input });
    } catch (error) {
      if (error instanceof HttpResponseError && error.problem.code === "SCRAPING_NOT_NEEDED") {
        throw new NoScrapingNeededError();
      }
      throw error;
    }
  }
  batch(id: string, updatedAfter?: string, signal?: CancellationSignal) {
    return apiRequest<TagScrapingBatch>(`${ROOT}/batches/${id}`, { query: { updatedAfter }, signal });
  }
  cancelBatch(id: string) { return apiRequest<TagScrapingBatch>(`${ROOT}/batches/${id}/cancel`, { method: "POST" }); }
  retryBatch(id: string) { return apiRequest<TagScrapingBatch>(`${ROOT}/batches/${id}/retry`, { method: "POST" }); }
  searchArtists(input: ArtistSearchInput, signal?: CancellationSignal) { return apiRequest<ArtistCandidate[]>(`${ROOT}/artists/search`, { method: "POST", body: input, signal }); }
  applyArtistArtwork(artistId: string, input: ApplyArtistArtworkInput) { return apiRequest<ApplyArtistArtworkResult>(`${ROOT}/artists/${artistId}/apply`, { method: "POST", body: input }); }
  createArtistArtworkBatch(input: CreateArtistArtworkBatchInput) { return apiRequest<CreateArtistArtworkBatchResult>(`${ROOT}/artists/batches`, { method: "POST", body: input }); }
  artistArtworkBatch(id: string, updatedAfter?: string, signal?: CancellationSignal) {
    return apiRequest<ArtistArtworkBatch>(`${ROOT}/artists/batches/${id}`, { query: { updatedAfter }, signal });
  }
  cancelArtistArtworkBatch(id: string) { return apiRequest<ArtistArtworkBatch>(`${ROOT}/artists/batches/${id}/cancel`, { method: "POST" }); }
  retryArtistArtworkBatch(id: string) { return apiRequest<ArtistArtworkBatch>(`${ROOT}/artists/batches/${id}/retry`, { method: "POST" }); }
  artworkUrl(remoteUrl: string) {
    return `${API_BASE}${ROOT}/artwork?url=${encodeURIComponent(remoteUrl)}`;
  }
}
