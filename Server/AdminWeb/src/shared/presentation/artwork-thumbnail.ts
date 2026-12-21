/** Use the local asset's sized variant while preserving external and signed URLs. */
export function artworkThumbnailUrl(url: string, size: 128 | 256): string {
  const assetPath = /^(?:https?:\/\/[^/?#]+)?\/api\/v1\/assets\/[0-9a-f-]{36}\/[^/?#]+$/i;
  return assetPath.test(url) ? `${url}?size=${size}` : url;
}
