export interface ArtworkSummary {
  assetId: string;
  url: string;
  cacheKey?: string;
  mimeType?: string;
  width?: number | null;
  height?: number | null;
}
