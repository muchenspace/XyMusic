package admintagscraping

func ArtistArtworkScrapeNameEligible(target ArtistArtworkBatchTarget) bool {
	normalized := normalizeForTagMatch(target.NormalizedName)
	if normalized == "" {
		return false
	}
	switch normalized {
	case "", "unknown", "unknownartist", "未知", "未知艺术家":
		return false
	default:
		return true
	}
}
