package localassetsadapter

import (
	"bytes"
	"container/list"
	"context"
	"fmt"
	"image"
	"image/jpeg"
	"image/png"
	"io"
	"net/http"
	"sync"
	"time"

	"golang.org/x/image/draw"
	_ "golang.org/x/image/webp"
	"golang.org/x/sync/singleflight"

	"xymusic/server/internal/modules/localassets"
	"xymusic/server/internal/platform/localmedia"
)

const (
	thumbnailCacheBytes   = 16 * 1024 * 1024
	thumbnailCacheEntries = 512
	maxThumbnailPixels    = 25_000_000
	maxOriginalImageBytes = 16 * 1024 * 1024
)

type thumbnail struct {
	data        []byte
	contentType string
	modTime     time.Time
}

type thumbnailEntry struct {
	key string
	thumbnail
}

type MediaReader struct {
	media      *localmedia.Store
	generation singleflight.Group
	workers    chan struct{}

	mu      sync.Mutex
	entries map[string]*list.Element
	recent  list.List
	bytes   int
}

func NewMediaReader(media *localmedia.Store) *MediaReader {
	return &MediaReader{
		media:   media,
		workers: make(chan struct{}, 2),
		entries: make(map[string]*list.Element),
	}
}

func (store *MediaReader) get(ctx context.Context, asset *localassets.AssetRecord, key string, edge int) (thumbnail, error) {
	if image, ok := store.cached(key); ok {
		return image, nil
	}
	pending := store.generation.DoChan(key, func() (any, error) {
		if image, ok := store.cached(key); ok {
			return image, nil
		}
		work, cancel := context.WithTimeout(context.WithoutCancel(ctx), 5*time.Second)
		defer cancel()
		select {
		case store.workers <- struct{}{}:
			defer func() { <-store.workers }()
		case <-work.Done():
			return nil, work.Err()
		}
		image, err := store.generate(work, asset, edge)
		if err != nil {
			return nil, err
		}
		store.remember(key, image)
		return image, nil
	})
	select {
	case result := <-pending:
		if result.Err != nil {
			return thumbnail{}, result.Err
		}
		return result.Val.(thumbnail), nil
	case <-ctx.Done():
		return thumbnail{}, ctx.Err()
	}
}

func (store *MediaReader) cached(key string) (thumbnail, bool) {
	store.mu.Lock()
	defer store.mu.Unlock()
	entry := store.entries[key]
	if entry == nil {
		return thumbnail{}, false
	}
	store.recent.MoveToFront(entry)
	return entry.Value.(thumbnailEntry).thumbnail, true
}

func (store *MediaReader) remember(key string, image thumbnail) {
	if len(image.data) > thumbnailCacheBytes {
		return
	}
	store.mu.Lock()
	defer store.mu.Unlock()
	if existing := store.entries[key]; existing != nil {
		old := existing.Value.(thumbnailEntry)
		store.bytes -= len(old.data)
		store.recent.Remove(existing)
		delete(store.entries, key)
	}
	for store.recent.Len() > 0 && (store.bytes+len(image.data) > thumbnailCacheBytes || store.recent.Len() >= thumbnailCacheEntries) {
		oldest := store.recent.Back()
		entry := oldest.Value.(thumbnailEntry)
		delete(store.entries, entry.key)
		store.recent.Remove(oldest)
		store.bytes -= len(entry.data)
	}
	store.entries[key] = store.recent.PushFront(thumbnailEntry{key: key, thumbnail: image})
	store.bytes += len(image.data)
}

func (store *MediaReader) generate(ctx context.Context, asset *localassets.AssetRecord, edge int) (thumbnail, error) {
	if err := ctx.Err(); err != nil {
		return thumbnail{}, err
	}
	file, err := store.media.OpenAsset(asset.StoragePath)
	if err != nil {
		return thumbnail{}, err
	}
	defer file.Close()
	info, err := file.Stat()
	if err != nil {
		return thumbnail{}, err
	}
	if info.Size() > maxOriginalImageBytes {
		return thumbnail{}, localassets.ErrThumbnailSource
	}
	config, _, err := image.DecodeConfig(io.LimitReader(file, maxOriginalImageBytes))
	if err != nil || config.Width <= 0 || config.Height <= 0 || config.Width > maxThumbnailPixels/config.Height {
		return thumbnail{}, localassets.ErrThumbnailSource
	}
	if _, err := file.Seek(0, io.SeekStart); err != nil {
		return thumbnail{}, err
	}
	if max(config.Width, config.Height) <= edge && info.Size() <= 128*1024 {
		data, err := io.ReadAll(io.LimitReader(file, 128*1024+1))
		if err != nil {
			return thumbnail{}, err
		}
		if int64(len(data)) != info.Size() {
			return thumbnail{}, localassets.ErrThumbnailSource
		}
		return thumbnail{data: data, contentType: http.DetectContentType(data), modTime: info.ModTime()}, nil
	}
	source, _, err := image.Decode(io.LimitReader(file, maxOriginalImageBytes))
	if err != nil {
		return thumbnail{}, localassets.ErrThumbnailSource
	}
	bounds := source.Bounds()
	longEdge := max(bounds.Dx(), bounds.Dy())
	if longEdge < 1 {
		return thumbnail{}, localassets.ErrThumbnailSource
	}
	edge = min(edge, longEdge)
	width := max(1, (bounds.Dx()*edge+longEdge/2)/longEdge)
	height := max(1, (bounds.Dy()*edge+longEdge/2)/longEdge)
	resized := image.NewRGBA(image.Rect(0, 0, width, height))
	draw.ApproxBiLinear.Scale(resized, resized.Bounds(), source, bounds, draw.Src, nil)
	var output bytes.Buffer
	contentType := "image/jpeg"
	if resized.Opaque() {
		err = jpeg.Encode(&output, resized, &jpeg.Options{Quality: 82})
	} else {
		contentType = "image/png"
		encoder := png.Encoder{CompressionLevel: png.BestSpeed}
		err = encoder.Encode(&output, resized)
	}
	if err != nil {
		return thumbnail{}, fmt.Errorf("encode artwork thumbnail: %w", err)
	}
	return thumbnail{data: output.Bytes(), contentType: contentType, modTime: info.ModTime()}, nil
}
