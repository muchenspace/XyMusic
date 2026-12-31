package adminsourcesadapter

import (
	"container/heap"
	"context"
	"errors"
	"io"
	"os"
	"path/filepath"
	"sort"

	"xymusic/server/internal/modules/adminsources"
)

// Directory names arrive in filesystem order. Retain only the first limit
// names beyond the cursor while counting all directories for pagination.
type OSDirectoryBrowser struct{}

type directoryNames []string

func (h directoryNames) Len() int           { return len(h) }
func (h directoryNames) Less(i, j int) bool { return h[i] > h[j] }
func (h directoryNames) Swap(i, j int)      { h[i], h[j] = h[j], h[i] }
func (h *directoryNames) Push(value any)    { *h = append(*h, value.(string)) }
func (h *directoryNames) Pop() any {
	end := len(*h) - 1
	name := (*h)[end]
	*h = (*h)[:end]
	return name
}

const readChunkSize = 128

func (OSDirectoryBrowser) List(ctx context.Context, path, after string, limit int) (items []adminsources.DirectoryDTO, total int, err error) {
	if err := ctx.Err(); err != nil {
		return nil, 0, err
	}
	if limit < 1 {
		return nil, 0, errors.New("directory page size must be positive")
	}
	dir, err := os.Open(path)
	if err != nil {
		return nil, 0, err
	}
	defer func() { err = errors.Join(err, dir.Close()) }()
	names := make(directoryNames, 0, limit)
	for {
		if err := ctx.Err(); err != nil {
			return nil, 0, err
		}
		entries, readErr := dir.ReadDir(readChunkSize)
		for _, entry := range entries {
			if !entry.IsDir() {
				continue
			}
			total++
			name := entry.Name()
			if name <= after {
				continue
			}
			if len(names) < limit {
				heap.Push(&names, name)
			} else if name < names[0] {
				names[0] = name
				heap.Fix(&names, 0)
			}
		}
		if errors.Is(readErr, io.EOF) {
			break
		}
		if readErr != nil {
			return nil, 0, readErr
		}
	}
	sort.Strings(names)
	items = make([]adminsources.DirectoryDTO, len(names))
	for i, name := range names {
		items[i] = adminsources.DirectoryDTO{Name: name, Path: filepath.Join(path, name)}
	}
	return items, total, nil
}
