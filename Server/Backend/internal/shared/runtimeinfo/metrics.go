package runtimeinfo

type RequestSnapshot struct {
	Total            uint64  `json:"total"`
	InFlight         int64   `json:"inFlight"`
	Errors           uint64  `json:"errors"`
	ErrorRate        float64 `json:"errorRate"`
	Slow             uint64  `json:"slow"`
	AverageLatencyMS float64 `json:"averageLatencyMs"`
	P95LatencyMS     float64 `json:"p95LatencyMs"`
	MaximumLatencyMS float64 `json:"maximumLatencyMs"`
	Sampled          int     `json:"sampled"`
}

type EventLoopSnapshot struct {
	LagMS        float64 `json:"lagMs"`
	MaximumLagMS float64 `json:"maximumLagMs"`
}

type MemorySnapshot struct {
	RSSBytes       uint64 `json:"rssBytes"`
	HeapUsedBytes  uint64 `json:"heapUsedBytes"`
	HeapTotalBytes uint64 `json:"heapTotalBytes"`
	ExternalBytes  uint64 `json:"externalBytes"`
}

type Snapshot struct {
	CollectedSince string            `json:"collectedSince"`
	Requests       RequestSnapshot   `json:"requests"`
	EventLoop      EventLoopSnapshot `json:"eventLoop"`
	Memory         MemorySnapshot    `json:"memory"`
}
