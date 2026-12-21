export const ARTWORK_EDGES = [128, 256, 512, 1024] as const;
export type ArtworkEdge = (typeof ARTWORK_EDGES)[number];

const VERSIONED_ASSET_PATH = /^(?:https?:\/\/[^/?#]+)?\/api\/v1\/assets\/[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\/(?:[0-9a-f]{64}|-?\d+)$/i;

export function artworkVariantUrl(url: string, edge: ArtworkEdge): string {
  return VERSIONED_ASSET_PATH.test(url) ? `${url}?size=${edge}` : url;
}
